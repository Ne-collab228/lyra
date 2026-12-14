package com.volna.music.wave

import com.volna.music.util.runCatchingCancellable
import com.volna.music.di.AppScope
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.WaveState
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Track
import com.volna.music.wave.core.*
import com.volna.music.wave.source.CandidateProvider
import com.volna.music.wave.source.Tagger
import com.volna.music.wave.store.SessionSnapshot
import com.volna.music.wave.store.StoredEvent
import com.volna.music.wave.store.StoredMoodCategory
import com.volna.music.wave.store.WaveStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** Элемент внутренней очереди. [locked] — не перестраивается (форсированные первые треки seed-волны). */
internal data class QItem(val cand: Candidate, val cls: SlotClass?, val isNew: Boolean, val locked: Boolean, val score: Double, val level: Int = 0, val liked: Boolean = false)

private class RefillTask(val name: String, val group: String, val run: suspend () -> List<Candidate>)

/**
 * Движок «Моей волны» (docs/research/wave.md). Pull-модель: плеер держит ≤2 трека и вызывает [next];
 * очередь строится и перестраивается внутри. Профиль и сессия живут в памяти под [lock], на диск пишутся
 * через [store] упорядоченной очередью записей.
 *
 * Важно: движок подписывается на [PlaybackEventBus] в момент создания — его нужно инстанцировать при старте
 * приложения (например, инжектировать в плеер), иначе события до первого обращения теряются.
 */
