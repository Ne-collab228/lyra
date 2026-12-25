package com.volna.music.wave

import com.volna.music.data.likes.LikeStateStore
import com.volna.music.data.likes.LikeStatusResolver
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
import com.volna.music.domain.model.LikeStatus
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh
import kotlin.random.Random

/** Элемент внутренней очереди. [locked] — не перестраивается (форсированные первые треки seed-волны). */
internal data class QItem(val cand: Candidate, val kind: StreamKind?, val level: Int, val score: Double, val locked: Boolean = false)

/**
 * «Моя волна» как радио (docs/how-wave-works.md). Волна собирается из нескольких радио-потоков YouTube Music:
 * радио плейлиста «Мне нравится», радио свежих лайков, радио дослушанных треков, любимых артистов, сами лайки;
 * чарты/новинки/настроения — малая доля и только рядом с контекстом. Коллаборативную работу делает YouTube,
 * движок лишь выбирает поток (обратная связь: дослушал/лайк — больше, ранний пропуск/дизлайк — меньше, без «забывания
 * вкуса») и трек внутри потока (без повторов, разнообразие артистов, вкус сессии).
 *
 * Жёсткий фильтр (дизлайки — локальные и статус YouTube, баны, повторы) применяется и при наполнении очереди,
 * и в момент выдачи плееру ([handOutLocked]), и для буфера/восстановленной очереди плеера ([filterAllowed]).
 *
 * Pull-модель: плеер держит ≤2 трека и вызывает [next]. Расчёты — вне главного потока ([compute]),
 * сеть — параллельно, с таймаутами; старт ждёт только первый ответивший поток.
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
    /** Статусы оценок YouTube/приложения (videoId → статус): дизлайк здесь — трек в волну не попадает. */
    private val likeStatuses: StateFlow<Map<String, LikeStatus>> = MutableStateFlow(emptyMap()),
    private val diag: WaveDiagnostics = WaveDiagnostics(),
    /** Узнать статус оценки трека у YouTube заранее (до того, как он заиграет). */
    private val likeProbe: (String) -> Unit = {},
    /** Где считать (в приложении — Dispatchers.Default, чтобы не грузить главный поток; в тестах — текущий). */
    private val compute: CoroutineContext = EmptyCoroutineContext,
    /** Смена сети применяется, только если держится столько мс: кратковременный обрыв не сбрасывает очередь и потоки. */
    private val netDebounceMs: Long = NET_DEBOUNCE_MS,
) : WaveEngine {

    @Inject constructor(
        music: MusicRepository, downloads: DownloadRepository, network: NetworkMonitor, bus: PlaybackEventBus,
        store: WaveStore, cfg: WaveConfig, @AppScope scope: CoroutineScope,
        likes: LikeStateStore, likeResolver: LikeStatusResolver, diag: WaveDiagnostics,
    ) : this(
        music, downloads, network, bus, store, cfg, scope, { System.currentTimeMillis() }, Random.Default,
        likes.statuses, diag, { id -> likeResolver.ensure(id) }, Dispatchers.Default,
    )

    private val rc = cfg.radio
    private val _state = MutableStateFlow(WaveState())
    override val state: StateFlow<WaveState> = _state.asStateFlow()

    private val lock = Mutex()
    private val ready = CompletableDeferred<Unit>()
    private val writer = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    internal val profile = WaveProfile(cfg)
    private val langIndex = ArtistLangIndex()
    private val artistTags = ArtistTagIndex(cfg.artistTagFactor)
    private val tagger = Tagger(cfg, langIndex, clock)
    private val provider = CandidateProvider(music, cfg, tagger, clock, random)
    private val mixer = RadioMixer(rc, random)

    private val metaCache = object : LinkedHashMap<String, TrackMeta>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackMeta>?) = size > 6000
    }
    /** Радио-потоки текущей сессии (ключ → поток). */
    private val streams = LinkedHashMap<String, RadioStream>()
    /** Кэш списков радио из Room (ключ потока → videoId по порядку), свежее [RadioConfig.cacheFreshHours]. */
    private var cachedLists: Map<String, List<String>> = emptyMap()
    /** «Мой ли это стиль»: согласие радио лайков и дослушанного (в т.ч. прошлых дней из базы). */
    private val style = StyleIndex(rc)
    /** Лайки аккаунта в порядке YouTube (свежие первыми); хранится в KV, обновляется импортом и потоком «мои лайки». */
    private var likedOrder: List<String> = emptyList()
    /** Сколько выборов потребовали ослабления мягких правил (уровни 0..2) — диагностика. */
    internal val levelCounts = IntArray(RadioMixer.MAX_LEVEL + 1)
    private var session: WaveSession? = null
    private val queue = ArrayList<QItem>()
    private val playedTracks = ArrayDeque<Track>()
    private var favoriteArtists: List<ArtistSummary> = emptyList()
    private var offline = false
    private var moodCats: List<StoredMoodCategory> = emptyList()
    /** Дизлайки, увиденные в [likeStatuses] в этом процессе (снятие такого дизлайка снимает и бан). */
    private val seenDisliked = HashSet<String>()
    /** Треки, чей статус уже запрашивали заранее ([likeProbe]). */
    private val probed = HashSet<String>()
    /** Источники потоков, ответившие ошибкой «нужен вход» — больше не дёргаем до следующего импорта. */
    private val loginRequired = HashSet<StreamKind>()
    /** Счётчик подкачек: (версия данных, запросов в полёте) — старт и next ждут его изменения. */
    private val fetchState = MutableStateFlow(0 to 0)
    private var refillCount = 0
    private var libraryFetchedAt = Long.MIN_VALUE / 2

    /** Маркеры синхронизации с аккаунтом (см. [importFromAccount]). */
    private var lastImportAt = Long.MIN_VALUE / 2
    private var lastFullLikesSync = Long.MIN_VALUE / 2
    /** Растёт при [resetProfile]: результат импорта, начатого в прошлой эпохе, отбрасывается. */
    private var profileEpoch = 0
    /** Когда пользователь последний раз менял оценку трека в приложении (по часам движка). */
    private val localLikeAt = HashMap<String, Long>()
    private var historyHead: List<String> = emptyList()
    private var lastHistoryImportAt = 0L

    // ───── доступ для тестов ─────
    internal val sessionForTest: WaveSession? get() = session
    internal fun sequenceForTest(): List<SeqItem> = session?.sequence.orEmpty()
    internal fun queueForTest(): List<Candidate> = queue.map { it.cand }
    internal fun streamsForTest(): List<RadioStream> = streams.values.toList()

    init {
        scope.launch { for (op in writer) guarded("запись в хранилище") { op() } }
        scope.launch { loadPersisted() }
        // одно «плохое» событие не должно убивать подписку волны и обучение
        scope.launch { bus.events.collect { ev -> ready.await(); guarded("событие ${ev::class.simpleName}") { lock.withLock { onEvent(ev) } } } }
        scope.launch { likeStatuses.collect { map -> ready.await(); guarded("статусы оценок") { lock.withLock { onLikeStatuses(map) } } } }
        scope.launch {
            var first = true
            network.isOnline.collectLatest { online ->
                ready.await()
                if (first) { first = false; return@collectLatest }
                // дребезг сети (онлайн→офлайн→онлайн за пару секунд) не должен пересобирать волну: ждём устойчивого состояния
                delay(netDebounceMs)
                withContext(NonCancellable) { guarded("смена сети") { onNetworkChange(online) } }
            }
        }
    }

    // ═════════════════════════ публичный API ═════════════════════════

    override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> {
        ready.await()
        return withContext(compute) { startImpl(seed, settings) }
    }

    private suspend fun startImpl(seed: WaveSeed, settings: WaveSettings): List<Track> {
        val s = lock.withLock {
            val now = clock()
            val ns = WaveSession(UUID.randomUUID().toString(), seed, settings, now)
            session = ns
            queue.clear(); playedTracks.clear(); streams.clear()
            offline = !network.isOnline.value
            _state.value = WaveState(active = true, seed = seed, settings = settings, offline = offline, loading = true)
            ns
        }
        if (offline) {
            lock.withLock { if (session === s) { loadOfflineStreamLocked(); fillQueueLocked() } }
        } else {
            // seed-волна: радио «от» — до выдачи первых треков (первый трек — сам seed и ближайшие)
            var seedResult: Pair<String, List<Candidate>>? = null
            if (seed !is WaveSeed.MyWave) {
                val t0 = clock()
                seedResult = try {
                    withTimeout(rc.fetchTimeoutMs) { provider.forSeed(seed, (seed as? WaveSeed.ByTrack)?.let { metaCache[it.track.videoId] }) }
                } catch (e: CancellationException) { if (e is TimeoutCancellationException) null else throw e } catch (e: Exception) {
                    diag.recordError(clock(), "волна от: ${e.message ?: e::class.simpleName}"); null
                }
                if (seedResult != null) diag.recordRefill(clock(), listOf(WaveSourceStat("от: ${seedTitle(seed)}", StreamKind.SEED.name, seedResult.second.size, ms = clock() - t0, atMs = clock())), 0, 0)
            }
            lock.withLock {
                if (session !== s) return emptyList()
                applySeedLocked(s, seed, seedResult)
                planStreamsLocked(s, initial = true)
                fillQueueLocked()
            }
            awaitStartData(s)
        }
        var out = lock.withLock {
            if (session !== s) return emptyList()
            if (queue.size < cfg.startReturnCount) fillQueueLocked(RadioMixer.MAX_LEVEL)
            handOutLocked(cfg.startReturnCount)
        }
        if (out.isEmpty() && !offline) {
            // ничего не пришло за время ожидания старта: ждём все запросы (до таймаута) и пробуем ещё раз
            awaitFetches(rc.fetchTimeoutMs) { lock.withLock { availableLocked() > 0 } }
            out = lock.withLock { if (session !== s) return emptyList(); fillQueueLocked(RadioMixer.MAX_LEVEL); handOutLocked(cfg.startReturnCount) }
        }
        lock.withLock {
            _state.value = _state.value.copy(
                loading = false,
                error = if (out.isEmpty()) (if (offline) "Нет скачанных треков для волны без сети" else "Не удалось получить треки для волны") else null,
            )
            persistSessionLocked()
            maintainLocked()
        }
        return out
    }

    /** Старт: если ни один радио-поток ещё не дал треков — ждём первый ответ (до [RadioConfig.startWaitMs]). */
    private suspend fun awaitStartData(s: WaveSession) {
        val haveRadio = lock.withLock { radioReadyLocked() }
        if (haveRadio) return
        awaitFetches(rc.startWaitMs) { lock.withLock { session !== s || radioReadyLocked() } }
    }

    /** Ждёт, пока [done] не станет true или все запросы не завершатся (не дольше [timeoutMs]). */
    private suspend fun awaitFetches(timeoutMs: Long, done: suspend () -> Boolean) {
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                if (done()) return@withTimeoutOrNull
                val v = fetchState.value
                if (v.second == 0) return@withTimeoutOrNull
                fetchState.first { it.first != v.first || it.second == 0 }
            }
        }
    }

    private fun radioReadyLocked(): Boolean = streams.values.any {
        it.kind != StreamKind.LIBRARY && it.kind != StreamKind.CONTEXT && !it.muted && it.items.isNotEmpty()
    } || streams.values.none { it.fetching }

    override suspend fun next(count: Int): List<Track> {
        ready.await()
        return withContext(compute) { nextImpl(count.coerceAtLeast(1)) }
    }

    private suspend fun nextImpl(n: Int): List<Track> {
        val s0 = lock.withLock {
            val s = session ?: return emptyList()
            if (queue.size < n) fillQueueLocked()
            if (queue.size < n && !offline) maintainLocked(force = true)
            s
        }
        // продолжений радио одновременно ограниченное число: когда идущие закончились, а треков всё ещё мало, запускаем следующие
        var rounds = 0
        while (rounds++ < rc.maxContinuations && lock.withLock { queue.size < n && !offline }) {
            if (rounds > 1) lock.withLock { if (session === s0) maintainLocked(force = true) }
            _state.value = _state.value.copy(loading = true)
            awaitFetches(rc.fetchTimeoutMs) { lock.withLock { session !== s0 || run { fillQueueLocked(); queue.size >= n } } }
        }
        val out = lock.withLock {
            if (session !== s0) return emptyList()
            if (queue.size < n) fillQueueLocked(RadioMixer.MAX_LEVEL)
            val res = handOutLocked(n)
            if (queue.size < 4) fillQueueLocked()
            _state.value = _state.value.copy(loading = false, error = if (res.isEmpty()) _state.value.error ?: "Закончились подходящие треки" else null)
            maintainLocked()
            res
        }
        return out
    }

    override suspend fun shake() {
        ready.await()
        withContext(compute) {
            lock.withLock {
                val s = session ?: return@withLock
                // «Встряхнуть»: обнуляем обратную связь потоков (кроме дизлайкнутых направлений), открываем другие лайки, немного разведки
                s.resetDirection()
                for (st in streams.values) { st.good = 0.0; if (!st.muted) st.bad = 0.0; st.boostLeft = 0 }
                s.exploreLeft = rc.exploreTracks
                openLikedStreamsLocked(s, 2, fresh = false)
                queue.removeAll { !it.locked }
                fillQueueLocked()
                maintainLocked(force = true)
            }
        }
    }

    override suspend fun updateSettings(settings: WaveSettings) {
        ready.await()
        withContext(compute) {
            val needWait = lock.withLock {
                val s = session
                if (s == null) { _state.value = _state.value.copy(settings = settings); return@withLock false }
                s.settings = settings
                s.skipped.clear(); s.skipExclude.clear(); s.skipStreak = 0; s.personalOutcomes.clear()
                // настроения/занятие/язык — новые категории «Настроений»
                streams.remove(StreamKind.CONTEXT.key("mood"))
                if (!offline) planStreamsLocked(s, initial = false)
                queue.clear()
                fillQueueLocked()
                _state.value = _state.value.copy(settings = settings)
                queue.isEmpty() && !offline
            }
            if (needWait) awaitFetches(rc.fetchTimeoutMs) { lock.withLock { fillQueueLocked(); queue.isNotEmpty() } }
            lock.withLock { if (queue.isEmpty()) fillQueueLocked(RadioMixer.MAX_LEVEL); maintainLocked() }
        }
    }

    override fun stop() {
        val cur = _state.value
        _state.value = cur.copy(active = false, upcoming = emptyList(), loading = false)
        scope.launch {
            ready.await()
            guarded("остановка") {
                lock.withLock {
                    persistSessionLocked()
                    session = null
                    queue.clear()
                }
            }
        }
    }

    override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {
        ready.await()
        withContext(compute) {
            lock.withLock {
                val now = clock()
                for (a in artists) profile.applyArtistWeight(a.id, a.name, cfg.coldStartArtistBoost, now)
                favoriteArtists = artists
                val raw = artists.joinToString("\u0002") { it.id + "\u0001" + it.name }
                writer.trySend { store.setKv(KV_FAVORITES, raw) }
                flushProfileLocked()
                val s = session
                if (s != null && !offline) { planStreamsLocked(s, initial = false); queue.removeAll { !it.locked }; fillQueueLocked() }
            }
        }
    }

    override suspend fun filterAllowed(tracks: List<Track>): List<Track> {
        ready.await()
        return withContext(compute) {
            lock.withLock {
                val now = clock()
                // статус берём и у переданного трека (в кэше метаданных мог остаться старый объект без дизлайка)
                tracks.filter { t -> !isDisliked(t) && finalOk(metaFor(t), session, now) }
            }
        }
    }

    /**
     * Синхронизация с аккаунтом YouTube Music; вызывается часто (при каждом открытии приложения), поэтому:
     * - идемпотентна: лайк — состояние (лайкнут/нет), а не повторяемое событие; снятый в YouTube лайк снимается и в профиле
     *   (только для лайков, которые мы видели в списке YouTube, и только по полному списку);
     * - инкрементальна: история начисляется только для записей выше «головы» прошлого импорта и не дублирует
     *   прослушивания, уже учтённые в приложении; лайки — первая страница, дальше только если она целиком новая
     *   или пора полной сверки (раз в [WaveConfig.importFullSyncMinutes]);
     * - дешёвая и не трогает текущую очередь волны (новые лайки только обновляют порядок лайков и поток «мои лайки»).
     */
    override suspend fun onAccountChanged() {
        ready.await()
        lock.withLock {
            loginRequired.clear()
            lastImportAt = Long.MIN_VALUE / 2
            lastFullLikesSync = Long.MIN_VALUE / 2
            libraryFetchedAt = Long.MIN_VALUE / 2
            // пустые потоки лайков и библиотеки остались от неудачных запросов: откроются заново
            streams.values.removeAll { (it.kind == StreamKind.LIKED_MIX || it.kind == StreamKind.LIBRARY) && it.items.isEmpty() }
        }
    }

    override suspend fun importFromAccount() {
        ready.await()
        val startedAt = clock()
        val prevImportAt: Long
        val epoch: Int
        val (fullDue, known) = lock.withLock {
            if (startedAt - lastImportAt < cfg.importMinIntervalMs) return
            prevImportAt = lastImportAt
            epoch = profileEpoch
            lastImportAt = startedAt
            (startedAt - lastFullLikesSync >= cfg.importFullSyncMinutes * 60_000L) to profile.likedTrackIds().toHashSet()
        }
        var firstError: Throwable? = null
        fun fail(e: Exception) { if (firstError == null || firstError is NotLoggedInException) firstError = e }
        val liked = ArrayList<Track>()
        var complete = false
        var likesLoaded = false
        var likesClean = true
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

        if (!likesLoaded && !historyLoaded && !(fullDue && libLoaded)) {
            lock.withLock { if (lastImportAt == startedAt && epoch == profileEpoch) lastImportAt = prevImportAt }
            if (firstError is NotLoggedInException) return
            throw firstError ?: java.io.IOException("импорт из аккаунта не удался")
        }

        lock.withLock {
            if (epoch != profileEpoch) return
            val now = clock()
            if (likesLoaded) loginRequired.remove(StreamKind.LIKED_MIX).also { loginRequired.remove(StreamKind.LIBRARY) }
            val newCands = ArrayList<Candidate>()
            liked.take(cfg.importLikedLimit).forEachIndexed { i, t ->
                val m = metaFor(t)
                if ((localLikeAt[m.videoId] ?: Long.MIN_VALUE) >= startedAt) return@forEachIndexed
                if (profile.isLiked(m.videoId)) {
                    if (profile.trackState(m.videoId)?.imported != true) profile.updateTrack(m.videoId, m.normKey) { it.copy(imported = true) }
                    return@forEachIndexed
                }
                val at = now - cfg.importLikeAgeDays * DAY_MS - i * 60_000L
                profile.applyWeight(m.artistKey, m.videoId, m.tags, cfg.wLike, at, 0)
                profile.registerEvent(0, at)
                profile.updateTrack(m.videoId, m.normKey) { it.copy(liked = true, imported = true) }
                profile.updateArtist(m.artistKey, m.artistName) { it.copy(likedTracks = it.likedTracks + 1) }
                newCands += Candidate(m, CandSource.LIB, StreamKind.LIBRARY.key(), now, 0.5f)
            }
            if (liked.isNotEmpty()) {
                val ids = liked.map { it.videoId }
                setLikedOrderLocked(if (complete) ids + likedOrder.filter { it !in ids.toHashSet() && profile.isLiked(it) } else ids + likedOrder)
                writer.trySend { store.saveMetas(liked.take(LIKED_ORDER_MAX).map { metaFor(it) }) }
            }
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
                    streams[StreamKind.LIBRARY.key()]?.remove { it.videoId == id }
                }
                if (gone.isNotEmpty()) setLikedOrderLocked(likedOrder.filter { it !in gone.toHashSet() })
            }
            if (likesLoaded && likesClean && libLoaded && (complete || liked.size >= cfg.importLikedLimit || fullDue)) lastFullLikesSync = now
            val fresh = newHistoryEntries(history)
            fresh.forEachIndexed { i, t ->
                val m = metaFor(t)
                val st = profile.trackState(m.videoId)
                if (historyHead.isEmpty() && st?.imported == true) return@forEachIndexed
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
            streams[StreamKind.LIBRARY.key()]?.addAll(newCands)
            flushProfileLocked()
            // очередь волны не трогаем: изменения учтутся при ближайшей перестройке хвоста
        }
    }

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
            // дизлайки — явное слово пользователя, а не статистика: переживают сброс
            val bans = profile.trackBans()
            profile.reset()
            profile.restoreBans(bans)
            favoriteArtists = emptyList()
            session?.resetDirection()
            session?.sequence?.clear()
            playedTracks.clear()
            for (st in streams.values) { st.good = 0.0; st.bad = 0.0; st.muted = st.mutedByDislike }
            lastImportAt = Long.MIN_VALUE / 2; lastFullLikesSync = Long.MIN_VALUE / 2; historyHead = emptyList(); lastHistoryImportAt = 0L
            val delta = profile.drainDirty()
            writer.trySend { store.clearProfile(); store.saveProfileDelta(delta); store.setKv(KV_FAVORITES, null); store.setKv(KV_HISTORY_HEAD, null) }
            if (session != null) { queue.clear(); fillQueueLocked() } else publishLocked()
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
            likedOrder = store.getKv(KV_LIKED_ORDER)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
            moodCats = store.loadMoodCategories()
            cachedLists = store.loadRadioEdges(now - rc.cacheFreshHours * HOUR_MS).filterKeys { StreamKind.ofKey(it) != null }
            // радио прошлых дней для старта уже старые, но как свидетельства о стиле годятся
            // радио для индекса стиля: от старых к новым, первые треки каждого; не помещающиеся — вытесняются самые старые
            // (радио лайков при этом остаются: StyleIndex.evictionVictim), поэтому лишнее не читаем вовсе
            val known = ArrayList(store.loadRadioLists(now - cfg.radioGraphTtlDays * DAY_MS, rc.styleLoadRanks).filter { StreamKind.ofKey(it.first) != null })
            while (known.size > rc.styleMaxLists) known.removeAt(known.indexOfFirst { StreamKind.ofKey(it.first) == StreamKind.RECENT }.takeIf { it >= 0 } ?: 0)
            val cands = store.loadCandidates(now - cfg.candidateTtlDays * DAY_MS)
            val likedMetas = store.loadMetas(likedOrder.take(LIKED_ORDER_MAX).filter { id -> cands.none { it.videoId == id } })
            // метаданные треков радио старше срока кандидатов хранятся в базе (пока живёт само радио): читаем их отдельно, в кэш не кладём
            val have = HashSet<String>().also { h -> cands.mapTo(h) { it.videoId }; h += likedMetas.keys }
            val old = store.loadMetas(known.flatMap { (k, ids) -> ids + k.substringAfter(':', "") }.filter { it.isNotEmpty() && it !in have })
            lock.withLock {
                for (c in cands) { langIndex.observe(c.meta); metaCache[c.videoId] = c.meta }
                for ((id, m) in likedMetas) metaCache[id] = m
                fun metaOf(id: String) = metaCache[id] ?: old[id]
                for ((key, ids) in known) if (!profile.isTrackBanned(key.substringAfter(':', ""), "", now)) style.put(key, metaOf(key.substringAfter(':', "")), ids.mapNotNull(::metaOf))
            }
            writer.trySend { store.pruneEvents(now - cfg.eventRetentionDays * DAY_MS); store.pruneCandidates(now - cfg.candidateTtlDays * DAY_MS); store.pruneRadioEdges(now - cfg.radioGraphTtlDays * DAY_MS) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
        } finally { ready.complete(Unit) }
    }

    // ═════════════════════════ события ═════════════════════════

    /** Обработка события воспроизведения (вызывается подпиской на шину; открыт для тестов). */
    internal suspend fun handleEvent(e: PlaybackEvent) { ready.await(); lock.withLock { onEvent(e) } }

    /** Применить снимок статусов оценок (для тестов — как подписка на [likeStatuses]). */
    internal suspend fun handleLikeStatuses(map: Map<String, LikeStatus>) { ready.await(); lock.withLock { onLikeStatuses(map) } }

    private fun metaFor(t: Track): TrackMeta = metaCache[t.videoId] ?: tagger.meta(t).also { metaCache[t.videoId] = it }

    private fun streamOf(key: String?): RadioStream? = key?.let { streams[it] }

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
        val st = streamOf(item?.seedKey)
        if (e is PlaybackEvent.Liked || e is PlaybackEvent.Unliked || e is PlaybackEvent.Disliked) localLikeAt[vid] = now

        fun feedback(w: Double, tagFactor: Double = 1.0, includeArtist: Boolean = true) {
            profile.applyWeight(meta.artistKey, vid, meta.tags, w, now, bucket, tagFactor, includeArtist)
            profile.registerEvent(bucket, now)
        }

        when (e) {
            is PlaybackEvent.Started -> {
                profile.markPlayed(meta, now)
                if (ws != null) diag.recordOutcome(vid, WaveServedOutcome.PLAYING)
                if (ws != null) {
                    playedTracks.addLast(e.track)
                    while (playedTracks.size > cfg.playedHistoryLimit) playedTracks.removeFirst()
                    publishLocked()
                }
            }
            is PlaybackEvent.Completed -> {
                val sig = Signals.complete(cfg, e.playedMs, e.track.durationMs ?: 0L)
                feedback(sig.weight)
                profile.updateTrack(vid, meta.normKey) { it.copy(completions = it.completions + 1) }
                record("COMPLETE", e, e.playedMs, e.track.durationMs ?: 0, ws, bucket, now)
                if (ws != null) {
                    ws.skipStreak = 0
                    ws.addEvidence(vid, meta.artistKey, sig.weight, cfg.sessionEvidenceLambda)
                    val hit = sig.weight > 0
                    if (item != null && item.outcome == Outcome.PENDING) {
                        item.outcome = if (hit) Outcome.COMPLETED else Outcome.SKIPPED
                        if (hit) st?.noteGood(rc.goodComplete, rc)
                        notePersonalOutcomeLocked(ws, st, hit)
                    }
                    diag.recordOutcome(vid, if (hit) WaveServedOutcome.COMPLETED else WaveServedOutcome.SKIPPED)
                    // дослушал → радио этого трека становится потоком волны (чужое, доигравшее фоном, направления не задаёт)
                    if (sig.weight >= cfg.wComplete * 0.9 && worthRadioLocked(ws, item, meta)) {
                        val fresh = streams[StreamKind.RECENT.key(vid)] == null && streams[StreamKind.LIKED.key(vid)] == null
                        val rs = openTrackStreamLocked(ws, vid, StreamKind.RECENT)
                        if (fresh && ws.exploreLeft > 0) rs?.let { it.importance = rc.exploreBornImportance; it.trusted = true }
                    }
                    rebuildTailLocked()
                }
            }
            is PlaybackEvent.Skipped -> {
                val known = profile.isLiked(vid) || profile.trackPlays(vid) >= cfg.knownPlaysThreshold
                val streak = (ws?.skipStreak ?: 0) + 1
                val dur = if (e.durationMs > 0) e.durationMs else (e.track.durationMs ?: 0L)
                val cold = profile.totalEvents < cfg.coldStartEvents
                val sig = Signals.skip(cfg, e.positionMs, dur, known, streak, character, cold, isWave)
                // пропуск остаётся пропуском в журнале, даже если по доле (50–85 %) он не наказывается в профиле
                if (ws != null) diag.recordOutcome(vid, WaveServedOutcome.SKIPPED)
                profile.updateTrack(vid, meta.normKey) { it.copy(skips = it.skips + 1) }
                if (sig.accidental) {
                    item?.outcome = Outcome.SKIPPED
                } else {
                    feedback(sig.weight)
                    record("SKIP", e, e.positionMs, dur, ws, bucket, now)
                    if (ws != null) {
                        ws.addEvidence(vid, meta.artistKey, sig.weight, cfg.sessionEvidenceLambda)
                        if (sig.weight < 0) {
                            ws.skipStreak = streak
                            val early = e.positionMs < cfg.earlySkipMs || Signals.fraction(e.positionMs, dur) < cfg.fSkip
                            if (item != null && item.outcome == Outcome.PENDING) {
                                item.outcome = Outcome.SKIPPED
                                // пропуск = «не туда»: минус потоку, из которого пришёл трек; вкус и профиль не «забываются»
                                st?.noteBad((if (early) rc.badEarlySkip else rc.badSkip) * (if (known) rc.badKnownSkipFactor else 1.0), rc)
                                notePersonalOutcomeLocked(ws, st, false)
                            }
                            if (early) {
                                val n = (ws.artistEarlySkips[meta.artistKey] ?: 0) + 1
                                ws.artistEarlySkips[meta.artistKey] = n
                                if (n >= rc.artistSkipBlockAfter) ws.blockedArtists[meta.artistKey] = rc.artistSkipBlockTracks
                            }
                            // пропущен сид потока «дослушанного» (передумал) — поток больше не нужен
                            streams[StreamKind.RECENT.key(vid)]?.let { it.noteBad(rc.badEarlySkip, rc) }
                        } else {
                            ws.skipStreak = 0
                            if (item != null && item.outcome == Outcome.PENDING) { item.outcome = Outcome.COMPLETED; st?.noteGood(rc.goodComplete * 0.5, rc) }
                        }
                        rebuildTailLocked()
                    }
                }
            }
            is PlaybackEvent.Liked -> {
                val first = !profile.isLiked(vid)
                val w = Signals.like(cfg, character)
                feedback(w)
                // явный лайк отменяет давний дизлайк
                if (profile.isTrackBanned(vid, meta.normKey, now)) profile.unbanTrack(vid, meta.normKey)
                profile.updateTrack(vid, meta.normKey) { it.copy(liked = true) }
                if (first) profile.updateArtist(meta.artistKey, meta.artistName) { it.copy(likedTracks = it.likedTracks + 1) }
                record("LIKE", e, 0, 0, ws, bucket, now)
                diag.recordOutcome(vid, WaveServedOutcome.LIKED)
                setLikedOrderLocked(listOf(vid) + likedOrder)
                if (ws != null) {
                    ws.skipStreak = 0
                    ws.addEvidence(vid, meta.artistKey, w, cfg.sessionEvidenceLambda)
                    st?.noteGood(rc.goodLike, rc)
                    if (item != null && item.outcome == Outcome.PENDING) item.outcome = Outcome.COMPLETED
                    // лайк → радио этого трека получает больше веса и пару ближайших выборов
                    val ls = openTrackStreamLocked(ws, vid, StreamKind.LIKED)
                    ls?.let { it.importance = max(it.importance, 1.5); it.boostLeft = rc.likeBoostPicks; it.trusted = true; it.muted = false; it.mutedByDislike = false }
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
                setLikedOrderLocked(likedOrder.filter { it != vid })
                streams[StreamKind.LIBRARY.key()]?.remove { it.videoId == vid }
                streams[StreamKind.LIKED.key(vid)]?.let { it.importance = 1.0; it.boostLeft = 0 }
            }
            is PlaybackEvent.Disliked -> {
                // трек: перманентный бан; артисту — сильный штраф (H = 365 дн), после двух дизлайков — бан артиста.
                // Это «не то направление», а не «вкус сменился»: никаких забываний профиля и смены курса волны.
                profile.banTrack(vid, meta.normKey, now)
                feedback(cfg.wDislike, tagFactor = cfg.dislikeTagFactor, includeArtist = false)
                profile.applyStrongArtistPenalty(meta.artistKey, cfg.dislikeArtistRaw, now, bucket)
                var cnt = 0
                profile.updateArtist(meta.artistKey, meta.artistName) { cnt = it.dislikeCount + 1; it.copy(dislikeCount = cnt) }
                if (cnt >= cfg.artistBanAfterDislikes) profile.banArtist(meta.artistKey, meta.artistName, now)
                if (profile.isLiked(vid)) profile.updateTrack(vid, meta.normKey) { it.copy(liked = false) }
                record("DISLIKE", e, 0, 0, s, bucket, now)
                diag.recordOutcome(vid, WaveServedOutcome.DISLIKED)
                setLikedOrderLocked(likedOrder.filter { it != vid })
                onDislikeLocked(s, vid, meta, item)
            }
            is PlaybackEvent.AddedToPlaylist -> {
                feedback(cfg.wAddToPlaylist)
                record("ADD_PL", e, 0, 0, ws, bucket, now)
                st?.noteGood(rc.goodComplete, rc)
            }
        }
        flushProfileLocked()
    }

    /** Дизлайк (событие или статус YouTube): убрать трек, его направление и артиста из этой сессии. */
    private fun onDislikeLocked(s: WaveSession?, vid: String, meta: TrackMeta?, item: SeqItem?) {
        // потоки, выросшие из этого трека, — заглушить (это направление пользователю не нужно)
        for (k in StreamKind.entries) streams[k.key(vid)]?.let { it.muted = true; it.mutedByDislike = true }
        style.forget(vid)
        for (st in streams.values) st.remove { it.videoId == vid }
        if (meta != null) {
            streams[StreamKind.ARTIST.key(meta.artistKey)]?.let { it.muted = true; it.mutedByDislike = true }
            streamOf(item?.seedKey)?.let { if (item?.outcome == Outcome.PENDING) it.noteBad(rc.badDislike, rc) }
            if (s != null) s.blockedArtists[meta.artistKey] = cfg.dislikedArtistSessionBlock
        }
        item?.let { if (it.outcome == Outcome.PENDING) it.outcome = Outcome.SKIPPED }
        if (s != null) {
            queue.removeAll { it.cand.videoId == vid || (meta != null && (it.cand.meta.artistKey == meta.artistKey || it.cand.meta.normKey == meta.normKey)) }
            rebuildTailLocked()
        }
    }

    /** Статусы оценок: новый «дизлайк» (поставлен здесь или пришёл из YouTube) — бан; снятый дизлайк — снять бан. */
    private fun onLikeStatuses(map: Map<String, LikeStatus>) {
        val now = clock()
        var changed = false
        for ((id, st) in map) {
            if (st == LikeStatus.DISLIKE) {
                if (!seenDisliked.add(id)) continue
                val m = metaCache[id]
                if (m != null) {
                    if (profile.isTrackBanned(id, m.normKey, now)) continue
                    profile.banTrack(id, m.normKey, now)
                } else profile.banVideo(id)
                onDislikeLocked(session, id, m, null)
                changed = true
            } else if (id in seenDisliked) {
                // пользователь снял дизлайк (или сервер его не принял): трек снова допустим
                seenDisliked.remove(id)
                val m = metaCache[id]
                profile.unbanTrack(id, m?.normKey ?: "")
                changed = true
            }
        }
        if (changed) flushProfileLocked()
    }

    /** Исход трека личного потока → признак «профиль не работает» (провалы чартов сюда не входят). */
    private fun notePersonalOutcomeLocked(s: WaveSession, st: RadioStream?, hit: Boolean) {
        if (st == null || !st.kind.personal || st.kind == StreamKind.OFFLINE) return
        s.personalOutcomes.addLast(hit)
        while (s.personalOutcomes.size > rc.failWindow) s.personalOutcomes.removeFirst()
        if (s.exploreLeft == 0 && s.personalOutcomes.size >= rc.failMinOutcomes && s.personalOutcomes.count { it } <= rc.failMaxHits) {
            s.exploreLeft = rc.exploreTracks
            s.exploreCount++
            s.exploreGenres = true
            s.personalOutcomes.clear()
            if (!offline) {
                // разведка: чарты/«Главная»/настроения других жанров получают новый шанс
                streams.remove(StreamKind.CONTEXT.key("mood"))
                for (st in streams.values) if (st.kind == StreamKind.CONTEXT) { st.muted = false; st.good = 0.0; st.bad = 0.0 }
                    else if (st.kind.personal && st.bad > st.good) st.importance *= rc.exploreFailingImportance
                for (k in listOf("mood", "chart", "home")) ensureStreamLocked(s, StreamKind.CONTEXT, k)
            }
        }
    }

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

    private fun setLikedOrderLocked(list: List<String>) {
        val l = list.distinct().take(LIKED_ORDER_MAX)
        if (l == likedOrder) return
        likedOrder = l
        val raw = l.joinToString(",")
        writer.trySend { store.setKv(KV_LIKED_ORDER, raw) }
    }

    // ═════════════════════════ стиль ═════════════════════════

    /**
     * По чему судим о вкусе: лайки (в порядке свежести); мало лайков — ещё и многократно дослушанное.
     */
    private fun styleSnapshotLocked(): StyleIndex.Snapshot {
        val out = LinkedHashMap<String, Set<String>>()
        for (id in likedOrder.ifEmpty { profile.likedTrackIds() }) { if (out.size >= STYLE_LIKES) break; metaCache[id]?.let { out[id] = artistKeysOf(it) } }
        if (out.size < STYLE_FEW_LIKES) for (id in profile.frequentlyCompleted(2)) { if (out.size >= STYLE_LIKES) break; metaCache[id]?.let { out[id] = artistKeysOf(it) } }
        return style.snapshot(out)
    }

    /**
     * Стоит ли радио дослушанного трека делать потоком. В «Моей волне» — если трек лайкнут/знаком или был взят как трек в стиле;
     * чужой трек мог просто доиграть фоном, и его радио тянуло бы волну в сторону. В волне «от» и в разведке — всегда.
     */
    private fun worthRadioLocked(s: WaveSession, item: SeqItem?, m: TrackMeta): Boolean {
        if (s.seed !is WaveSeed.MyWave || s.exploreLeft > 0 || s.settings.character == WaveCharacter.POPULAR) return true
        val snap = styleSnapshotLocked()
        return !snap.informative || isLikedTrack(m) || MixRules(s, clock(), snap).styleOk(m, item?.seedKey, 1)
    }

    // ═════════════════════════ жёсткий фильтр ═════════════════════════

    /** Дизлайк: локальный статус оценки, иначе статус YouTube из ответа (поле трека). */
    private fun isDisliked(t: Track): Boolean {
        val st = likeStatuses.value[t.videoId]
        return st == LikeStatus.DISLIKE || (st == null && t.likeStatus == LikeStatus.DISLIKE)
    }

    private fun isLikedTrack(m: TrackMeta): Boolean {
        if (profile.isLiked(m.videoId)) return true
        val st = likeStatuses.value[m.videoId]
        return st == LikeStatus.LIKE || (st == null && m.track.likeStatus == LikeStatus.LIKE)
    }

    /** Последний рубеж: трек не забанен, не дизлайкнут (здесь или в YouTube), артист не забанен и не скрыт в сессии. */
    private fun finalOk(m: TrackMeta, s: WaveSession?, now: Long): Boolean {
        if (profile.isTrackBanned(m.videoId, m.normKey, now)) return false
        if (isDisliked(m.track)) return false
        if (profile.isArtistBanned(m.artistKey, now)) return false
        if (s != null && s.blockedArtists.containsKey(m.artistKey)) return false
        return true
    }

    // ═════════════════════════ очередь ═════════════════════════

    private fun sourceOf(kind: StreamKind?, c: Candidate): CandSource = when (kind) {
        StreamKind.LIBRARY, StreamKind.OFFLINE -> CandSource.LIB
        StreamKind.LIKED, StreamKind.LIKED_MIX, StreamKind.RECENT -> CandSource.R_TRK
        StreamKind.ARTIST -> CandSource.R_ART
        StreamKind.SEED -> CandSource.SEED
        StreamKind.CONTEXT -> c.source
        null -> c.source
    }

    private fun isNewTrack(m: TrackMeta): Boolean =
        profile.trackPlays(m.videoId) == 0 && !isLikedTrack(m) && profile.artistPlays(m.artistKey) <= 1 && !profile.artistLiked(m.artistKey)

    private fun clsOf(kind: StreamKind?, m: TrackMeta): SlotClass = when {
        isLikedTrack(m) || kind == StreamKind.LIBRARY -> SlotClass.FAMILIAR
        kind == StreamKind.CONTEXT -> SlotClass.CHART
        isNewTrack(m) -> SlotClass.NOVEL
        else -> SlotClass.ADJACENT
    }

    private fun seqItemOf(q: QItem) = SeqItem(q.cand.meta, clsOf(q.kind, q.cand.meta), isNewTrack(q.cand.meta), q.cand.seedKey, sourceOf(q.kind, q.cand), level = q.level)

    /** Достроить очередь до [WaveConfig.queueSize]; [maxLevel] — до какого уровня можно ослаблять мягкие правила. */
    internal fun fillQueueLocked(maxLevel: Int = 1) {
        val s = session ?: return
        val now = clock()
        val rules = MixRules(s, now)
        while (s.seedForced.isNotEmpty() && queue.size < cfg.queueSize) {
            val id = s.seedForced.removeFirst()
            val st = streams[StreamKind.SEED.key()] ?: break
            val c = st.items.firstOrNull { it.videoId == id } ?: continue
            if (!finalOk(c.meta, s, now) || rules.played(c.meta)) continue
            val q = QItem(c, StreamKind.SEED, 0, 0.0, locked = true)
            queue += q; rules.onPicked(q)
        }
        while (queue.size < cfg.queueSize) {
            val pick = mixer.pick(streams.values, rules, rules.recentKeys, maxLevel) ?: break
            levelCounts[pick.level]++
            val q = QItem(pick.cand, pick.stream.kind, pick.level, pick.score)
            queue += q
            rules.onPicked(q)
        }
        publishLocked()
        probeHeadLocked()
    }

    /** Перестройка непривязанной части очереди (после реакций: веса потоков изменились). */
    internal fun rebuildTailLocked() {
        session ?: return
        queue.removeAll { !it.locked }
        fillQueueLocked()
    }

    /** Ближайший трек очереди: заранее узнать у YouTube его оценку (дизлайк в аккаунте → бан до выдачи плееру). */
    private fun probeHeadLocked() {
        for (q in queue.take(2)) {
            val id = q.cand.videoId
            if (likeStatuses.value[id] != null || q.cand.meta.track.likeStatus != LikeStatus.NONE) continue
            if (probed.add(id)) runCatching { likeProbe(id) }
        }
    }

    private fun handOutLocked(n: Int): List<Track> {
        val s = session ?: return emptyList()
        val now = clock()
        val out = ArrayList<Track>(n)
        val served = ArrayList<WaveServedTrack>(n)
        var guard = 0
        while (out.size < n && guard++ < n + 40) {
            if (queue.isEmpty()) { fillQueueLocked(); if (queue.isEmpty()) fillQueueLocked(RadioMixer.MAX_LEVEL); if (queue.isEmpty()) break }
            val q = queue.removeAt(0)
            val m = q.cand.meta
            // жёсткий фильтр в момент выдачи: за время ожидания в очереди трек могли дизлайкнуть/забанить
            if (!finalOk(m, s, now) || s.sequence.any { it.videoId == m.videoId || it.meta.normKey == m.normKey }) continue
            s.sequence += seqItemOf(q)
            served += servedOf(q)
            if (s.sequence.size > 400) s.sequence.subList(0, 100).clear()
            s.handedOut++
            s.tickTrack()
            if (s.seedBias > 0) s.seedBias = (s.seedBias - cfg.seedBiasDecayPerTrack).coerceAtLeast(0.0)
            streamOf(q.cand.seedKey)?.let { st -> st.served++; if (st.boostLeft > 0) st.boostLeft-- }
            out += m.track
        }
        if (served.isNotEmpty()) diag.recordServed(served)
        publishLocked()
        if (s.handedOut % 5 == 0 || out.isEmpty()) publishDiagLocked()
        probeHeadLocked()
        return out
    }

    private fun servedOf(q: QItem): WaveServedTrack {
        val m = q.cand.meta
        val (tracks, artists) = styleSnapshotLocked().radiosWith(m)
        return WaveServedTrack(m.videoId, m.track.title, m.track.artistsText.ifEmpty { m.artistName }, streamOf(q.cand.seedKey)?.let(::statName) ?: "—",
            tracks, artists, liked = isLikedTrack(m), relaxed = q.level >= 2)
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
            temperature = rc.temperature.toFloat(),
            srcBoost = streams.values.associate { it.key to it.factor(rc) }, queue = queue.map { it.cand.videoId },
        )
        writer.trySend { store.saveSession(snap) }
    }

    /** Сколько ещё не сыгранных и не отфильтрованных треков в активных потоках (грубая оценка буфера). */
    internal fun availableLocked(): Int {
        val s = session ?: return 0
        val now = clock()
        val played = s.sequence.mapTo(HashSet()) { it.videoId }
        queue.mapTo(played) { it.cand.videoId }
        val seen = HashSet<String>()
        var n = 0
        for (st in streams.values) {
            if (st.muted) continue
            for (c in st.items) if (c.videoId !in played && seen.add(c.videoId) && finalOk(c.meta, s, now)) n++
        }
        return n
    }

    internal suspend fun bufferSize(): Int = lock.withLock { availableLocked() }

    /** Ждёт завершения фоновых запросов потоков (для тестов и симуляции). */
    internal suspend fun awaitIdle() { withTimeoutOrNull(60_000) { fetchState.first { it.second == 0 } } }

    // ═════════════════════════ правила выбора ═════════════════════════

    /** Правила выбора трека для текущей сессии; знает выданное и уже стоящее в очереди. */
    private inner class MixRules(val s: WaveSession, val now: Long, val snap: StyleIndex.Snapshot = styleSnapshotLocked()) : RadioMixer.Rules {
        val bucket = ctxBucketOf(now)
        val params = WaveParams.resolve(cfg, s, profile)
        val scorer = Scorer(cfg, profile, s, params, now, bucket)
        val character = s.settings.character
        val settingsOn = s.settings.activity != null || s.settings.mood != null || s.settings.language != null
        private val seq = ArrayList<TrackMeta>()
        private val likedFlags = ArrayList<Boolean>()
        val recentKeys = ArrayList<String?>()
        private val playedIds = HashSet<String>()
        private val playedNorms = HashSet<String>()
        private val artistLast = HashMap<String, Int>()
        private val albumLast = HashMap<String, Int>()
        /** В скольких положительных личных потоках есть трек (коллаборативное «соседство»). */
        private val support = HashMap<String, Int>()
        private val hardMemo = HashMap<String, Boolean>()
        private val settingMemo = HashMap<String, Double>()
        val hasPersonal: Boolean
        private val offlineGap: Int

        init {
            for (it in s.sequence) add(it.meta, it.seedKey)
            for (q in queue) add(q.cand.meta, q.cand.seedKey)
            for (st in streams.values) {
                if (!st.kind.personal || !st.positive() || st.kind == StreamKind.OFFLINE) continue
                for (c in st.items) support.merge(c.videoId, 1, Int::plus)
            }
            // личного материала достаточно — тогда чарты/«Главная» проходят только рядом с ним (иначе холодный старт)
            var personalLeft = 0
            for (st in streams.values) if (st.kind.personal && st.kind != StreamKind.OFFLINE && !st.muted) personalLeft += st.items.count { !played(it.meta) }
            hasPersonal = personalLeft >= rc.personalMinAvailable
            offlineGap = (streams[StreamKind.OFFLINE.key()]?.items?.size ?: 0).let { (it / 2).coerceIn(3, 50) }
        }

        private fun add(m: TrackMeta, key: String?) {
            val i = seq.size
            seq += m; recentKeys += key; likedFlags += isLikedTrack(m)
            playedIds += m.videoId; playedNorms += m.normKey
            artistLast[m.artistKey] = i
            m.albumId?.let { albumLast[it] = i }
        }

        fun onPicked(q: QItem) { add(q.cand.meta, q.cand.seedKey); hardMemo.clear() }

        fun played(m: TrackMeta) = m.videoId in playedIds || m.normKey in playedNorms

        private fun repeatOk(c: Candidate): Boolean {
            val m = c.meta
            val last = profile.lastPlayedAt(m.videoId, m.normKey) ?: return true
            val st = profile.trackState(m.videoId)
            val hours = when {
                isLikedTrack(m) -> rc.likedRepeatHours.toLong()
                st != null && st.skips > 0 && st.completions == 0 -> rc.skippedRepeatDays * 24L
                else -> rc.playedRepeatHours.toLong()
            }
            return now - last >= hours * HOUR_MS
        }

        /** «Близко к контексту»: кандидат из чартов/новинок/«Главной» допустим, только если он рядом с тем, что слушают. */
        private fun contextOk(c: Candidate): Boolean {
            if (!hasPersonal || character == WaveCharacter.POPULAR || settingsOn || s.exploreLeft > 0) return true
            val m = c.meta
            if (profile.artistAffinity(m.artistKey, bucket, now) >= rc.contextArtistAffinity) return true
            if (s.sessionArtist(m.artistKey, cfg.sessionEvidenceLambda) > 0.3) return true
            if ((support[m.videoId] ?: 0) >= rc.contextMinSupport) return true
            // плейлист «Настроений» любимого жанра — тоже рядом (жанр — из названия категории/плейлиста)
            if (c.source == CandSource.MOOD) {
                val g = m.tags.entries.filter { it.key.startsWith("genre:") && it.value >= 0.3f }.maxByOrNull { it.value }?.key
                if (g != null && profile.tagAffinity(g, bucket, now) >= rc.contextGenreAffinity) return true
            }
            return false
        }

        override fun hardOk(c: Candidate, s: RadioStream): Boolean {
            val memoKey = (if (s.kind == StreamKind.CONTEXT) "c" else if (s.kind == StreamKind.OFFLINE) "o" else "p") + c.videoId
            hardMemo[memoKey]?.let { return it }
            val r = hardOkRaw(c, s)
            hardMemo[memoKey] = r
            return r
        }

        private fun hardOkRaw(c: Candidate, st: RadioStream): Boolean {
            val m = c.meta
            if (!finalOk(m, s, now)) return false
            if (st.kind == StreamKind.OFFLINE) {
                // без сети каталог мал: повтор допустим, но не раньше чем через половину скачанного
                val from = (seq.size - offlineGap).coerceAtLeast(0)
                for (i in from until seq.size) if (seq[i].videoId == m.videoId || seq[i].normKey == m.normKey) return false
            } else {
                if (played(m)) return false
                if (!repeatOk(c)) return false
            }
            if (!scorer.languageOk(m) || scorer.activityExcluded(m)) return false
            if (params.discover && isLikedTrack(m)) return false
            if (st.kind == StreamKind.CONTEXT && !contextOk(c)) return false
            return true
        }

        /** Проверяем стиль только у «Моей волны» без разведки: волна «от» и «Популярное» — явный запрос другого. */
        private val myStyle = s.seed is WaveSeed.MyWave && s.exploreLeft == 0 && character != WaveCharacter.POPULAR

        /** Артист и так «свой»: лайкнут, любимый или его уже слушают. */
        private fun familiarArtist(m: TrackMeta): Boolean = artistKeysOf(m).any { profile.artistLiked(it) } ||
            profile.artistAffinity(m.artistKey, bucket, now) >= rc.styleArtistAffinity

        /** Свидетельства «это мой стиль» относительно нужного для этого радио (≥ 1 — подходит). */
        private fun evidence(m: TrackMeta, key: String?): Double = snap.evidenceRatio(m, key)

        /** Подходит ли трек по стилю на уровне ослабления [level] (лайки и свои артисты — всегда). */
        fun styleOk(m: TrackMeta, key: String?, level: Int): Boolean {
            if (level >= 3 || !myStyle || !snap.informative || isLikedTrack(m) || familiarArtist(m)) return true
            return evidence(m, key) >= (if (level >= 2) 0.5 else 1.0)
        }

        private fun styleReject(c: Candidate, st: RadioStream, level: Int): Boolean = when (st.kind) {
            StreamKind.LIKED, StreamKind.RECENT, StreamKind.LIKED_MIX, StreamKind.ARTIST ->
                if (st.trusted && st.positive()) false
                else if (snap.informative) !styleOk(c.meta, st.key, level) else myStyle && level == 0 && c.seedOrder >= rc.styleBlindHead && !isLikedTrack(c.meta)
            else -> false
        }

        fun coreOf(key: String): Double? = snap.core(key)

        /** Сколько треков потока подходят по стилю (played/повторы не смотрим: это свойство самого радио). */
        fun inStyleCount(st: RadioStream): Int = st.items.count { !styleReject(it, st, 1) }

        /** Трек можно поставить, не ослабляя правил стиля (разнообразие не проверяется) — запас потока. */
        fun eligible(c: Candidate, st: RadioStream): Boolean = hardOk(c, st) && !styleReject(c, st, 1)

        /** Артист уже выбрал свою норму в окне разнообразия. */
        fun artistFull(m: TrackMeta): Boolean {
            var cnt = 0
            for (i in (seq.size - rc.artistWindow).coerceAtLeast(0) until seq.size) if (seq[i].artistKey == m.artistKey) cnt++
            return cnt >= rc.artistMaxInWindow
        }

        override fun softReject(c: Candidate, s: RadioStream, level: Int): String? {
            val m = c.meta
            if (styleReject(c, s, level)) return "style"
            val n = seq.size
            val gapBase = if (params.discover) rc.artistGapDiscover else rc.artistGapDefault
            // зазор артиста ослабляется только в крайнем случае (уровень 4) или без сети (скачанного мало)
            val gap = if (level >= 4 || (s.kind == StreamKind.OFFLINE && level >= 2)) 3 else gapBase
            artistLast[m.artistKey]?.let { if (n - it < gap) return "artistGap" }
            if (level == 0) {
                if (artistFull(m)) return "artist30"
                m.albumId?.let { a -> albumLast[a]?.let { if (n - it < rc.albumGap) return "album" } }
                if (isLikedTrack(m)) {
                    var liked = 0
                    for (i in (n - rc.likedWindow + 1).coerceAtLeast(0) until n) if (likedFlags[i]) liked++
                    if (liked >= rc.likedCap(character)) return "liked"
                }
            }
            if (level <= 1 && params.discover &&
                (profile.artistPlays(m.artistKey) >= cfg.discoverArtistMaxPlays || profile.artistLiked(m.artistKey))) return "discover"
            return null
        }

        override fun score(c: Candidate, s: RadioStream): Double {
            val m = c.meta
            var sc = 0.0
            sc += rc.aSupport * min(evidence(m, s.key), rc.supportCap.toDouble())
            sc += rc.aArtist * profile.artistAffinity(m.artistKey, bucket, now)
            sc += rc.aSessionArtist * tanh(this.s.sessionArtist(m.artistKey, cfg.sessionEvidenceLambda) / cfg.sessionEvidenceScale)
            sc += rc.aTrack * profile.trackAffinity(m.videoId, now)
            val ts = profile.trackState(m.videoId)
            if (ts != null && ts.skips > ts.completions) sc -= rc.skippedBeforePenalty
            if (settingsOn) sc += rc.aSetting * setting(m)
            var sim = 0.0
            for (i in (seq.size - rc.mmrWindow).coerceAtLeast(0) until seq.size) sim = max(sim, Tags.cosine(m.tags, seq[i].tags))
            sc -= rc.mmrLambda * sim
            when (character) {
                WaveCharacter.DISCOVER -> sc += 0.4 * scorer.noveltyOf(m)
                WaveCharacter.FAVORITE -> sc += 0.2 * (1.0 - scorer.noveltyOf(m))
                else -> {}
            }
            if (m.isRemix) sc -= 0.2
            if (m.isLive) sc -= 0.3
            if (s.kind == StreamKind.LIBRARY) sc += random.nextDouble() * 0.3   // лайки — вперемешку, не всегда самые свежие
            return sc
        }

        private fun setting(m: TrackMeta): Double = settingMemo.getOrPut(m.videoId) { scorer.settingMatch(m) }

        override fun kindWeight(kind: StreamKind): Double {
            var w = rc.kindBase(character, kind)
            if (this.s.seed !is WaveSeed.MyWave) {
                if (kind == StreamKind.SEED) w *= max(0.25, this.s.seedBias)
                else if (kind == StreamKind.LIKED_MIX || kind == StreamKind.LIKED || kind == StreamKind.LIBRARY || kind == StreamKind.ARTIST) w *= 0.4
            }
            if (kind == StreamKind.CONTEXT) {
                if (settingsOn) w = max(w, if (character == WaveCharacter.FAVORITE) 1.0 else 3.0)
                if (this.s.exploreLeft > 0) w = max(w, 0.15) * rc.exploreContextFactor
                if (!hasPersonal) w = max(w, 1.0)
            }
            return w
        }

        private val streamMemo = HashMap<String, Double>()

        override fun streamWeight(s: RadioStream, level: Int): Double = streamMemo.getOrPut(s.key + "#" + (level >= 2)) {
            if (s.muted && (s.mutedByDislike || level < 2)) return@getOrPut 0.0
            var w = if (s.muted) rc.minFactor else s.factor(rc)
            if (myStyle && !s.trusted && (s.kind == StreamKind.LIKED || s.kind == StreamKind.RECENT)) snap.core(s.key)?.let { w *= max(rc.styleCoreFloor, it) }
            if (s.kind == StreamKind.RECENT) w *= 0.5 + 0.5 * exp(-(this.s.handedOut - s.bornAt) / 30.0)
            if (settingsOn) {
                // явный запрос (настроение/занятие/язык): потоки, чьи ближайшие треки ему соответствуют, — вперёд
                val head = s.items.asSequence().filter { !played(it.meta) }.take(6).toList()
                if (head.isNotEmpty()) w *= 0.15 + head.map { setting(it.meta) }.average()
                if (s.key == StreamKind.CONTEXT.key("mood")) w *= 2.0
            }
            w
        }
    }

    // ═════════════════════════ seed ═════════════════════════

    private fun seedTitle(seed: WaveSeed): String = when (seed) {
        is WaveSeed.ByTrack -> seed.track.title
        is WaveSeed.ByArtist -> seed.name
        is WaveSeed.ByAlbum -> seed.title
        is WaveSeed.ByPlaylist -> seed.title
        WaveSeed.MyWave -> "Моя волна"
    }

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
        val st = RadioStream(StreamKind.SEED.key(), StreamKind.SEED, (seed as? WaveSeed.ByTrack)?.track?.videoId, seedTitle(seed), s.handedOut)
        st.addAll(cands.sortedBy { it.seedOrder }.onEach { metaCache[it.videoId] = it.meta })
        st.fetchedAtMs = now; st.fetches = 1
        streams[st.key] = st
        s.seedKey = key
        s.seedBias = 1.0
        val forced = LinkedHashSet<String>()
        if (seed is WaveSeed.ByTrack) forced += seed.track.videoId
        for (c in st.items) { if (forced.size >= cfg.seedForcedTracks) break; forced += c.videoId }
        s.seedForced.addAll(forced)
        writer.trySend { store.saveCandidates(cands) }
    }

    // ═════════════════════════ потоки ═════════════════════════

    /**
     * Набор потоков сессии. На старте: радио «Мне нравится», радио 2–3 свежих лайков, радио недавно дослушанного,
     * сами лайки; любимые артисты — если лайков мало; чарты/«Главная» — только для холодного старта, «Популярного»
     * и явных настроек (иначе — лишь малая доля и только близкое к контексту).
     */
    private fun planStreamsLocked(s: WaveSession, initial: Boolean) {
        val now = clock()
        val ch = s.settings.character
        val settingsOn = s.settings.activity != null || s.settings.mood != null || s.settings.language != null
        if (rc.kindBase(ch, StreamKind.LIBRARY) > 0.0) ensureStreamLocked(s, StreamKind.LIBRARY, null)
        if (rc.kindBase(ch, StreamKind.LIKED_MIX) > 0.0 && (likedOrder.isNotEmpty() || profile.likedTrackIds().isNotEmpty()))
            ensureStreamLocked(s, StreamKind.LIKED_MIX, null)
        if (initial) {
            openLikedStreamsLocked(s, rc.startLikedStreams, fresh = true)
            val likedNow = streams.values.filter { it.kind == StreamKind.LIKED }.mapNotNull { it.anchorId }.toHashSet()
            for (id in profile.recentCompleted(rc.startRecentStreams + likedNow.size, now - rc.recentCompletedHours * HOUR_MS)
                .filter { it !in likedNow }.take(rc.startRecentStreams)) openTrackStreamLocked(s, id, StreamKind.RECENT)
        }
        val personalSeeds = streams.values.count { it.kind == StreamKind.LIKED || it.kind == StreamKind.RECENT }
        if (personalSeeds < 3 || favoriteArtists.isNotEmpty() && profile.totalEvents < cfg.matureEvents) openArtistStreamsLocked(s, if (personalSeeds < 3) 2 else 1)
        val cold = likedOrder.isEmpty() && profile.likedTrackIds().isEmpty() && personalSeeds == 0 &&
            streams.values.none { it.kind == StreamKind.ARTIST || it.kind == StreamKind.SEED }
        if (cold || ch == WaveCharacter.POPULAR) { ensureStreamLocked(s, StreamKind.CONTEXT, "chart"); ensureStreamLocked(s, StreamKind.CONTEXT, "home") }
        if (settingsOn || cold) ensureStreamLocked(s, StreamKind.CONTEXT, "mood")
        if (!cold && ch != WaveCharacter.FAVORITE && rc.kindBase(ch, StreamKind.CONTEXT) > 0.0) ensureStreamLocked(s, StreamKind.CONTEXT, "home")
    }

    /** Свежие лайки: сначала самые новые, остальное — случайно из [RadioConfig.likedSeedPool] свежих. */
    private fun likedSeedsLocked(): List<String> {
        val now = clock()
        val fromYt = likedOrder
        val fromYtSet = fromYt.toHashSet()
        val local = profile.likedTrackIds().filter { it !in fromYtSet }.sortedByDescending { profile.trackAffinity(it, now) }
        return (fromYt + local).filter { id ->
            val m = metaCache[id]
            !profile.isTrackBanned(id, m?.normKey ?: "", now) && likeStatuses.value[id] != LikeStatus.DISLIKE
        }
    }

    /**
     * Радио ещё [n] лайков. Лайки выбираются случайно из свежих, но с весом: чем больше лайк похож на остальные
     * ([StyleIndex.Snapshot.likeCore]), тем чаще; случайный лайк «не из той оперы» своё радио почти не получает.
     */
    private fun openLikedStreamsLocked(s: WaveSession, n: Int, fresh: Boolean) {
        val seeds = likedSeedsLocked()
        if (seeds.isEmpty()) return
        val used = streams.values.mapNotNull { it.anchorId }.toHashSet() + s.spentSeeds
        val snap = styleSnapshotLocked()
        // пока радио не знаем, подсказка — сколько ещё лайков у того же артиста
        val byArtist = HashMap<String, Int>()
        for (id in seeds.take(STYLE_LIKES)) metaCache[id]?.let { m -> artistKeysOf(m).forEach { byArtist.merge(it, 1, Int::plus) } }
        val myStyle = s.seed is WaveSeed.MyWave
        fun weight(id: String): Double {
            if (!myStyle) return 1.0
            val arts = metaCache[id]?.let(::artistKeysOf) ?: return 0.5
            val own = (arts.maxOfOrNull { byArtist[it] ?: 1 } ?: 1) - 1
            return max(0.02, snap.likeCore(id, arts) ?: min(1.0, 0.5 + 0.25 * own))
        }
        val pool = seeds.take(rc.likedSeedPool).filter { it !in used }.associateWithTo(LinkedHashMap(), ::weight)
        val pick = ArrayList<String>()
        if (fresh) pick += pool.entries.filter { it.value >= 0.3 }.take(2).map { it.key }
        while (pick.size < n) pick += weightedPick(pool.filterKeys { it !in pick }) ?: break
        if (pick.size < n) pick += seeds.drop(rc.likedSeedPool).filter { it !in used && it !in pick }.shuffled(random).sortedByDescending { weight(it) }.take(n - pick.size)
        for (id in pick.take(n)) openTrackStreamLocked(s, id, StreamKind.LIKED)
    }

    private fun weightedPick(w: Map<String, Double>): String? {
        if (w.isEmpty()) return null
        var r = random.nextDouble() * w.values.sum()
        for ((k, v) in w) { r -= v; if (r <= 0) return k }
        return w.keys.last()
    }

    private fun openArtistStreamsLocked(s: WaveSession, n: Int) {
        val now = clock()
        val have = streams.values.count { it.kind == StreamKind.ARTIST }
        if (have >= rc.maxArtistStreams) return
        val fav = if (profile.totalEvents < cfg.matureEvents) favoriteArtists.map { it.id } else emptyList()
        val top = profile.topArtists(8, now, 0.2).map { it.first }
        val ids = (fav.shuffled(random) + top).distinct()
            .filter { !it.startsWith("n:") && !profile.isArtistBanned(it, now) && !s.blockedArtists.containsKey(it) && streams[StreamKind.ARTIST.key(it)] == null }
        for (id in ids.take(min(n, rc.maxArtistStreams - have))) ensureStreamLocked(s, StreamKind.ARTIST, id)
    }

    /** Радио трека как поток вида [kind] (лайк/дослушанное); если поток этого трека уже есть — он же. */
    private fun openTrackStreamLocked(s: WaveSession, videoId: String, kind: StreamKind): RadioStream? {
        if (offline) return null
        streams[StreamKind.LIKED.key(videoId)]?.let { return it }
        streams[StreamKind.RECENT.key(videoId)]?.let { if (kind == StreamKind.RECENT) return it }
        if (kind == StreamKind.LIKED) streams.remove(StreamKind.RECENT.key(videoId))?.let { old ->
            val st = RadioStream(kind.key(videoId), kind, videoId, old.title, s.handedOut)
            st.addAll(old.items); st.continuation = old.continuation; st.continuations = old.continuations; st.fetches = old.fetches
            st.good = old.good; st.bad = old.bad; st.trusted = old.trusted; st.fetchedAtMs = old.fetchedAtMs
            streams[st.key] = st
            evictWeakestLocked(kind, st.key, rc.maxLikedStreams)
            return st
        }
        val max = if (kind == StreamKind.LIKED) rc.maxLikedStreams else rc.maxRecentStreams
        evictWeakestLocked(kind, null, max - 1)
        return ensureStreamLocked(s, kind, videoId)
    }

    /** Оставить не больше [keep] потоков вида: вытесняется самый слабый/старый (радио-свидетельства о стиле при этом не теряются). */
    private fun evictWeakestLocked(kind: StreamKind, except: String?, keep: Int) {
        while (true) {
            val same = streams.values.filter { it.kind == kind }
            if (same.size <= keep) return
            val weakest = same.filter { it.key != except }.minByOrNull {
                // сначала заглушённые, потом старые; начавший проваливаться пусть доработает до заглушения, а не откроется заново
                (if (it.muted) 0.0 else max(if (it.bad > it.good) 2.0 else 1.0, it.factor(rc)) * 10) + it.bornAt * 0.01 + (if (it.boostLeft > 0) 100 else 0)
            } ?: return
            streams.remove(weakest.key)
            // «потрачено» — только радио, которое действительно загрузилось: не открывшееся из-за сети попробуем снова
            if (weakest.loaded && (weakest.muted || weakest.bad > weakest.good)) weakest.anchorId?.let { session?.spentSeeds?.add(it) }
        }
    }

    /** Создать поток (из кэша Room, если свежий) и при необходимости запросить его в сети. */
    private fun ensureStreamLocked(s: WaveSession, kind: StreamKind, id: String?): RadioStream? {
        val key = kind.key(id)
        streams[key]?.let { return it }
        if (kind in loginRequired) return null
        val title = when (kind) {
            StreamKind.LIKED, StreamKind.RECENT -> metaCache[id]?.track?.title ?: id.orEmpty()
            StreamKind.ARTIST -> favoriteArtists.firstOrNull { it.id == id }?.name ?: profile.artistState(id ?: "")?.name ?: id.orEmpty()
            StreamKind.CONTEXT -> when (id) { "chart" -> "чарты"; "home" -> "главная"; "new" -> "новинки"; else -> "настроения" }
            else -> kind.label
        }
        val st = RadioStream(key, kind, id, title, s.handedOut)
        streams[key] = st
        if (kind == StreamKind.LIBRARY) fillLibraryLocked(st)
        val cached = cachedLists[key]
        if (cached != null && kind != StreamKind.LIBRARY && kind != StreamKind.CONTEXT) {
            val cands = cached.mapNotNull { vid -> metaCache[vid]?.let { Candidate(it, sourceForKind(kind, key), key, clock(), 0.5f) } }
            if (cands.size >= 5) st.addAll(cands)
        }
        val libDue = kind == StreamKind.LIBRARY && clock() - libraryFetchedAt >= LIBRARY_REFRESH_MS
        if ((st.items.isEmpty() && kind != StreamKind.LIBRARY) || libDue) launchFetchLocked(st, continuation = false)
        return st
    }

    private fun sourceForKind(kind: StreamKind, key: String): CandSource = when (kind) {
        StreamKind.ARTIST -> CandSource.R_ART
        StreamKind.LIBRARY, StreamKind.OFFLINE -> CandSource.LIB
        StreamKind.SEED -> CandSource.SEED
        StreamKind.CONTEXT -> when (key.substringAfter(':')) { "chart" -> CandSource.CHART; "new" -> CandSource.NEW; "home" -> CandSource.HOME; else -> CandSource.MOOD }
        else -> CandSource.R_TRK
    }

    /** «Мои лайки» из известного порядка лайков (без сети): свежие блоками вперемешку. */
    private fun fillLibraryLocked(st: RadioStream) {
        val now = clock()
        val ids = likedSeedsLocked()
        val blocks = listOf(ids.take(20), ids.drop(20).take(60), ids.drop(80))
        val ordered = blocks.flatMap { it.shuffled(random) }
        st.addAll(ordered.mapNotNull { id -> metaCache[id]?.let { Candidate(it, CandSource.LIB, st.key, now, 0.5f) } })
    }

    /**
     * Поддержка потоков после каждой выдачи: продолжение потоков, где мало подходящих; новые сиды, когда
     * подходящих во всех потоках мало. Всё — в фоне; [force] — открыть новые сиды без оглядки на буфер.
     */
    private fun maintainLocked(force: Boolean = false) {
        val s = session ?: return
        if (offline) return
        inForceMaintain = force
        val rules = MixRules(s, clock())
        fun left(st: RadioStream) = st.items.count { rules.eligible(it, st) }
        // Продолжение радио уходит от сида, а стоит столько же, сколько радио ещё одного лайка: пока есть неоткрытые лайки, открываем их
        val anchors = streams.values.mapNotNull { it.anchorId }.toHashSet()
        val moreSeeds = s.seed is WaveSeed.MyWave && likedSeedsLocked().count { it !in anchors && it !in s.spentSeeds } >= rc.maxLikedStreams
        fun pagesOf(st: RadioStream) = if (moreSeeds && (st.kind == StreamKind.LIKED || st.kind == StreamKind.RECENT)) 0 else rc.maxContinuations
        // радио, где почти ничего нет в стиле, продолжением не исправить: оно уходит от сида ещё дальше
        fun offStyle(st: RadioStream) = st.items.size >= rc.continueMinItems && rules.inStyleCount(st) < rc.continueMinInStyle
        // продолжений одновременно немного ([RadioConfig.maxContinuationsInFlight]): сначала самые близкие ко вкусу и наименее продолжённые
        fun continueInOrder(list: List<RadioStream>) {
            for (st in list.sortedWith(compareByDescending<RadioStream> { rules.coreOf(it.key) ?: 1.0 }.thenBy { it.continuations })) launchFetchLocked(st, continuation = true)
        }
        val wanted = ArrayList<RadioStream>()
        for (st in streams.values.toList()) {
            if (st.muted || st.fetching || st.kind == StreamKind.OFFLINE) continue
            if (left(st) >= rc.continueBelow) continue
            when {
                st.continuation != null && st.continuations < pagesOf(st) && !offStyle(st) -> wanted += st
                st.fetches == 0 -> launchFetchLocked(st, continuation = false)
            }
        }
        continueInOrder(wanted)
        if (force) {
            // голодание (на мягких правилах выбрать нечего): продолжения всех потоков и разведочные источники
            continueInOrder(streams.values.filter { !it.muted && !it.fetching && it.continuation != null && it.continuations < pagesOf(it) && !offStyle(it) })
            if (rc.kindBase(s.settings.character, StreamKind.CONTEXT) > 0.0 || s.settings.activity != null || s.settings.mood != null || s.settings.language != null) {
                ensureStreamLocked(s, StreamKind.CONTEXT, "mood")
                ensureStreamLocked(s, StreamKind.CONTEXT, "new")
            }
            openArtistStreamsLocked(s, 1)
        }
        // запас — только то, что можно поставить, не ослабляя стиль (сами лайки не в счёт: незнакомое должно оставаться);
        // много треков трёх артистов — тоже не запас: зазор между треками артиста пришлось бы ослаблять
        val needArtists = rc.supplyArtistGaps * (if (s.settings.character == WaveCharacter.DISCOVER) rc.artistGapDiscover else rc.artistGapDefault)
        fun supply(): Int {
            val ids = HashSet<String>(); val artists = HashSet<String>()
            for (st in streams.values) if (!st.muted && st.kind != StreamKind.LIBRARY) for (c in st.items) if (rules.eligible(c, st) && !rules.artistFull(c.meta)) { ids += c.videoId; artists += c.meta.artistKey }
            return min(ids.size, (artists.size * rc.minAvailable / needArtists).toInt())
        }
        val avail = supply()
        if (avail < rc.minAvailable || force) {
            val liked = streams.values.filter { it.kind == StreamKind.LIKED && !it.muted }
            val loading = liked.count { it.fetching }
            val want = if (avail < rc.minAvailable / 2) 2 else 1
            if (liked.size < rc.maxLikedStreams) { if (loading < want) openLikedStreamsLocked(s, want - loading, fresh = false) }
            else if (loading == 0 && moreSeeds && (force || s.handedOut - s.lastReseedAt >= rc.reseedEvery)) {
                // все места заняты, а подходящего мало: радио, где почти ничего не осталось, уступает место радио другого лайка
                val spent = liked.filter { it.loaded && it.boostLeft == 0 && it.bad <= it.good && left(it) < rc.continueBelow }.minByOrNull { left(it) }
                s.lastReseedAt = s.handedOut
                if (spent != null) { streams.remove(spent.key); spent.anchorId?.let { s.spentSeeds += it }; openLikedStreamsLocked(s, 1, fresh = false) }
                // радио полны, но артисты в них одни и те же: идём глубже по самому близкому к вкусу
                else streams.values.filter { (it.kind == StreamKind.LIKED || it.kind == StreamKind.RECENT) && !it.muted && !it.fetching && it.continuation != null && it.continuations < rc.maxContinuations && !offStyle(it) }
                    .maxByOrNull { (rules.coreOf(it.key) ?: 1.0) - it.continuations }?.let { launchFetchLocked(it, continuation = true) }
            }
            if (avail < rc.minAvailable / 2) openArtistStreamsLocked(s, 1)
            if (streams.values.none { it.fetching } && availableLocked() == 0) {
                // личных источников нет совсем — чарты/«Главная» как последний резерв
                ensureStreamLocked(s, StreamKind.CONTEXT, "home"); ensureStreamLocked(s, StreamKind.CONTEXT, "chart")
            }
        }
        publishDiagLocked()
    }

    private fun bumpFetch(dInFlight: Int, newData: Boolean) {
        val (v, n) = fetchState.value
        fetchState.value = (if (newData) v + 1 else v) to (n + dInFlight).coerceAtLeast(0)
    }

    /** Продолжение не запущено из-за ограничения числа одновременных: после завершения любого запроса поддержка потоков повторится. */
    private var continuationDeferred = false
    private var deferredForce = false
    private var inForceMaintain = false

    private fun launchFetchLocked(st: RadioStream, continuation: Boolean) {
        val now = clock()
        if (offline || st.fetching || now < st.downUntilMs) return
        // продолжения дорогие и уходят от сида: одновременно не больше нескольких
        if (continuation && streams.values.count { it.fetching && it.fetchingContinuation } >= rc.maxContinuationsInFlight) { continuationDeferred = true; deferredForce = deferredForce || inForceMaintain; return }
        val s = session
        st.fetching = true
        st.fetchingContinuation = continuation
        bumpFetch(+1, false)
        val token = st.continuation
        scope.launch {
            val t0 = clock()
            var page: CandidateProvider.RadioPage? = null
            var error: Exception? = null
            try {
                page = withTimeout(rc.fetchTimeoutMs) { fetchStream(st, if (continuation) token else null) }
            } catch (e: TimeoutCancellationException) {
                error = java.io.IOException("таймаут")
            } catch (e: CancellationException) {
                lock.withLock { st.fetching = false; bumpFetch(-1, false) }
                throw e
            } catch (e: Exception) { error = e }
            lock.withLock {
                st.fetching = false
                guarded("поток ${st.key}") { mergeFetchLocked(s, st, page, error, continuation, clock() - t0) }
                bumpFetch(-1, true)
                // место под продолжение освободилось, а отложенные ждут — запускаем следующее
                if (continuationDeferred && session === s && s != null) { val f = deferredForce; continuationDeferred = false; deferredForce = false; guarded("поддержка потоков") { maintainLocked(force = f) } }
            }
        }
    }

    private suspend fun fetchStream(st: RadioStream, token: String?): CandidateProvider.RadioPage {
        val anchor = st.anchorId?.let { lock.withLock { metaCache[it] } }
        if (token != null) return provider.continuation(token, sourceForKind(st.kind, st.key), st.key, anchor)
        return when (st.kind) {
            StreamKind.LIKED_MIX -> provider.likedMixPage()
            StreamKind.LIKED, StreamKind.RECENT -> provider.trackRadioPage(st.anchorId!!, CandSource.R_TRK, anchor, st.key)
            StreamKind.ARTIST -> CandidateProvider.RadioPage(provider.artistTracks(st.anchorId!!, CandSource.R_ART, st.key), null)
            StreamKind.LIBRARY -> CandidateProvider.RadioPage(provider.library(), null)
            StreamKind.CONTEXT -> CandidateProvider.RadioPage(
                when (st.anchorId) {
                    "chart" -> provider.charts()
                    "home" -> provider.home()
                    "new" -> provider.newReleases()
                    else -> moodTask()
                },
                null,
            )
            StreamKind.SEED, StreamKind.OFFLINE -> CandidateProvider.RadioPage(emptyList(), null)
        }
    }

    private fun mergeFetchLocked(s: WaveSession?, st: RadioStream, page: CandidateProvider.RadioPage?, error: Exception?, continuation: Boolean, ms: Long) {
        val now = clock()
        refillCount++
        if (page == null) {
            val msg = error?.message ?: error?.let { it::class.simpleName } ?: "ошибка"
            st.lastError = if (error is NotLoggedInException) "нужен вход" else msg
            // повтор не раньше чем через [RadioConfig.streamBackoffMs]; неудавшееся радио не «потрачено» и откроется снова
            st.downUntilMs = now + rc.streamBackoffMs
            if (error is NotLoggedInException) loginRequired += st.kind
            if (error !is NotLoggedInException) diag.recordError(now, "${st.title}: $msg")
            publishDiagLocked()
            return
        }
        st.lastError = null; st.lastFetchMs = ms; st.fetchedAtMs = now; st.fetches++
        if (continuation) st.continuations++
        st.continuation = page.continuation
        val cands = page.cands.map { c -> c.copy(meta = artistTags.apply(c.meta)) }
        for (c in cands) { artistTags.observe(c.meta); metaCache[c.videoId] = c.meta }
        if (st.kind == StreamKind.LIBRARY) {
            libraryFetchedAt = now
            val ids = cands.map { it.videoId }
            if (ids.isNotEmpty()) setLikedOrderLocked(ids + likedOrder.filter { it !in ids.toHashSet() })
            // порядок: свежие лайки блоками вперемешку
            st.remove { true }
            fillLibraryLocked(st)
            st.addAll(cands)
        } else {
            st.addAll(cands)
            if (!continuation && !st.mutedByDislike) style.put(st.key, st.anchorId?.let { metaCache[it] }, cands.map { it.meta })
        }
        if (cands.isEmpty()) diag.recordEmpty()
        if (cands.isNotEmpty()) {
            val persist = cands
            val listKey = st.key
            val ids = st.items.map { it.videoId }
            writer.trySend {
                store.saveCandidates(persist)
                if (st.kind != StreamKind.LIBRARY && st.kind != StreamKind.CONTEXT) store.saveRadioEdges(mapOf(listKey to ids), now)
            }
        }
        if (s != null && session === s && cands.isNotEmpty()) {
            rebuildTailLocked()
        }
        publishDiagLocked()
    }

    private fun statName(st: RadioStream): String = when (st.kind) {
        StreamKind.LIKED_MIX -> "радио «Мне нравится»"
        StreamKind.LIBRARY -> "мои лайки"
        StreamKind.LIKED -> "лайк: ${st.title}"
        StreamKind.RECENT -> "дослуш.: ${st.title}"
        StreamKind.ARTIST -> "артист: ${st.title}"
        StreamKind.SEED -> "от: ${st.title}"
        StreamKind.CONTEXT -> st.title
        StreamKind.OFFLINE -> "скачанное"
    }

    /** Диагностика: активные потоки (сколько осталось, вес, исходы) и доли выданного. */
    private fun publishDiagLocked() {
        val s = session ?: return
        val played = s.sequence.mapTo(HashSet()) { it.videoId }
        val stats = streams.values.map { st ->
            val left = st.items.count { it.videoId !in played }
            val note = buildString {
                append("вес %.2f".format(java.util.Locale.US, st.factor(rc)))
                append(", выдано ${st.served}, +%.0f/−%.0f".format(java.util.Locale.US, st.good, st.bad))
                if (st.muted) append(", заглушён")
                if (st.fetching) append(", загрузка")
                st.lastError?.let { append(", ошибка: $it") }
            }
            WaveSourceStat(statName(st), st.kind.name, left, note, st.lastFetchMs, attempts = st.fetches, atMs = st.fetchedAtMs)
        }
        val liked = streams[StreamKind.LIBRARY.key()]?.items?.size ?: 0
        diag.replaceSources(clock(), stats, streams.values.sumOf { it.items.size }, liked, refillCount)
        val seq = s.sequence
        diag.recordSlots(WaveSlotShares(
            total = seq.size,
            familiar = seq.count { it.cls == SlotClass.FAMILIAR },
            adjacent = seq.count { it.cls == SlotClass.ADJACENT },
            novel = seq.count { it.cls == SlotClass.NOVEL },
            other = seq.count { it.cls != SlotClass.FAMILIAR && it.cls != SlotClass.ADJACENT && it.cls != SlotClass.NOVEL },
            liked = seq.count { isLikedTrack(it.meta) },
        ))
    }

    // ═════════════════════════ офлайн ═════════════════════════

    private suspend fun loadOfflineStreamLocked() {
        val now = clock()
        val s = session ?: return
        val tracks = try { downloads.downloadedTracks() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val cached = store.loadMetas(tracks.map { it.videoId })
        streams.clear()
        val st = RadioStream(StreamKind.OFFLINE.key(), StreamKind.OFFLINE, null, "скачанное", s.handedOut)
        val cands = tracks.take(cfg.offlinePoolMax).map { t ->
            val m = (cached[t.videoId] ?: metaCache[t.videoId] ?: tagger.meta(t)).copy(track = t)
            metaCache[t.videoId] = m
            Candidate(m, CandSource.LIB, st.key, now, 0.5f)
        }.filter { !profile.isTrackBanned(it.videoId, it.meta.normKey, now) }
        // любимое скачанное — ближе к началу, но вперемешку
        st.addAll(cands.shuffled(random).sortedByDescending { profile.trackAffinity(it.videoId, now) + random.nextDouble() * 0.5 })
        streams[st.key] = st
    }

    private suspend fun onNetworkChange(online: Boolean) {
        withContext(compute) {
            lock.withLock {
                val wasOffline = offline
                offline = !online
                val s = session
                if (s == null || wasOffline == offline) { publishLocked(); return@withLock }
                queue.clear()
                if (offline) loadOfflineStreamLocked() else { streams.remove(StreamKind.OFFLINE.key()); planStreamsLocked(s, initial = true) }
                fillQueueLocked()
                maintainLocked()
            }
        }
    }

    // ═════════════════════════ настроения ═════════════════════════

    /** Категории «Настроения и жанры» под настройки (или разведка); кэш категорий в Room на [WaveConfig.moodCategoryTtlDays]. */
    private suspend fun moodTask(): List<Candidate> {
        val now = clock()
        var cats = lock.withLock { moodCats }
        if (cats.isEmpty() || now - cats.minOf { it.syncedAt } > cfg.moodCategoryTtlDays * DAY_MS) {
            val fresh = provider.moodCategories()
            if (fresh.isNotEmpty()) { cats = fresh; lock.withLock { moodCats = fresh }; writer.trySend { store.saveMoodCategories(fresh) } }
        }
        val chosen = lock.withLock {
            val s = session
            chooseCategoriesLocked(cats, s?.settings, s?.let { WaveParams.resolve(cfg, it, profile) }, now)
        }
        val out = ArrayList<Candidate>()
        for (c in chosen) out += provider.moodTracks(c)
        return out.shuffled(random)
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
            // лучшая по запросу категория — всегда, остальные — случайно из близких
            return (scored.take(1) + scored.drop(1).shuffled(random)).map { it.first }.take(n)
        }
        val genres = cats.filter { c -> TagHeuristics.categoryTags(c.title).keys.any { it.startsWith("genre:") } }
        if (genres.isEmpty()) return cats.shuffled(random).take(1)
        val withAff = genres.map { c ->
            val aff = TagHeuristics.categoryTags(c.title).keys.filter { it.startsWith("genre:") }.maxOfOrNull { profile.tagAffinity(it, 0, now) } ?: 0.0
            c to aff
        }
        val s = session
        if (s?.exploreGenres == true) {
            // разведка (личные потоки не работают): жанры, которые слушают меньше всего
            s.exploreGenres = false
            return withAff.sortedBy { it.second }.take(maxOf(n * 2, genres.size / 2)).map { it.first }.shuffled(random).take(n + 1)
        }
        val discover = st?.character == WaveCharacter.DISCOVER
        val sorted = if (discover) withAff.sortedBy { it.second } else withAff.sortedByDescending { it.second }
        return sorted.take(n * 2).map { it.first }.shuffled(random).take(n)
    }

    /** Ошибка в фоновой задаче логируется и не роняет долгоживущие корутины движка (AppScope); отмена пробрасывается. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { WaveLog.warn("$what: ${e.message}", e) }
    }

    companion object {
        const val NET_DEBOUNCE_MS = 4_000L
        /** Сколько свежих лайков учитывать во вкусе и при скольких добавлять многократно дослушанное. */
        private const val STYLE_LIKES = 200
        private const val STYLE_FEW_LIKES = 10
        const val KV_FAVORITES = "favorite_artists"
        const val KV_HISTORY_HEAD = "import_history_head"
        const val KV_LIKED_ORDER = "liked_order"
        private const val HISTORY_HEAD = 20
        private const val LIKED_ORDER_MAX = 500
        private const val HOUR_MS = 3_600_000L
        private const val LIBRARY_REFRESH_MS = 30 * 60_000L
    }
}