@Singleton
class WaveEngineImpl internal constructor(
    private val music: MusicRepository,
    private val downloads: DownloadRepository,
    private val network: NetworkMonitor,
    private val bus: PlaybackEventBus,
    private val store: WaveStore,
    private val cfg: WaveConfig,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: Random,
    internal val diag: WaveDiagnostics = WaveDiagnostics(),
    /** Контекст тяжёлых расчётов (в тестах — пустой, чтобы не ломать виртуальное время). */
    private val cpuContext: kotlin.coroutines.CoroutineContext = Dispatchers.Default,
) : WaveEngine {

    @Inject constructor(
        music: MusicRepository, downloads: DownloadRepository, network: NetworkMonitor, bus: PlaybackEventBus,
        store: WaveStore, cfg: WaveConfig, @AppScope scope: CoroutineScope, diag: WaveDiagnostics,
    ) : this(music, downloads, network, bus, store, cfg, scope, { System.currentTimeMillis() }, Random.Default, diag)

    private val _state = MutableStateFlow(WaveState())
    override val state: StateFlow<WaveState> = _state.asStateFlow()

    private val lock = Mutex()
    private val refillMutex = Mutex()

    /** Тяжёлые расчёты (скоринг, подбор очереди, граф) — не на главном потоке; вызывается под [lock]. */
    private suspend fun <T> cpu(block: suspend () -> T): T = withContext(cpuContext) { block() }
    private val ready = CompletableDeferred<Unit>()
    private val writer = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    internal val profile = WaveProfile(cfg)
    private val langIndex = ArtistLangIndex()
    private val artistTags = ArtistTagIndex(cfg.artistTagFactor)
    private var retaggedVersion = 0
    private val tagger = Tagger(cfg, langIndex, clock)
    private val provider = CandidateProvider(music, cfg, tagger, clock, random)
    /** Граф соседства из радио (item-item): основной сигнал для ранжирования кандидатов. */
    internal val graph = RadioGraph(cfg)
    internal val selector = WaveSelector(cfg, profile, random, graph)
    private val radioInFlight = HashSet<String>()

    private val pool = LinkedHashMap<String, Candidate>()
    private val normIndex = HashMap<String, String>()
    private val offlinePool = LinkedHashMap<String, Candidate>()
    private val metaCache = object : LinkedHashMap<String, TrackMeta>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackMeta>?) = size > 6000
    }
    /** Сколько выборов потребовали ослабления ограничений (уровни 0..4) — диагностика. */
    internal val levelCounts = IntArray(WaveSelector.LAST_LEVEL + 1)
    private var session: WaveSession? = null
    internal val sessionForTest: WaveSession? get() = session
    internal fun sequenceForTest(): List<SeqItem> = session?.sequence.orEmpty()
    internal fun queueForTest(): List<Candidate> = queue.map { it.cand }
    internal fun poolForTest(): Collection<Candidate> = activePoolLocked()
    internal fun breakdownForTest(videoId: String): ScoreBreakdown? {
        val s = session ?: return null
        val c = activePoolLocked().firstOrNull { it.videoId == videoId } ?: return null
        val now = clock(); val bucket = ctxBucketOf(now)
        return Scorer(cfg, profile, s, WaveParams.resolve(cfg, s, profile), now, bucket, graph).breakdown(c)
    }
    internal fun rejectStatsForTest(level: Int): Map<String, Int> {
        val s = session ?: return emptyMap()
        val now = clock(); val bucket = ctxBucketOf(now)
        val scorer = Scorer(cfg, profile, s, WaveParams.resolve(cfg, s, profile), now, bucket, graph)
        return selector.rejectStatsForTest(activePoolLocked(), s, scorer, s.sequence.takeLast(cfg.recentTracksGap), now, bucket, level)
    }
    /** Диагностика: подходящие сейчас кандидаты (без учёта очереди) со score и классом. */
    internal fun eligibleForTest(level: Int = 0): List<Triple<Candidate, Double, SlotClass>> {
        val s = session ?: return emptyList()
        val now = clock(); val bucket = ctxBucketOf(now)
        val scorer = Scorer(cfg, profile, s, WaveParams.resolve(cfg, s, profile), now, bucket, graph)
        return selector.eligibleForTest(activePoolLocked(), s, scorer, s.sequence.takeLast(cfg.recentTracksGap), now, bucket, level)
            .map { Triple(it.first, it.second, selector.classify(it.first, bucket, now, scorer)) }
    }
    private val queue = ArrayList<QItem>()
    private val playedTracks = ArrayDeque<Track>()
    private var favoriteArtists: List<ArtistSummary> = emptyList()
    private var offline = false
    private var moodCats: List<StoredMoodCategory> = emptyList()
    private val fetchedAt = HashMap<String, Long>()
    private val downUntil = HashMap<String, Long>()
    private var refillJob: Job? = null
    private var localLibDone = false
    /** Маркеры синхронизации с аккаунтом (см. [importFromAccount]). */
    private var lastImportAt = Long.MIN_VALUE / 2
    private var lastFullLikesSync = Long.MIN_VALUE / 2
    /** Растёт при [resetProfile]: результат импорта, начатого в прошлой эпохе, отбрасывается. */
    private var profileEpoch = 0
    /** Когда пользователь последний раз менял оценку трека в приложении (по часам движка). */
    private val localLikeAt = HashMap<String, Long>()
    private var historyHead: List<String> = emptyList()
    private var lastHistoryImportAt = 0L

    /** Сессионная модель вкуса прошлой сессии: в новую переносится часть весов (затухание между сессиями). */
    private val tasteCarry = SessionTaste()

    init {
        graph.artistOf = { id -> metaCache[id]?.artistKey }
        scope.launch { for (op in writer) guarded("запись в хранилище") { op() } }
        scope.launch { loadPersisted() }
        // одно «плохое» событие (ошибка в разметке/профиле/скоринге) не должно убивать подписку волны и обучение
        scope.launch { bus.events.collect { ev -> ready.await(); guarded("событие ${ev::class.simpleName}") { lock.withLock { cpu { onEvent(ev) } } } } }
        scope.launch {
            var first = true
            network.isOnline.collect { online ->
                ready.await()
                if (first) { first = false; return@collect }
                guarded("смена сети") { onNetworkChange(online) }
            }
        }
    }

    // ═════════════════════════ публичный API ═════════════════════════

    override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> {
        ready.await()
        refillJob?.cancel()
        val s = lock.withLock {
            val now = clock()
            val ns = WaveSession(UUID.randomUUID().toString(), seed, settings, now, cfg.styleCapPos, cfg.styleCapNeg)
            session?.let { old -> if (!old.taste.isEmpty) { tasteCarry.clear(); tasteCarry.inherit(old.taste, 1.0) } }
            ns.taste.inherit(tasteCarry, cfg.styleCarry)
            session = ns
            queue.clear(); playedTracks.clear()
            offline = !network.isOnline.value
            if (profile.totalEvents < cfg.coldStartEvents) ns.coldStartMixLeft = cfg.coldStartTracks
            _state.value = WaveState(active = true, seed = seed, settings = settings, offline = offline, loading = true)
            ns
        }
        // seed-радио — сеть, вне мьютекса
        var seedResult: Pair<String, List<Candidate>>? = null
        if (!offline && seed !is WaveSeed.MyWave) {
            seedResult = try {
                withTimeout(cfg.refillTimeoutMs) { provider.forSeed(seed, (seed as? WaveSeed.ByTrack)?.let { metaCache[it.track.videoId] }) }
            } catch (e: CancellationException) { if (e is TimeoutCancellationException) null else throw e } catch (_: Exception) { null }
        }
        lock.withLock {
            if (session !== s) return emptyList()
            if (offline) loadOfflinePoolLocked() else loadLocalLibLocked()
            applySeedLocked(s, seed, seedResult)
        }
        if (!offline) {
            // Сеть — сразу и параллельно (радио по лайкам/любимым артистам, артисты, «Главная», настроения, новинки, чарты), а не «когда
            // кончится пул»: пул из сотен импортированных лайков иначе отдаёт одни лайки, пока пополнение не стартует.
            // Если незнакомых кандидатов в пуле мало, ждём пополнение, но не дольше startRefillWaitMs: каждый источник вливается в пул
            // сам, по готовности (упавший или медленный не задерживает остальных), хвост очереди перестраивается по мере прихода.
            val job = scope.launch { guarded("подкачка при старте") { refillMutex.withLock { doRefill(force = false) } } }
            refillJob = job
            val enough = lock.withLock { unfamiliarCountLocked() >= cfg.startUnfamiliarMin }
            if (!enough) {
                val done = withTimeoutOrNull(cfg.startRefillWaitMs) { job.join(); true } ?: false
                if (!done) {
                    val why = "start: пополнение не уложилось в ${cfg.startRefillWaitMs} мс — волна стартует с тем, что есть (остальное дольётся в очередь)"
                    WaveLog.warn(why); diag.recordError(clock(), why)
                }
            }
        }
        var out: List<Track>? = lock.withLock {
            if (session !== s) return emptyList()
            cpu { fillQueueLocked(likedOverflow = 1) }   // сеть не успела: допустим один знакомый, не больше
            if (queue.isEmpty() && !offline) null else handOutLocked(cfg.startReturnCount)
        }
        if (out == null) {
            // Пул пуст. Общий потолок ожидания — startMaxWaitMs: сначала дожидаемся уже идущей фоновой подкачки и повторяем заполнение,
            // и только потом (если и это не помогло) — принудительное пополнение; по истечении потолка берём что есть, включая лайкнутые.
            withTimeoutOrNull(cfg.startMaxWaitMs) {
                refillJob?.join()
                val got = lock.withLock {
                    if (session !== s) emptyList() else { cpu { fillQueueLocked(likedOverflow = 1) }; if (queue.isEmpty()) null else handOutLocked(cfg.startReturnCount) }
                }
                out = got ?: run {
                    refillMutex.withLock { doRefill(force = true) }
                    null
                }
            }
            if (out == null) {
                if (session !== s) return emptyList()
                lock.withLock { if (session === s) { cpu { fillQueueLocked(likedOverflow = cfg.queueSize) }; out = handOutLocked(cfg.startReturnCount) } }
            }
        }
        val result = out ?: emptyList()
        lock.withLock {
            _state.value = _state.value.copy(
                loading = false,
                error = if (result.isEmpty()) (if (offline) "Нет скачанных треков для волны без сети" else "Не удалось получить треки для волны") else null,
            )
            persistSessionLocked()
        }
        if (!offline) scheduleRefillIfLow()
        return result
    }

    override suspend fun next(count: Int): List<Track> {
        ready.await()
        val n = count.coerceAtLeast(1)
        var needFetch = false
        var bgRefill = false
        lock.withLock {
            if (session == null) return emptyList()
            if (queue.size < n) cpu { fillQueueLocked() }
            needFetch = queue.size < n && !offline
            if (needFetch) {
                // Очередь пуста из-за лимита лайков, а в пуле кандидаты есть: берём знакомых сразу, без ожидания сети; пополнение — в фоне.
                cpu { fillQueueLocked(likedOverflow = cfg.queueSize) }
                if (queue.isNotEmpty()) { needFetch = false; bgRefill = true }
            }
        }
        if (bgRefill) launchRefill(force = false)
        if (needFetch) {
            _state.value = _state.value.copy(loading = true)
            refillMutex.withLock { doRefill(force = true) }
        }
        val out = lock.withLock {
            if (session == null) return emptyList()
            if (queue.size < n) cpu { fillQueueLocked(likedOverflow = if (needFetch) cfg.queueSize else 0) }
            val res = handOutLocked(n)
            if (queue.size < 4) cpu { fillQueueLocked() }
            _state.value = _state.value.copy(loading = false, error = if (res.isEmpty()) _state.value.error ?: "Закончились подходящие треки" else null)
            res
        }
        scheduleRefillIfLow()
        return out
    }

    override suspend fun shake() {
        ready.await()
        lock.withLock {
            val s = session ?: return
            s.resetDirection()
            s.noveltyBonus = cfg.shakeNoveltyBonus
            s.noveltyBonusLeft = cfg.shakeBonusTracks
            s.seedKey = null
            queue.clear()
            cpu { fillQueueLocked() }
        }
        launchRefill(force = true)
    }

    override suspend fun updateSettings(settings: WaveSettings) {
        ready.await()
        val needFetch = lock.withLock {
            val s = session
            if (s == null) { _state.value = _state.value.copy(settings = settings); return }
            s.settings = settings
            // смена настроек = новое направление: сессионный вектор и серии пропусков не тянем за собой
            s.sessionVec.clear(); s.skipped.clear(); s.skipExclude.clear(); s.skipStreak = 0; s.safeModeLeft = 0; s.clearEvidence(); s.taste.clear(); s.confirmedArtists.clear()
            queue.clear()
            cpu { fillQueueLocked() }
            _state.value = _state.value.copy(settings = settings)
            queue.isEmpty() && !offline
        }
        if (needFetch) {
            refillMutex.withLock { doRefill(force = true) }
            lock.withLock { cpu { fillQueueLocked() } }
        } else launchRefill(force = true)
    }

    override fun stop() {
        refillJob?.cancel()
        val cur = _state.value
        _state.value = cur.copy(active = false, upcoming = emptyList(), loading = false)
        scope.launch {
            ready.await()
            guarded("остановка") {
                lock.withLock {
                    persistSessionLocked()
                    session?.let { old -> if (!old.taste.isEmpty) { tasteCarry.clear(); tasteCarry.inherit(old.taste, 1.0) } }
                    if (!tasteCarry.isEmpty) { val rawTaste = tasteCarry.serialize(); writer.trySend { store.setKv(KV_TASTE, rawTaste) } }
                    session = null
                    queue.clear()
                }
            }
        }
    }

    override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {
        ready.await()
        lock.withLock {
            val now = clock()
            for (a in artists) profile.applyArtistWeight(a.id, a.name, cfg.coldStartArtistBoost, now)
            favoriteArtists = artists
            val raw = artists.joinToString("\u0002") { it.id + "\u0001" + it.name }
            writer.trySend { store.setKv(KV_FAVORITES, raw) }
            flushProfileLocked()
            if (session != null) { queue.clear(); cpu { fillQueueLocked() } }
        }
        if (session != null) launchRefill(force = true)
    }

    /**
     * Синхронизация с аккаунтом YouTube Music; вызывается часто (при каждом открытии приложения), поэтому:
     * - идемпотентна: лайк — состояние (лайкнут/нет), а не повторяемое событие; снятый в YouTube лайк снимается и в профиле
     *   (только для лайков, которые мы видели в списке YouTube, и только по полному списку);
     * - инкрементальна: история начисляется только для записей выше «головы» прошлого импорта и не дублирует
     *   прослушивания, уже учтённые в приложении; лайки — первая страница, дальше только если она целиком новая
     *   или пора полной сверки (раз в [WaveConfig.importFullSyncMinutes]);
     * - дешёвая и не трогает текущую очередь волны (новые лайки только пополняют пул кандидатов).
     */
    override suspend fun importFromAccount() {
        ready.await()
        val startedAt = clock()
        val prevImportAt: Long
        val epoch: Int
        val (fullDue, known) = lock.withLock {
            if (startedAt - lastImportAt < cfg.importMinIntervalMs) return
            prevImportAt = lastImportAt
            epoch = profileEpoch
            // защита от параллельного запуска; при полной неудаче значение откатывается
            lastImportAt = startedAt
            (startedAt - lastFullLikesSync >= cfg.importFullSyncMinutes * 60_000L) to profile.likedTrackIds().toHashSet()
        }
        var firstError: Throwable? = null
        fun fail(e: Exception) { if (firstError == null || firstError is NotLoggedInException) firstError = e }
        // ── лайки: первая страница; следующие — если страница целиком новая (догоняем) или пора полной сверки
        val liked = ArrayList<Track>()
        var complete = false
        var likesLoaded = false      // хотя бы первая страница получена
        var likesClean = true        // и ни одна страница не упала
        try {
            var cont: String? = null
            do {
                val page = music.likedSongs(cont)
                likesLoaded = true
                liked += page.items; cont = page.continuation
                if (cont == null) complete = true
                val needMore = fullDue || page.items.none { it.videoId in known }
            } while (cont != null && needMore && liked.size < cfg.importLikedLimit)
        } catch (e: CancellationException) {
            lock.withLock { if (lastImportAt == startedAt) lastImportAt = prevImportAt }
            throw e
        } catch (e: Exception) { likesClean = false; fail(e) }
        var historyLoaded = false
        val history: List<Track> = try {
            music.history().flatMap { it.items }.filterIsInstance<BrowseItem.TrackItem>().map { it.track }.take(cfg.importHistoryLimit)
                .also { historyLoaded = true }
        } catch (e: CancellationException) {
            lock.withLock { if (lastImportAt == startedAt) lastImportAt = prevImportAt }
            throw e
        } catch (e: Exception) { fail(e); emptyList() }
        var libLoaded = !fullDue
        val libArtists: List<ArtistSummary> = if (!fullDue) emptyList() else try {
            music.libraryArtists().also { libLoaded = true }
        } catch (e: CancellationException) {
            lock.withLock { if (lastImportAt == startedAt) lastImportAt = prevImportAt }
            throw e
        } catch (e: Exception) { fail(e); emptyList() }

        // всё упало — это ошибка, а не «пусто»: троттлинг откатываем, вызывающий не должен считать импорт успешным
        if (!likesLoaded && !historyLoaded && !(fullDue && libLoaded)) {
            lock.withLock { if (lastImportAt == startedAt && epoch == profileEpoch) lastImportAt = prevImportAt }
            // гость (NotLoggedIn) — не сбой сети, импортировать нечего: тихо выходим, как и раньше
            if (firstError is NotLoggedInException) return
            throw firstError ?: java.io.IOException("импорт из аккаунта не удался")
        }

        lock.withLock {
            // во время запросов сбросили профиль — результат старой эпохи не применяем
            if (epoch != profileEpoch) return
            val now = clock()
            downUntil.clear()
            fetchedAt.remove("lib")
            val newCands = ArrayList<Candidate>()
            liked.take(cfg.importLikedLimit).forEachIndexed { i, t ->
                val m = metaFor(t)
                // пользователь менял оценку этого трека уже после начала запроса — снимок устарел
                if ((localLikeAt[m.videoId] ?: Long.MIN_VALUE) >= startedAt) return@forEachIndexed
                if (profile.isLiked(m.videoId)) {
                    // лайк уже учтён (в приложении или прошлым импортом): только помечаем, что YouTube его знает
                    if (profile.trackState(m.videoId)?.imported != true) profile.updateTrack(m.videoId, m.normKey) { it.copy(imported = true) }
                    return@forEachIndexed
                }
                val at = now - cfg.importLikeAgeDays * DAY_MS - i * 60_000L
                profile.applyWeight(m.artistKey, m.videoId, m.tags, cfg.wLike, at, 0)
                profile.registerEvent(0, at)
                profile.updateTrack(m.videoId, m.normKey) { it.copy(liked = true, imported = true) }
                profile.updateArtist(m.artistKey, m.artistName) { it.copy(likedTracks = it.likedTracks + 1) }
                newCands += Candidate(m, CandSource.LIB, "lib", now, 0.5f)
            }
            // снятые в YouTube лайки: только по полному списку, распознанному как непустой, и только для лайков,
            // которые YouTube уже показывал (пустой/нераспознанный ответ не должен массово снимать лайки)
            if (complete && likesClean && liked.isNotEmpty()) {
                val inYt = liked.map { it.videoId }.toHashSet()
                val gone = profile.likedTrackIds().filter { id ->
                    profile.trackState(id)?.imported == true && id !in inYt && (localLikeAt[id] ?: Long.MIN_VALUE) < startedAt
                }
                val stored = if (gone.any { metaCache[it] == null }) store.loadMetas(gone.filter { metaCache[it] == null }) else emptyMap()
                for (id in gone) {
                    val m = metaCache[id] ?: stored[id]
                    if (m != null) {
                        profile.revertWeight(m.artistKey, id, m.tags, cfg.wLike, now, 0)
                        profile.updateArtist(m.artistKey, m.artistName) { it.copy(likedTracks = (it.likedTracks - 1).coerceAtLeast(0)) }
                    }
                    profile.updateTrack(id, m?.normKey ?: "") { it.copy(liked = false) }
                    pool.remove(id)
                }
            }
            // полная сверка засчитывается только если лайки реально загружены без ошибок (и библиотека — когда она была нужна)
            if (likesLoaded && likesClean && libLoaded && (complete || liked.size >= cfg.importLikedLimit || fullDue)) lastFullLikesSync = now
            // история: только новые записи (выше «головы» прошлого импорта), кроме прослушанных в приложении после него
            val fresh = newHistoryEntries(history)
            fresh.forEachIndexed { i, t ->
                val m = metaFor(t)
                val st = profile.trackState(m.videoId)
                if (historyHead.isEmpty() && st?.imported == true) return@forEachIndexed  // импорт старой версии (без «головы»)
                if (lastHistoryImportAt > 0 && (st?.lastPlayedAt ?: 0L) >= lastHistoryImportAt) return@forEachIndexed
                val at = now - i * 3 * 60_000L
                profile.applyWeight(m.artistKey, m.videoId, m.tags, cfg.importHistoryWeight, at, 0)
                profile.registerEvent(0, at)
                profile.updateTrack(m.videoId, m.normKey) { it.copy(imported = true, plays = it.plays + 1) }
                profile.updateArtist(m.artistKey, m.artistName) { it.copy(plays = it.plays + 1) }
            }
            if (historyLoaded && history.isNotEmpty()) {
                historyHead = history.take(HISTORY_HEAD).map { it.videoId }
                lastHistoryImportAt = now
                val raw = historyHead.joinToString(",") + ";" + now
                writer.trySend { store.setKv(KV_HISTORY_HEAD, raw) }
            }
            for (a in libArtists) {
                val key = a.id
                if (profile.artistState(key)?.libraryImported == true) continue
                profile.applyArtistWeight(key, a.name, cfg.importLibraryArtistWeight, now)
                profile.updateArtist(key, a.name) { it.copy(libraryImported = true) }
            }
            lastImportAt = now
            cpu { addToPoolLocked(newCands) }
            flushProfileLocked()
            // очередь волны не трогаем: изменения профиля учтутся при ближайшей перестройке хвоста
        }
    }

    /**
     * Записи истории, появившиеся после прошлого импорта: всё, что выше первого места, где подряд идут два трека из прошлой
     * «головы» истории (повторно прослушанный трек всплывает наверх и тоже считается новым). Без «головы» — всё.
     */
    private fun newHistoryEntries(history: List<Track>): List<Track> {
        if (historyHead.isEmpty()) return history
        val head = historyHead.toHashSet()
        for (i in history.indices) {
            val a = history[i].videoId in head
            val b = i + 1 >= history.size || history[i + 1].videoId in head
            if (a && b) return history.subList(0, i)
        }
        return history
    }

    override suspend fun resetProfile() {
        ready.await()
        lock.withLock {
            profileEpoch++
            localLikeAt.clear()
            profile.reset()
            favoriteArtists = emptyList()
            session?.resetDirection()
            session?.sequence?.clear()
            playedTracks.clear()
            tasteCarry.clear(); session?.taste?.clear()
            lastImportAt = Long.MIN_VALUE / 2; lastFullLikesSync = Long.MIN_VALUE / 2; historyHead = emptyList(); lastHistoryImportAt = 0L
            writer.trySend { store.clearProfile(); store.setKv(KV_FAVORITES, null); store.setKv(KV_HISTORY_HEAD, null); store.setKv(KV_TASTE, null) }
            if (session != null) { queue.clear(); cpu { fillQueueLocked() } } else publishLocked()
        }
    }

    // ═════════════════════════ загрузка ═════════════════════════

    private suspend fun loadPersisted() {
        try {
            profile.load(store.loadProfile())
            val now = clock()
            store.getKv(KV_FAVORITES)?.takeIf { it.isNotEmpty() }?.let { raw ->
                favoriteArtists = raw.split("\u0002").mapNotNull {
                    val p = it.split("\u0001", limit = 2)
                    if (p.size == 2) ArtistSummary(p[0], p[1]) else null
                }
            }
            store.getKv(KV_HISTORY_HEAD)?.takeIf { it.contains(';') }?.let { raw ->
                historyHead = raw.substringBefore(';').split(',').filter { it.isNotEmpty() }
                lastHistoryImportAt = raw.substringAfter(';').toLongOrNull() ?: 0L
            }
            moodCats = store.loadMoodCategories()
            graph.load(store.loadRadioEdges(now - cfg.radioGraphTtlDays * DAY_MS), now)
            val cands = store.loadCandidates(now - cfg.candidateTtlDays * DAY_MS)
            lock.withLock {
                for (c in cands) { langIndex.observe(c.meta); metaCache[c.videoId] = c.meta }
                cpu { addToPoolLocked(cands, persist = false) }
                graph.rebuildArtists()
                tasteCarry.load(store.getKv(KV_TASTE))
            }
            writer.trySend { store.pruneEvents(now - cfg.eventRetentionDays * DAY_MS); store.pruneCandidates(now - cfg.candidateTtlDays * DAY_MS); store.pruneRadioEdges(now - cfg.radioGraphTtlDays * DAY_MS) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
        } finally { ready.complete(Unit) }
    }

    // ═════════════════════════ события ═════════════════════════

    /** Обработка события воспроизведения (вызывается подпиской на шину; открыт для тестов). */
    internal suspend fun handleEvent(e: PlaybackEvent) { ready.await(); lock.withLock { cpu { onEvent(e) } } }

    private fun metaFor(t: Track): TrackMeta = metaCache[t.videoId] ?: tagger.meta(t).also { metaCache[t.videoId] = it }

    private fun onEvent(e: PlaybackEvent) {
        val now = clock()
        val s = session
        val meta = metaFor(e.track)
        val vid = meta.videoId
        val isWave = e.source is QueueSource.Wave || (e.source == null && s != null && s.sequence.any { it.videoId == vid })
        val ws = if (isWave) s else null
        val bucket = ctxBucketOf(now)
        val character = s?.settings?.character ?: WaveCharacter.DEFAULT
        val item = ws?.sequence?.lastOrNull { it.videoId == vid }
        if (e is PlaybackEvent.Liked || e is PlaybackEvent.Unliked || e is PlaybackEvent.Disliked) localLikeAt[vid] = now

        fun feedback(w: Double, tagFactor: Double = 1.0, includeArtist: Boolean = true) {
            profile.applyWeight(meta.artistKey, vid, meta.tags, w, now, bucket, tagFactor, includeArtist)
            profile.registerEvent(bucket, now)
        }

        when (e) {
            is PlaybackEvent.Started -> {
                profile.markPlayed(meta, now)
                if (ws != null) {
                    playedTracks.addLast(e.track)
                    while (playedTracks.size > cfg.playedHistoryLimit) playedTracks.removeFirst()
                    if (ws.tracksSinceRebuild >= cfg.rebuildEvery) rebuildTailLocked() else publishLocked()
                }
            }
            is PlaybackEvent.Completed -> {
                val sig = Signals.complete(cfg, e.playedMs, e.track.durationMs ?: 0L)
                feedback(sig.weight)
                profile.updateTrack(vid, meta.normKey) { it.copy(completions = it.completions + 1) }
                record("COMPLETE", e, e.playedMs, e.track.durationMs ?: 0, ws, bucket, now)
                if (ws != null) {
                    ws.skipStreak = 0; ws.temperatureBump = 0.0; ws.safeModeLeft = 0; ws.skipExclude.clear()
                    ws.updateVec(cfg.sessionLambda, meta.tags, sig.weight)
                    ws.addEvidence(vid, meta.artistKey, sig.weight, cfg.sessionEvidenceLambda)
                    learnStyleLocked(ws, meta, sig.weight * cfg.styleCompleteGain, liked = isLikedMeta(meta), skipped = false)
                    ws.noteSeedOutcome(item?.seedKey, sig.weight > 0)
                    ws.noteOutcome(sig.weight > 0, cfg.outcomeAlpha)
                    noteExploitLocked(ws, item, sig.weight > 0)
                    item?.outcome = Outcome.COMPLETED
                    item?.source?.let { bumpSource(ws, it) }
                    // пересев в реальном времени: радио дослушанного трека вливается в пул и граф соседства
                    if (sig.weight >= cfg.wComplete * 0.9 && !graph.has(vid)) launchRadioFetch(vid, "trk:$vid", CandSource.R_TRK)
                }
            }
            is PlaybackEvent.Skipped -> {
                val known = profile.isLiked(vid) || profile.trackPlays(vid) >= cfg.knownPlaysThreshold
                val streak = (ws?.skipStreak ?: 0) + 1
                val dur = if (e.durationMs > 0) e.durationMs else (e.track.durationMs ?: 0L)
                val cold = profile.totalEvents < cfg.coldStartEvents
                val sig = Signals.skip(cfg, e.positionMs, dur, known, streak, character, cold, isWave)
                profile.updateTrack(vid, meta.normKey) { it.copy(skips = it.skips + 1) }
                if (sig.accidental) {
                    item?.outcome = Outcome.SKIPPED
                } else {
                    feedback(sig.weight)
                    record("SKIP", e, e.positionMs, dur, ws, bucket, now)
                    if (ws != null) {
                        ws.addEvidence(vid, meta.artistKey, sig.weight, cfg.sessionEvidenceLambda)
                        // сессионный «стиль»: пропуск знакомого/лайкнутого трека весит как пропуск незнакомого (лайк не гасит пропуск)
                        val sw = Signals.skip(cfg, e.positionMs, dur, false, streak, character, false, true).weight
                        learnStyleLocked(ws, meta, if (sw < 0) sw * cfg.styleSkipBoost else sw, liked = isLikedMeta(meta), skipped = sw < -0.2)
                        if (sig.weight < 0) {
                            ws.noteSeedOutcome(item?.seedKey, false)
                            ws.noteOutcome(false, cfg.outcomeAlpha)
                            noteExploitLocked(ws, item, false)
                            // негативный сид: рёбра его радио вычитают из соседей (в пул они не попадают)
                            if (!graph.has(vid)) launchRadioFetch(vid, "trk:$vid", CandSource.R_TRK, edgesOnly = true)
                        }
                        if (sig.weight < 0) {
                            ws.skipStreak = streak
                            ws.updateVec(cfg.sessionLambda, meta.tags, sig.weight)
                            ws.skipped.addLast(SkipRecord(meta.tags, meta.artistKey, ws.handedOut))
                            while (ws.skipped.size > 6) ws.skipped.removeFirst()
                            item?.outcome = Outcome.SKIPPED
                            trackNewSkipsLocked(ws)
                            onSkipStreakLocked(ws, streak)
                        } else {
                            ws.skipStreak = 0
                            ws.updateVec(cfg.sessionLambda, meta.tags, sig.weight)
                            item?.outcome = Outcome.COMPLETED
                        }
                    }
                }
            }
            is PlaybackEvent.Liked -> {
                val first = !profile.isLiked(vid)
                val w = Signals.like(cfg, character)
                feedback(w)
                profile.updateTrack(vid, meta.normKey) { it.copy(liked = true) }
                if (first) profile.updateArtist(meta.artistKey, meta.artistName) { it.copy(likedTracks = it.likedTracks + 1) }
                record("LIKE", e, 0, 0, ws, bucket, now)
                if (ws != null) {
                    ws.skipStreak = 0
                    learnStyleLocked(ws, meta, w * 0.5, liked = false, skipped = false, track = false)
                    ws.updateVec(1.0, meta.tags, w)
                    ws.addEvidence(vid, meta.artistKey, w, cfg.sessionEvidenceLambda)
                    item?.source?.let { bumpSource(ws, it) }
                    val key = "like:$vid"
                    ws.boostSeeds.add(BoostSeed(key, cfg.likeRadioTracks))
                    launchRadioFetch(vid, key, CandSource.R_TRK)
                    rebuildTailLocked()
                }
            }
            is PlaybackEvent.Unliked -> {
                if (profile.isLiked(vid)) {
                    profile.revertWeight(meta.artistKey, vid, meta.tags, cfg.wLike, now, bucket)
                    profile.registerEvent(bucket, now)
                    profile.updateTrack(vid, meta.normKey) { it.copy(liked = false) }
                    profile.updateArtist(meta.artistKey, meta.artistName) { it.copy(likedTracks = (it.likedTracks - 1).coerceAtLeast(0)) }
                    record("UNLIKE", e, 0, 0, ws, bucket, now)
                }
            }
            is PlaybackEvent.Disliked -> {
                // трек: перманентный бан; теги и трек — штраф ×2 для тегов; артисту — сильный штраф (H = 365 дн)
                profile.banTrack(vid, meta.normKey, now)
                feedback(cfg.wDislike, tagFactor = cfg.dislikeTagFactor, includeArtist = false)
                profile.applyStrongArtistPenalty(meta.artistKey, cfg.dislikeArtistRaw, now, bucket)
                var cnt = 0
                profile.updateArtist(meta.artistKey, meta.artistName) { cnt = it.dislikeCount + 1; it.copy(dislikeCount = cnt) }
                if (cnt >= cfg.artistBanAfterDislikes) profile.banArtist(meta.artistKey, meta.artistName, now)
                record("DISLIKE", e, 0, 0, s, bucket, now)
                if (s != null) {
                    learnStyleLocked(s, meta, cfg.wDislike * 0.6, liked = false, skipped = false, track = false)
                    s.blockedArtists[meta.artistKey] = cfg.dislikedArtistSessionBlock
                    s.updateVec(1.0, meta.tags, -cfg.dislikeTagFactor)
                    s.addEvidence(vid, meta.artistKey, cfg.wDislike, cfg.sessionEvidenceLambda)
                    purgeQueueLocked { it.cand.meta.artistKey == meta.artistKey || it.cand.videoId == vid || it.cand.meta.normKey == meta.normKey }
                    rebuildTailLocked()
                }
            }
            is PlaybackEvent.AddedToPlaylist -> {
                feedback(cfg.wAddToPlaylist)
                record("ADD_PL", e, 0, 0, ws, bucket, now)
            }
        }
        flushProfileLocked()
    }

    /**
     * Сессионная модель вкуса по стилю: сдвигает веса тегов и «соседних» артистов трека (влияет на скоринг всех кандидатов
     * сразу). [liked]/[skipped] — учёт исходов лайкнутых треков: ранние пропуски лайкнутых снижают их долю в волне.
     */
    private fun learnStyleLocked(s: WaveSession, meta: TrackMeta, w: Double, liked: Boolean, skipped: Boolean, track: Boolean = true) {
        if (w != 0.0) s.taste.learn(meta.tags, meta.artistKey, w, cfg.styleLambda, cfg.styleLambdaNeg)
        if (w >= cfg.confirmArtistWeight) s.confirmedArtists += meta.artistKey else if (w <= -0.3) s.confirmedArtists -= meta.artistKey
        // стиль трека уже заметно «в минусе» (несколько пропусков похожего): подкачка других жанров — иначе пул замкнут на старом вкусе
        if (w < 0 && !offline && s.handedOut - s.lastPivotAt >= cfg.stylePivotGap) {
            val x = s.taste.tagScore(meta.tags) + cfg.styleNeighbourGain * s.taste.neighbourScore(meta.artistKey, graph::artistSim2)
            if (x <= -cfg.stylePivotThreshold) {
                s.lastPivotAt = s.handedOut; s.exploreGenres = true
                // стиль, от которого уходим, не должен доигрываться из уже собранного хвоста очереди
                queue.removeAll { !it.locked }; rebuildTailLocked()
                if (refillJob?.isActive != true) launchRefill(force = true)
            }
        }
        if (track && liked) {
            s.likedOutcomes.addLast(skipped)
            while (s.likedOutcomes.size > cfg.likedSkipWindow) s.likedOutcomes.removeFirst()
        }
    }

    /** Исход знакомого/смежного выбора → детектор смены вкуса (CUSUM); при срабатывании — [onTasteChangeLocked]. */
    private fun noteExploitLocked(s: WaveSession, item: SeqItem?, hit: Boolean) {
        if (item == null || item.outcome != Outcome.PENDING) return
        if (item.cls != SlotClass.FAMILIAR && item.cls != SlotClass.ADJACENT) return
        if (profile.totalEvents < cfg.coldStartEvents) return
        if (s.noteExploitOutcome(hit, cfg.learn)) { onTasteChangeLocked(s); return }
        // подозрение на смену вкуса (статистика CUSUM выше порога подозрения): каждый промах «предсказанно хорошего»
        // понемногу забывает накопленное — память укорачивается непрерывно, ещё до срабатывания детектора
        if (!hit && s.cusum >= cfg.learn.changeSuspect) {
            if (cfg.learn.changeSuspectForget < 1.0) profile.forgetPositive(cfg.learn.changeSuspectForget)
            // подозрение: дешёвая разведка — подкачать треки других жанров (только пул, выбор не навязывается)
            if (cfg.learn.suspectExplore && !s.exploreRefillDone) { s.exploreRefillDone = true; s.exploreGenres = true; launchRefill(force = true) }
        }
        if (hit && s.cusum == 0.0) s.exploreRefillDone = false
    }

    /**
     * Смена вкуса: то, что модель считала хорошим, массово пропускают. Накопленные оценки (аффинити, граф через оценки
     * треков, теги) сильно забываются, статистика классов слотов сбрасывается, на [WaveConfig.changeBoostTracks] треков —
     * больше исследования без «якорей» старого; очередь перестраивается, подкачка — с исследованием жанров.
     */
    private fun onTasteChangeLocked(s: WaveSession) {
        profile.forgetPositive(cfg.learn.changeForget)
        s.resetOutcomes()
        s.driftBoostLeft = cfg.learn.changeBoostTracks
        s.forcedFamiliar = 0
        purgeQueueLocked { !it.locked }
        rebuildTailLocked()
        launchRefill(force = true)
    }

    private fun bumpSource(s: WaveSession, src: CandSource) {
        s.srcBoost[src] = ((s.srcBoost[src] ?: 0.0) + cfg.srcBoostStep).coerceAtMost(cfg.srcBoostMax)
    }

    /** После двух ранних пропусков подряд «новых» треков следующий слот — знакомый (2.4). */
    private fun trackNewSkipsLocked(s: WaveSession) {
        val last = s.sequence.filter { it.isNew && it.outcome != Outcome.PENDING }.takeLast(2)
        if (last.size == 2 && last.all { it.outcome == Outcome.SKIPPED }) s.forcedFamiliar = 1
    }

    /** Реакции на серии пропусков (2.5): 1 — штраф кластера; 2 — чистка похожих; 3 — смена направления; 5 — безопасный режим. */
    private fun onSkipStreakLocked(s: WaveSession, streak: Int) {
        val recent = s.skipped.toList()
        when {
            streak >= cfg.safeModeStreak -> {
                s.safeModeLeft = cfg.safeModeTracks
                purgeQueueLocked { !it.locked }
                rebuildTailLocked()
            }
            streak == cfg.directionChangeStreak -> changeDirectionLocked(s)
            streak == 2 || streak == 4 -> {
                val last2 = recent.takeLast(2)
                purgeQueueLocked { q ->
                    !q.locked && (last2.any { sk -> sk.artistKey == q.cand.meta.artistKey || Tags.cosine(q.cand.meta.tags, sk.tags) > cfg.skipSimilarRemoveCos } ||
                        q.cand.seedKey?.let { k -> s.isFailedSeed(k, cfg.failedSeedMinSkips, cfg.failedSeedRate) } == true)
                }
                s.skipExclude.clear(); s.skipExclude.addAll(last2)
                for (r in last2) s.blockedArtists[r.artistKey] = cfg.skipArtistBlockTracks
                if (streak == 2) { s.temperatureBump += cfg.skipStreakTemperatureBump; s.forcedAdjacent = 1 }
                rebuildTailLocked()
            }
            else -> rebuildTailLocked()
        }
    }

    private fun changeDirectionLocked(s: WaveSession) {
        val skipped = s.skipped.toList().takeLast(cfg.directionChangeStreak)
        val sum = HashMap<String, Float>()
        for (r in skipped) for ((t, w) in r.tags) if (w > 0) sum.merge(t, w, Float::plus)
        sum.entries.sortedByDescending { it.value }.take(cfg.avoidTagsCount).forEach { s.avoidTags[it.key] = cfg.avoidTagsTtlTracks }
        // новый seed: трек профиля, наименее похожий на пропущенные
        val now = clock()
        // новый seed: недавно понравившийся трек этой сессии (если был), иначе трек профиля, наименее похожий на пропущенные;
        // сиды «провалившихся» радио и артисты со свежими пропусками исключаются (иначе при дрейфе вкуса тянем старое)
        val lam = cfg.sessionEvidenceLambda
        fun bad(id: String): Boolean {
            val m = metaCache[id] ?: return true
            return profile.isTrackBanned(id, m.normKey, now) || s.isFailedSeed("trk:$id", cfg.failedSeedMinSkips, cfg.failedSeedRate) ||
                s.sessionArtist(m.artistKey, lam) < 0.0 || s.skipped.any { it.artistKey == m.artistKey }
        }
        val seedId = s.sequence.asReversed().take(30).filter { it.outcome == Outcome.COMPLETED && s.sessionTrack(it.videoId, lam) > 0.5 }
            .map { it.videoId }.firstOrNull { !bad(it) }
            ?: profile.topTracks(40, now).firstOrNull { id -> !bad(id) && Tags.cosine(metaCache[id]!!.tags, sum) < cfg.changeDirectionOtherCos }
        purgeQueueLocked { !it.locked }
        s.forcedFamiliar = 1
        if (seedId != null) {
            val key = "dir:$seedId"
            s.seedKey = key; s.seedBias = 0.8
            s.boostSeeds.add(BoostSeed(key, 3))
            launchRadioFetch(seedId, key, CandSource.R_TRK)
        }
        rebuildTailLocked()
    }

    private fun purgeQueueLocked(pred: (QItem) -> Boolean) { queue.removeAll(pred) }

    private fun record(type: String, e: PlaybackEvent, playedMs: Long, durMs: Long, s: WaveSession?, bucket: Int, now: Long) {
        val se = StoredEvent(
            videoId = e.track.videoId, artistKey = TagHeuristics.artistKeyOf(e.track), startedAt = now, playedMs = playedMs, durationMs = durMs,
            type = type, sessionId = s?.id ?: "-", source = e.source?.let { it::class.simpleName } ?: "-",
            settingsHash = s?.settings.hashCode(), ctxBucket = bucket, skipStreak = s?.skipStreak ?: 0,
        )
        writer.trySend { store.appendEvent(se) }
    }

    private fun flushProfileLocked() {
        val d = profile.drainDirty()
        if (!d.isEmpty) writer.trySend { store.saveProfileDelta(d) }
    }

    // ═════════════════════════ очередь ═════════════════════════

    private fun activePoolLocked(): Collection<Candidate> = if (offline) offlinePool.values else pool.values

    private fun seqItemOf(q: QItem) =
        SeqItem(q.cand.meta, q.cls, q.isNew, q.cand.seedKey, q.cand.source, level = q.level, liked = q.liked)

    /** Достроить очередь до [WaveConfig.queueSize] (первые locked-элементы сохраняются). */
    internal fun fillQueueLocked(likedOverflow: Int = 0) {
        val s = session ?: return
        val now = clock()
        val bucket = ctxBucketOf(now)
        val params = WaveParams.resolve(cfg, s, profile)
        val scorer = Scorer(cfg, profile, s, params, now, bucket, graph)
        val cands = activePoolLocked()
        val seq = ArrayList<SeqItem>(s.sequence.takeLast(cfg.recentTracksGap))
        for (q in queue) seq += seqItemOf(q)
        val seedPicks = HashMap<String, Int>()
        for (q in queue) boostKeysOf(q.cand, s).forEach { seedPicks.merge(it, 1, Int::plus) }

        // форсированное начало seed-волны
        while (s.seedForced.isNotEmpty() && queue.size < cfg.queueSize) {
            val id = s.seedForced.removeFirst()
            val c = cands.firstOrNull { it.videoId == id } ?: continue
            if (profile.isTrackBanned(c.videoId, c.meta.normKey, now)) continue
            val q = QItem(c, SlotClass.FAMILIAR, false, true, 0.0, 0, selector.isLikedTrack(c))
            queue += q; seq += seqItemOf(q)
        }
        // Лайкнутые пользователем треки — меньшинство волны: не больше доли likedShare в окне likedShareWindow (селектор, правило likedCap;
        // иначе сотни импортированных лайков с высоким скором вытесняют незнакомое; «Любимое» и офлайн — без ограничения).
        // Доля снижается пропусками лайкнутых в этой сессии. [likedOverflow] — сколько лайкнутых сверх лимита допустимо, когда незнакомого
        // взять негде (сеть не ответила): лучше один-два знакомых, чем пустая очередь.
        val capLiked = !offline && params.character != WaveCharacter.FAVORITE && cfg.likedMaxShare < 1.0
        var overflow = likedOverflow
        while (queue.size < cfg.queueSize) {
            var pick = selector.pick(cands, s, scorer, seq, now, bucket, seedPicks, likedCap = capLiked)
            if (pick == null && capLiked && overflow > 0) {
                pick = selector.pick(cands, s, scorer, seq, now, bucket, seedPicks, likedCap = false)
                if (pick != null && selector.isLikedTrack(pick.candidate)) overflow--
            }
            if (pick == null) break
            levelCounts[pick.level]++
            val liked = selector.isLikedTrack(pick.candidate)
            val q = QItem(pick.candidate, pick.cls, pick.isNew, false, pick.score, pick.level, liked)
            queue += q; seq += seqItemOf(q)
            if (s.forcedFamiliar > 0 && pick.cls == SlotClass.FAMILIAR) s.forcedFamiliar--
            if (s.forcedAdjacent > 0 && pick.cls == SlotClass.ADJACENT) s.forcedAdjacent--
            boostKeysOf(pick.candidate, s).forEach { seedPicks.merge(it, 1, Int::plus) }
        }
        publishLocked()
    }

    /** Полная перестройка непривязанной части очереди по свежему профилю. */
    internal fun rebuildTailLocked() {
        val s = session ?: return
        queue.removeAll { !it.locked }
        s.tracksSinceRebuild = 0
        fillQueueLocked()
    }

    /** Ключи активных бустов, к которым относится кандидат (по seedKey или по радио трека-сида в графе). */
    private fun boostKeysOf(c: Candidate, s: WaveSession): List<String> =
        s.boostSeeds.filter { b -> b.seedKey == c.seedKey || c.videoId in graph.neighbours(b.seedKey.substringAfter(':'), cfg.boostNeighbours) }.map { it.seedKey }

    private fun handOutLocked(n: Int): List<Track> {
        val s = session ?: return emptyList()
        val out = ArrayList<Track>(n)
        repeat(n) {
            if (queue.isEmpty()) return@repeat
            val q = queue.removeAt(0)
            s.sequence += seqItemOf(q)
            if (s.sequence.size > 400) s.sequence.subList(0, 100).clear()
            s.handedOut++
            s.tracksSinceRebuild++
            s.tickTrack()
            if (s.seedBias > 0) s.seedBias = (s.seedBias - cfg.seedBiasDecayPerTrack).coerceAtLeast(0.0)
            if (s.safeModeLeft > 0) s.safeModeLeft--
            boostKeysOf(q.cand, s).forEach { k -> s.boostSeeds.firstOrNull { it.seedKey == k }?.let { b -> b.remaining-- } }
            s.boostSeeds.removeAll { it.remaining <= 0 }
            out += q.cand.meta.track
        }
        publishSlotsLocked(s)
        publishLocked()
        return out
    }

    private fun publishSlotsLocked(s: WaveSession) {
        val seq = s.sequence
        diag.recordSlots(WaveSlotShares(
            total = seq.size,
            familiar = seq.count { it.cls == SlotClass.FAMILIAR },
            adjacent = seq.count { it.cls == SlotClass.ADJACENT },
            novel = seq.count { it.cls == SlotClass.NOVEL },
            other = seq.count { it.cls != SlotClass.FAMILIAR && it.cls != SlotClass.ADJACENT && it.cls != SlotClass.NOVEL },
            liked = seq.count { isLikedMeta(it.meta) },
        ))
    }

    private fun publishLocked() {
        val s = session
        val cur = _state.value
        _state.value = cur.copy(
            active = s != null,
            seed = s?.seed ?: cur.seed,
            settings = s?.settings ?: cur.settings,
            offline = offline,
            upcoming = queue.map { it.cand.meta.track },
            played = playedTracks.toList(),
        )
    }

    private fun persistSessionLocked() {
        val s = session ?: return
        val snap = SessionSnapshot(
            id = s.id, startedAt = s.startedAt,
            activity = s.settings.activity?.name, character = s.settings.character.name, mood = s.settings.mood?.name, language = s.settings.language?.name,
            seedType = s.seed::class.simpleName,
            seedId = when (val sd = s.seed) {
                is WaveSeed.ByTrack -> sd.track.videoId; is WaveSeed.ByArtist -> sd.artistId
                is WaveSeed.ByAlbum -> sd.albumId; is WaveSeed.ByPlaylist -> sd.playlistId; WaveSeed.MyWave -> null
            },
            sessionVec = HashMap(s.sessionVec), avoidTags = HashMap(s.avoidTags), skipStreak = s.skipStreak,
            temperature = WaveParams.resolve(cfg, s, profile).temperature.toFloat(),
            srcBoost = s.srcBoost.mapKeys { it.key.name }, queue = queue.map { it.cand.videoId },
        )
        writer.trySend { store.saveSession(snap) }
    }

    /** Размер буфера подходящих кандидатов (цель ≥ [WaveConfig.minBuffer]). */
    internal fun eligibleCountLocked(): Int {
        val s = session ?: return pool.size
        val now = clock()
        val params = WaveParams.resolve(cfg, s, profile)
        val scorer = Scorer(cfg, profile, s, params, now, ctxBucketOf(now), graph)
        val recent = s.sequence.takeLast(cfg.recentTracksGap).map { it.videoId }.toHashSet()
        return activePoolLocked().count { c ->
            val m = c.meta
            c.videoId !in recent && !profile.isTrackBanned(m.videoId, m.normKey, now) && !profile.isArtistBanned(m.artistKey, now) &&
                !s.blockedArtists.containsKey(m.artistKey) && scorer.languageOk(m) && !scorer.activityExcluded(m) &&
                (profile.lastPlayedAt(m.videoId, m.normKey)?.let { now - it >= cfg.recentDays * DAY_MS } ?: true)
        }
    }

    // ═════════════════════════ seed ═════════════════════════

    private fun applySeedLocked(s: WaveSession, seed: WaveSeed, res: Pair<String, List<Candidate>>?) {
        val now = clock()
        when (seed) {
            is WaveSeed.ByTrack -> {
                val m = metaFor(seed.track)
                profile.applyArtistWeight(m.artistKey, m.artistName, cfg.wSeedStart, now)
                s.updateVec(1.0, m.tags, cfg.wSeedStart)
            }
            is WaveSeed.ByArtist -> profile.applyArtistWeight(seed.artistId, seed.name, cfg.wSeedStart, now)
            else -> {}
        }
        flushProfileLocked()
        val (key, cands) = res ?: return
        if (cands.isEmpty()) return
        addToPoolLocked(cands)
        s.seedKey = key
        s.seedBias = 1.0
        val ordered = cands.sortedBy { it.seedOrder }
        val forced = LinkedHashSet<String>()
        // ByTrack: сам трек и ближайшие из радио; остальные — первые по порядку близости
        if (seed is WaveSeed.ByTrack) forced += seed.track.videoId
        for (c in ordered) { if (forced.size >= cfg.seedForcedTracks) break; forced += c.videoId }
        s.seedForced.addAll(forced)
        // направление сессии — теги seed-кандидатов (первые 5)
        for (c in ordered.take(5)) s.updateVec(1.0, c.meta.tags, 0.3)
    }

    // ═════════════════════════ пул ═════════════════════════

    private fun addToPoolLocked(cands: Collection<Candidate>, persist: Boolean = true) {
        if (cands.isEmpty()) return
        val now = clock()
        val added = ArrayList<Candidate>()
        if (persist) recordEdgesLocked(cands, now)
        for (c in cands) {
            artistTags.observe(c.meta)
        }
        for (c0 in cands) {
            val c = c0.copy(meta = artistTags.apply(c0.meta))
            val m = c.meta
            if (profile.isTrackBanned(m.videoId, m.normKey, now)) continue
            metaCache[m.videoId] = m
            val old = pool[m.videoId]
            if (old != null) {
                val merged = mergeMeta(old.meta, m)
                // членство в нескольких радио накапливаем (collaborative-сигнал «соседство»)
                val newSeeds = (old.seeds + listOfNotNull(c.seedKey) + c.seeds).filter { it != old.seedKey }.toSet()
                // трек, пришедший из нескольких источников (например, и «Главная», и чарт), относим к наиболее доверенному для характера
                val better = c.source != old.source && sourcePrior(c.source) > sourcePrior(old.source) + 1e-9
                if (merged !== old.meta || newSeeds != old.seeds || better) {
                    pool[m.videoId] = old.copy(meta = merged, seedKey = old.seedKey ?: c.seedKey, seeds = newSeeds,
                        source = if (better) c.source else old.source, prior = if (better) c.prior else old.prior)
                    metaCache[m.videoId] = merged
                    if (merged !== old.meta) added += pool.getValue(m.videoId)
                }
                continue
            }
            val dupId = normIndex[m.normKey]
            if (cfg.duplicateTitleDedupe && dupId != null && dupId != m.videoId && pool.containsKey(dupId)) continue
            pool[m.videoId] = c
            normIndex[m.normKey] = m.videoId
            added += c
        }
        if (artistTags.version != retaggedVersion) { retaggedVersion = artistTags.version; retagPoolLocked(added) }
        inferGraphTagsLocked()
        if (pool.size > cfg.poolMax) evictLocked()
        if (persist && added.isNotEmpty()) writer.trySend { store.saveCandidates(added) }
    }

    private fun sourcePrior(src: CandSource): Double =
        cfg.sourcePriors[session?.settings?.character ?: WaveCharacter.DEFAULT]?.get(src) ?: 0.3

    /** Радио трека (seedKey trk:/like:/dir:) → рёбра графа соседства в порядке выдачи; пишутся в Room. */
    private fun recordEdgesLocked(cands: Collection<Candidate>, now: Long) {
        val byTrackSeed = cands.filter { c -> EDGE_PREFIXES.any { c.seedKey?.startsWith(it) == true } }
            .groupBy { it.seedKey!!.substringAfter(':') }
        if (byTrackSeed.isEmpty()) return
        for (c in cands) if (metaCache[c.videoId] == null) metaCache[c.videoId] = c.meta   // артисты соседей нужны графу артистов
        val out = HashMap<String, List<String>>()
        for ((seedId, list) in byTrackSeed) {
            val ids = list.sortedBy { it.seedOrder }.map { it.videoId }.filter { it != seedId }.distinct()
            if (ids.size < 3) continue
            graph.put(seedId, ids, now)
            out[seedId] = ids
        }
        if (out.isNotEmpty()) writer.trySend { store.saveRadioEdges(out, now) }
    }

    private var inferredGraphVersion = -1

    /**
     * Трекам пула без жанровых тегов выводим их из соседей по графу радио (взвешенно, с порогом уверенности): так сессионная модель стиля
     * видит и кандидатов без разметки (теги из радио/чартов почти пустые), а не только размеченных. Пересчёт — только при изменении графа.
     */
    private fun inferGraphTagsLocked() {
        if (graph.version == inferredGraphVersion || graph.size == 0) return
        inferredGraphVersion = graph.version
        for ((id, c) in pool.entries.toList()) {
            if (c.meta.tags.keys.any { it.startsWith("genre:") }) continue
            val inferred = graph.inferGenreTags(id) { metaCache[it]?.tags }
            if (inferred.isEmpty()) continue
            val m = c.meta.withExtraTags(inferred.map { (t, w) -> TagEntry(t, TagSource.GRAPH_PROP, w) })
            pool[id] = c.copy(meta = m); metaCache[id] = m
        }
    }

    /** Артист-уровень: после новых разметок переносим теги артистов на уже лежащие в пуле треки. */
    private fun retagPoolLocked(added: MutableList<Candidate>) {
        for ((id, c) in pool.entries.toList()) {
            val m = artistTags.apply(c.meta)
            if (m !== c.meta) { val nc = c.copy(meta = m); pool[id] = nc; metaCache[id] = m }
        }
    }

    private fun mergeMeta(old: TrackMeta, new: TrackMeta): TrackMeta {
        val have = old.tagEntries.map { it.tag to it.source }.toHashSet()
        val extra = new.tagEntries.filter { (it.tag to it.source) !in have }
        if (extra.isEmpty()) return old
        // RADIO_PROP слабее прямой разметки: если появилась «настоящая» — выбрасываем пропагацию
        val hasReal = extra.any { it.source == TagSource.MOOD_PL }
        val base = if (hasReal) old.tagEntries.filter { it.source != TagSource.RADIO_PROP } else old.tagEntries
        return old.copy(tagEntries = base + extra)
    }

    private fun evictLocked() {
        val s = session
        val keep = s?.sequence?.takeLast(50)?.map { it.videoId }?.toHashSet() ?: emptySet()
        val queued = queue.map { it.cand.videoId }.toHashSet()
        val victims = pool.values.filter { it.videoId !in keep && it.videoId !in queued && it.source != CandSource.SEED }
            .sortedBy { it.fetchedAt }.take(pool.size - cfg.poolMax)
        for (v in victims) { pool.remove(v.videoId); if (normIndex[v.meta.normKey] == v.videoId) normIndex.remove(v.meta.normKey) }
    }

    /** Любимые треки профиля без сети (источник LIB из локальной статистики). */
    private suspend fun loadLocalLibLocked() {
        val now = clock()
        val ids = profile.topTracks(120, now).filter { pool[it] == null }
        if (ids.isEmpty()) return
        val metas = store.loadMetas(ids)
        val cands = ids.mapNotNull { id -> (metas[id] ?: metaCache[id])?.let { Candidate(it, CandSource.LIB, "lib", now, 0.5f) } }
        addToPoolLocked(cands, persist = false)
    }

    private suspend fun loadOfflinePoolLocked() {
        val now = clock()
        val tracks = try { downloads.downloadedTracks() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val cached = store.loadMetas(tracks.map { it.videoId })
        offlinePool.clear()
        for (t in tracks.take(cfg.offlinePoolMax)) {
            val m = cached[t.videoId] ?: metaCache[t.videoId] ?: tagger.meta(t)
            // трек из загрузок — актуальный объект Track (может отличаться от кэша)
            val meta = m.copy(track = t)
            metaCache[t.videoId] = meta
            if (profile.isTrackBanned(meta.videoId, meta.normKey, now)) continue
            offlinePool[t.videoId] = Candidate(meta, CandSource.LIB, "dl", now, 0.5f)
        }
    }

    private suspend fun onNetworkChange(online: Boolean) {
        var refill = false
        lock.withLock {
            val wasOffline = offline
            offline = !online
            if (session == null || wasOffline == offline) { publishLocked(); return@withLock }
            if (offline) loadOfflinePoolLocked() else loadLocalLibLocked()
            queue.clear()
            cpu { fillQueueLocked() }
            refill = !offline
        }
        if (refill) launchRefill(force = false)
    }

    // ═════════════════════════ подкачка кандидатов ═════════════════════════

    private fun scheduleRefillIfLow() {
        scope.launch {
            guarded("проверка буфера") {
                val low = lock.withLock { session != null && !offline && (eligibleCountLocked() < cfg.minBuffer || unfamiliarCountLocked() < cfg.minBuffer / 2) }
                if (low) launchRefill(force = false)
            }
        }
    }

    private fun launchRefill(force: Boolean) {
        if (refillJob?.isActive == true && !force) return
        refillJob = scope.launch { guarded("подкачка") { refillMutex.withLock { doRefill(force) } } }
    }

    private fun launchRadioFetch(videoId: String, seedKey: String, source: CandSource, edgesOnly: Boolean = false) {
        if (offline || !radioInFlight.add(videoId)) return
        scope.launch {
            val anchor = metaCache[videoId]
            val cands = try { provider.radioByTrack(videoId, source, anchor, seedKey) }
            catch (e: CancellationException) { lock.withLock { radioInFlight.remove(videoId) }; throw e }
            catch (_: Exception) { lock.withLock { radioInFlight.remove(videoId) }; return@launch }
            lock.withLock {
                radioInFlight.remove(videoId)
                guarded("радио $seedKey") {
                    cpu { if (edgesOnly) recordEdgesLocked(cands, clock()) else addToPoolLocked(cands) }
                    if (session != null) cpu { rebuildTailLocked() }
                }
            }
        }
    }

    /** Ошибка в фоновой задаче логируется и не роняет долгоживущие корутины движка (AppScope); отмена пробрасывается. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { WaveLog.warn("$what: ${e.message}", e) }
    }

    private fun isLikedMeta(m: TrackMeta): Boolean = profile.isLiked(m.videoId) || m.track.likeStatus == com.volna.music.domain.model.LikeStatus.LIKE

    /** Кандидаты, не являющиеся лайкнутыми треками пользователя (радио, артисты, новинки…), не сыгранные недавно в сессии. */
    internal fun unfamiliarCountLocked(): Int {
        val s = session
        val recent = s?.sequence?.takeLast(cfg.recentTracksGap)?.map { it.videoId }?.toHashSet() ?: emptySet()
        return activePoolLocked().count { it.videoId !in recent && !isLikedMeta(it.meta) }
    }

    internal suspend fun bufferSize(): Int = lock.withLock { eligibleCountLocked() }

    /** Ждёт завершения фоновой подкачки (для тестов и симуляции). */
    internal suspend fun awaitIdle() { refillJob?.join(); refillMutex.withLock { } }

    private suspend fun doRefill(force: Boolean) {
        if (offline) {
            lock.withLock { cpu { loadOfflinePoolLocked(); if (session != null && queue.isEmpty()) fillQueueLocked() } }
            return
        }
        val tasks = lock.withLock { loadLocalLibLocked(); buildPlanLocked(force) }
        if (tasks.isEmpty()) return
        // источники идут параллельно, и каждый вливается в пул сразу по готовности (не после самого медленного): упавший или
        // долгий источник не задерживает остальные; хвост очереди перестраивается после каждого поступления
        val stats = java.util.Collections.synchronizedList(ArrayList<WaveSourceStat>())
        supervisorScope {
            tasks.map { t ->
                async {
                    val (stat, cands) = runTask(t)
                    stats += stat
                    lock.withLock {
                        if (cands.isNotEmpty()) cpu { addToPoolLocked(cands) }
                        // новые кандидаты (в т.ч. под новые настройки) — сразу учитываем в хвосте очереди
                        if (session != null) cpu { if (cands.isNotEmpty()) rebuildTailLocked() else fillQueueLocked() }
                    }
                }
            }.awaitAll()
        }
        lock.withLock {
            val live = activePoolLocked()
            diag.recordRefill(clock(), stats.toList(), live.size, live.count { isLikedMeta(it.meta) })
            if (stats.all { it.count <= 0 }) WaveLog.warn("пополнение: все ${stats.size} источников пусты/упали — волна остаётся на известных треках: " +
                stats.joinToString { "${it.name}=${it.error ?: "0"}" })
        }
    }

    /** Один источник с ретраями; ошибки логируются с причиной (WaveLog) и попадают в диагностику, источник уходит в бэкофф. */
    private suspend fun runTask(t: RefillTask): Pair<WaveSourceStat, List<Candidate>> {
        val t0 = clock()
        var attempt = 0
        var lastError: Throwable? = null
        while (true) {
            attempt++
            try {
                val r = withTimeout(cfg.refillTimeoutMs) { t.run() }
                lock.withLock { fetchedAt[t.name] = clock() }
                if (r.isEmpty()) {
                    WaveLog.warn("источник ${t.name}: пусто (0 кандидатов)")
                    diag.recordEmpty()
                }
                return WaveSourceStat(t.name, t.group, r.size, null, clock() - t0, attempt, clock()) to r
            } catch (e: TimeoutCancellationException) {
                lastError = e
            } catch (e: CancellationException) { throw e
            } catch (e: com.volna.music.domain.NotLoggedInException) {
                lastError = e; break      // гость: повтор бессмысленен
            } catch (e: Exception) {
                lastError = e
            }
            if (attempt > cfg.sourceRetries) break
            delay(cfg.sourceRetryDelayMs * attempt)
        }
        val e = lastError
        val why = when (e) {
            is TimeoutCancellationException -> "таймаут ${cfg.refillTimeoutMs} мс"
            else -> "${e?.javaClass?.simpleName}: ${e?.message?.take(120)}"
        }
        WaveLog.warn("источник ${t.name} (${t.group}) не отработал после $attempt поп.: $why; отключён на ${cfg.sourceBackoffMinutes} мин", e)
        diag.recordError(clock(), "${t.name}: $why")
        lock.withLock { downUntil[t.group] = clock() + cfg.sourceBackoffMinutes * 60_000L }
        return WaveSourceStat(t.name, t.group, -1, why, clock() - t0, attempt, clock()) to emptyList()
    }

    private fun gateOpen(name: String, ttlMs: Long, force: Boolean, now: Long): Boolean =
        force || (fetchedAt[name]?.let { now - it >= ttlMs } ?: true)

    private fun groupUp(group: String, now: Long) = (downUntil[group] ?: 0L) <= now

    /** План подкачки: какие источники и сколько вызовов — по смеси слотов характера (2.3). */
    private fun buildPlanLocked(force: Boolean): List<RefillTask> {
        val now = clock()
        val s = session
        val tasks = ArrayList<RefillTask>()
        val params = s?.let { WaveParams.resolve(cfg, it, profile) }
        val mix = params?.mix ?: cfg.characterParams(WaveCharacter.DEFAULT).mix
        val seedTtl = cfg.seedRefetchMinutes * 60_000L
        val hour = 60L * 60_000L

        if (groupUp("lib", now) && gateOpen("lib", 30 * 60_000L, force, now) && mix.familiar > 0.0)
            tasks += RefillTask("lib", "lib") { provider.library() }

        // R_TRK: любимые и недавно дослушанные/лайкнутые треки
        if (mix.familiar + mix.adjacent + mix.novel > 0.0 && groupUp("rtrk", now)) {
            val recentGood = s?.sequence?.filter { it.outcome == Outcome.COMPLETED }?.takeLast(3)?.map { it.videoId }.orEmpty()
            val top = profile.topTracks(12, now).shuffled(random)
            val seeds = (recentGood.reversed() + top).distinct().filter { gateOpen("trk:$it", seedTtl, false, now) }.take(cfg.refillRadioSeeds)
            for (id in seeds) tasks += RefillTask("trk:$id", "rtrk") {
                provider.radioByTrack(id, CandSource.R_TRK, metaCache[id])
            }
        }
        // R_ART: любимые артисты (профиль) и выбранные на онбординге
        if (mix.adjacent + mix.familiar > 0.0 && groupUp("rart", now)) {
            val fromProfile = profile.topArtists(8, now).map { it.first }
            val fav = if (profile.totalEvents < cfg.matureEvents) favoriteArtists.map { it.id } else emptyList()
            val arts = (fav.shuffled(random) + fromProfile.shuffled(random)).distinct().filter { !it.startsWith("n:") }
                .filter { gateOpen("art:$it", seedTtl, false, now) }
                // холодный старт: выбранные на онбординге любимые артисты — вся опора профиля, берём их шире
                .take(if (profile.totalEvents < cfg.coldStartEvents && fav.isNotEmpty()) cfg.refillColdArtistSeeds else cfg.refillArtistSeeds)
            for (id in arts) tasks += RefillTask("art:$id", "rart") { provider.artistTracks(id, CandSource.R_ART) }
        }
        // SIM_ART: «Похожее» у трека и похожие артисты
        if (mix.novel > 0.04 && groupUp("sim", now)) {
            val base = profile.topTracks(10, now).shuffled(random).firstOrNull { gateOpen("rel:$it", seedTtl, force, now) }
            val baseArtist = profile.topArtists(6, now).map { it.first }.filter { !it.startsWith("n:") }.shuffled(random).firstOrNull { gateOpen("sim:$it", seedTtl, force, now) }
            if (base != null) tasks += RefillTask("rel:$base", "sim") {
                val (cands, artists) = provider.related(base)
                val extra = artists.take(cfg.refillSimilarArtists).flatMap { a -> runCatchingCancellable { provider.artistTracks(a.id, CandSource.SIM_ART, "rel:$base") }.getOrDefault(emptyList()) }
                cands + extra
            }
            else if (baseArtist != null) tasks += RefillTask("sim:$baseArtist", "sim") {
                provider.similarArtists(baseArtist).take(cfg.refillSimilarArtists).flatMap { a ->
                    runCatchingCancellable { provider.artistTracks(a.id, CandSource.SIM_ART, "sim:$baseArtist") }.getOrDefault(emptyList())
                }
            }
        }
        // HOME (под логином)
        if (groupUp("home", now) && gateOpen("home", 30 * 60_000L, force, now)) tasks += RefillTask("home", "home") { provider.home() }
        // MOOD: настроение/занятие/язык или доля MOOD в смеси
        val st = s?.settings
        val hasSettings = st != null && (st.activity != null || st.mood != null || st.language != null)
        if ((hasSettings || mix.mood > 0.04) && groupUp("mood", now)) {
            tasks += RefillTask("mood", "mood") { moodTask(st, params) }
        }
        if (mix.new > 0.03 && groupUp("new", now) && gateOpen("new", hour, force, now)) tasks += RefillTask("new", "new") { provider.newReleases() }
        if (mix.chart > 0.03 && groupUp("chart", now) && gateOpen("chart", hour, force, now)) tasks += RefillTask("chart", "chart") { provider.charts() }
        return tasks
    }

    /** Категории «Настроения и жанры» под настройки; кэш категорий в Room на [WaveConfig.moodCategoryTtlDays]. */
    private suspend fun moodTask(st: WaveSettings?, params: WaveParams?): List<Candidate> {
        val now = clock()
        var cats = lock.withLock { moodCats }
        if (cats.isEmpty() || now - cats.minOf { it.syncedAt } > cfg.moodCategoryTtlDays * DAY_MS) {
            val fresh = provider.moodCategories()
            if (fresh.isNotEmpty()) { cats = fresh; lock.withLock { moodCats = fresh }; writer.trySend { store.saveMoodCategories(fresh) } }
        }
        val chosen = lock.withLock { chooseCategoriesLocked(cats, st, params, now) }
        val out = ArrayList<Candidate>()
        for (c in chosen) out += provider.moodTracks(c)
        return out
    }

    private fun chooseCategoriesLocked(cats: List<StoredMoodCategory>, st: WaveSettings?, params: WaveParams?, now: Long): List<StoredMoodCategory> {
        if (cats.isEmpty()) return emptyList()
        val target = HashMap<String, Double>()
        params?.activity?.tags?.forEach { (t, w) -> target.merge(t, w, Double::plus) }
        params?.moodTags?.forEach { (t, w) -> target.merge(t, w, Double::plus) }
        when (st?.language) {
            com.volna.music.domain.WaveLanguage.RUSSIAN -> target.merge(Tags.LANG_RU, 1.0, Double::plus)
            com.volna.music.domain.WaveLanguage.FOREIGN -> target.merge(Tags.LANG_FOREIGN, 1.0, Double::plus)
            com.volna.music.domain.WaveLanguage.INSTRUMENTAL -> target.merge(Tags.INSTRUMENTAL, 1.5, Double::plus)
            null -> {}
        }
        val n = cfg.refillMoodPlaylists.coerceAtLeast(1)
        if (target.isNotEmpty()) {
            val scored = cats.map { c ->
                val ct = TagHeuristics.categoryTags(c.title)
                c to target.entries.sumOf { (t, w) -> w * (ct[t] ?: 0f) }
            }.filter { it.second > 0.0 }.sortedByDescending { it.second }.take(n * 2)
            // лучшая по запросу категория берётся всегда (иначе «Грустное» могло не попасть в подкачку), остальные — случайные из ближайших
            if (scored.isEmpty()) return emptyList()
            return listOf(scored.first().first) + scored.drop(1).map { it.first }.shuffled(random).take(n - 1)
        }
        // без настроек: жанры по вкусу (или «чужие» жанры для «Незнакомого»)
        val genres = cats.filter { c -> TagHeuristics.categoryTags(c.title).keys.any { it.startsWith("genre:") } }
        if (genres.isEmpty()) return cats.shuffled(random).take(1)
        val discover = st?.character == WaveCharacter.DISCOVER
        // жанры, от которых пользователь в этой сессии уходит (пропуски): их не подмешиваем в исследование
        val sessionW: (List<String>) -> Double = { gs -> gs.maxOfOrNull { session?.taste?.tagWeight(it) ?: 0.0 } ?: 0.0 }
        fun genresOf(c: StoredMoodCategory) = TagHeuristics.categoryTags(c.title).keys.filter { it.startsWith("genre:") }
        fun affOf(c: StoredMoodCategory) = genresOf(c).maxOfOrNull { profile.tagAffinity(it, 0, now) } ?: 0.0
        val notAwayFrom = genres.filter { sessionW(genresOf(it)) > -cfg.styleExploreMinWeight }
        // после смены вкуса / негативной реакции на стиль — равномерное исследование жанров (старые предпочтения уже не показательны)
        if ((session?.driftBoostLeft ?: 0) > 0 || session?.exploreGenres == true) {
            session?.exploreGenres = false
            // разведка: жанры, которые сейчас слушают меньше всего (без положительного аффинити) и от которых не уходим в этой сессии
            val base = notAwayFrom.ifEmpty { genres }
            val byAff = base.map { c -> c to affOf(c) }
            return byAff.sortedBy { it.second }.take(maxOf(n * 2, base.size / 2)).map { it.first }.shuffled(random).take(maxOf(n + 1, cfg.pivotCategories))
        }
        val withAff = notAwayFrom.ifEmpty { genres }.map { c -> c to affOf(c) }
        val sorted = if (discover) withAff.sortedBy { it.second } else withAff.sortedByDescending { it.second }
        val main = sorted.take(n * 2).map { it.first }.shuffled(random).take(n)
        // одна категория — «исследовательская»: жанр с низким аффинити, от которого мы не уходим (расширяем пул, иначе он замыкается на старом вкусе)
        if (cfg.exploreCategory && !discover && st?.character != WaveCharacter.POPULAR && main.size >= 2) {
            val explore = (notAwayFrom.ifEmpty { genres }).filter { c -> main.none { it.title == c.title } }
                .map { c -> c to affOf(c) }.sortedBy { it.second }.take(maxOf(2, genres.size / 2)).map { it.first }.shuffled(random).firstOrNull()
            if (explore != null) return main.dropLast(1) + explore
        }
        return main
    }

    companion object {
        const val KV_FAVORITES = "favorite_artists"
        const val KV_HISTORY_HEAD = "import_history_head"
        const val KV_TASTE = "session_taste"
        private const val HISTORY_HEAD = 20
        private val EDGE_PREFIXES = listOf("trk:", "like:", "dir:")
    }
}
