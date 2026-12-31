package com.volna.music.desktop.player

import com.volna.music.data.likes.LikeStateStore
import com.volna.music.data.likes.LikeStatusResolver
import com.volna.music.desktop.audio.AudioEngine
import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.desktop.audio.EngineTrack
import com.volna.music.desktop.log.AppLog
import com.volna.music.domain.AudioOutput
import com.volna.music.domain.CorrectedDurations
import com.volna.music.domain.differentDuration
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.PlayerController
import com.volna.music.domain.PlayerState
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.StreamTech
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.data.stats.ListenSink
import com.volna.music.player.CrossfadePlanner
import com.volna.music.player.LeaveKind
import com.volna.music.player.PlaybackTracker
import com.volna.music.player.QueueSnapshot
import com.volna.music.player.QueueSnapshotStore
import com.volna.music.player.SleepTimer
import com.volna.music.player.SleepTimerState
import kotlin.math.min
import com.volna.music.player.StreamQualityPolicy
import com.volna.music.player.WaveFeeder
import com.volna.music.player.WaveQueue
import com.volna.music.player.source.RangeSourceRefresher
import com.volna.music.player.source.RangeSource
import java.util.Objects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException

/** Что сделать с треком очереди в [DesktopPlayerController.editQueue]. */
sealed interface QueueEdit {
    data object Skip : QueueEdit
    data object Remove : QueueEdit
    data class Move(val to: Int) : QueueEdit
}

/**
 * Контроллер воспроизведения для desktop: очередь ([PlayQueue]) + аудио-движок ([AudioEngine]) + общие части Android-приложения
 * (трекер прослушиваний, питатель «Волны», таймер сна, снимок очереди).
 *
 * Все изменения идут через один поток-диспетчер ([scope]); состояние публикуется потокобезопасно в [state].
 * Следующий трек заранее отдаётся движку ([AudioEngine.setNext]), поэтому переходы бесшовные, а при включённом
 * кроссфейде — плавные. Ошибка трека: одна повторная попытка со свежей ссылкой, затем пропуск; три подряд — пауза.
 */
class DesktopPlayerController(
    private val engine: AudioEngine,
    private val resolver: StreamResolver,
    private val settings: SettingsRepository,
    private val bus: PlaybackEventBus,
    private val waveEngine: WaveEngine,
    private val network: NetworkMonitor,
    reporter: PlaybackReporter?,
    listens: ListenSink?,
    private val likeResolver: LikeStatusResolver?,
    private val http: OkHttpClient,
    val sleepTimer: SleepTimer,
    private val snapshots: QueueSnapshotStore?,
    appScope: CoroutineScope,
    private val log: (String) -> Unit = AppLog.logger,
    /** Единый источник правды об оценках: дизлайк убирает трек из очереди и пропускает его. */
    private val likes: LikeStateStore? = null,
    /** Громкость изменилась (для сохранения между запусками). */
    private val onVolumeChanged: (Float) -> Unit = {},
    private val tuning: Tuning = Tuning(),
    /** Ответ `next` для трека без артиста; null — не спрашивать. */
    private val lookupTrack: (suspend (String) -> Track)? = null,
    /** Проверка «есть ли сеть прямо сейчас» (монитор сети отстаёт после сна ПК); в тестах подменяется. */
    private val connectivityProbe: suspend () -> Boolean = { withContext(Dispatchers.IO) { tcpProbe() } },
    /** Песня вместо клипа из альбома ([com.volna.music.domain.ClipSongs]): спрашивается перед самым воспроизведением. */
    private val songs: suspend (Track) -> Track = { it },
) : PlayerController, AutoCloseable {
    /** Пороги сторожа и прогрева; в тестах уменьшаются. */
    class Tuning(
        val tickMs: Long = 1_000L,
        /** Буферизация/нет движения позиции дольше этого — считаем, что поток завис, и открываем трек заново. */
        val stallMs: Long = 15_000L,
        /** Получение ссылки на поток не должно длиться дольше. */
        val resolveStallMs: Long = 30_000L,
        val retryDelayMs: Long = 600L,
        val prefetchAhead: Int = 3,
        /** Как часто проверять сеть, пока трек ждёт её возвращения. */
        val netProbeMs: Long = 2_000L,
        /** Не чаще: публикация состояния при обычном движении позиции. */
        val publishMs: Long = 250L,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val queue = PlayQueue()
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _volume = MutableStateFlow(1f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private var source: QueueSource? = null
    private var waveSettings: WaveSettings? = null
    private var wantPlay = false
    private var loading = false
    private var error: String? = null
    private var consecutiveErrors = 0
    /** Трек, который сейчас загружен в движок (null — движок пуст, например после восстановления очереди). */
    private var engineId: String? = null
    private var currentStarted = false
    private var armedNextId: String? = null
    private var failJob: Job? = null
    /** Растёт при каждом запуске трека: отменяет устаревшие проверки сбоя и ожидания сети. */
    private var startGen = 0
    /** Текущий трек уже закончился (Ended), а подготовленный следующий ещё не начал играть. */
    private var endedAwaitingNext: String? = null
    private var retriedFor: String? = null
    private var restoredPositionMs = 0L
    private var streamTech: StreamTech? = null
    private var audioOutput: AudioOutput? = null

    /** Последняя известная позиция текущего трека: с неё трек открывается заново после сбоя. */
    private var lastPositionMs = 0L
    private var lastProgressAt = System.nanoTime()
    private var lastProgressPos = -1L
    private var loadingSince = 0L
    private var attemptsFor: String? = null
    private var attempts = 0
    /** Треки, у которых при обновлении ссылки сменился формат (itag): их надо открыть заново с той же позиции. */
    private val streamChanged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var prefetchJob: Job? = null
    private var recoverJob: Job? = null

    private var startJob: Job? = null
    private var nextJob: Job? = null
    private var waveStartJob: Job? = null
    private var lastPersistAt = 0L

    private val tracker = PlaybackTracker(
        bus = bus, reporter = reporter,
        sendHistory = { settings.loaded.first { it }; settings.settings.value.sendHistoryToYoutube },
        scope = appScope, listens = listens,
        offline = { !network.isOnline.value },
    )

    private val missingArtists = lookupTrack?.let { lookup ->
        com.volna.music.domain.MissingArtists(scope, lookup) { id, artists ->
            scope.launch {
                if (!queue.update(id) { if (it.artists.isEmpty()) it.copy(artists = artists) else it }) return@launch
                queue.current?.let { tracker.update(it) }
                publish()
                persist()
            }
        }
    }

    private val feeder = WaveFeeder(
        engine = waveEngine, scope = scope,
        queue = object : WaveQueue {
            override fun ahead(): Int = queue.ahead()
            override fun append(tracks: List<Track>) = appendTracks(tracks)
        },
        onError = {
            error = if (!network.isOnline.value) "Нет сети: не удалось получить следующие треки волны" else "Не удалось получить следующие треки волны"
            publish()
        },
    )

    init {
        scope.launch { engine.state.collect { onEngineState() } }
        scope.launch { engine.events.collect { onEngineEvent(it) } }
        scope.launch { sleepTimer.fired.collect { pauseNow() } }
        scope.launch { bus.events.collect { onBusEvent(it) } }
        likes?.let { store -> scope.launch { var prev = store.statuses.value; store.statuses.collect { cur -> onLikeStatuses(prev, cur); prev = cur } } }
        scope.launch { var prev: SleepTimerState? = null; sleepTimer.state.collect { st -> onSleepState(prev, st); prev = st } }
        scope.launch { while (isActive) { delay(tuning.tickMs); runCatching { watchdog() } } }
        scope.launch { refreshOutput(); restore() }
    }

    // ───────────── PlayerController ─────────────

    override fun playQueue(tracks: List<Track>, startIndex: Int, source: QueueSource) {
        if (tracks.isEmpty()) return
        scope.launch { replaceQueue(tracks, startIndex.coerceIn(0, tracks.size - 1), source, null, keepFeeder = false); startCurrent(0) }
    }

    override fun playWave(seed: WaveSeed, settings: WaveSettings?) {
        waveStartJob?.cancel()
        waveStartJob = scope.launch {
            loading = true; error = null; wantPlay = true; publish()
            try {
                val ws = settings ?: this@DesktopPlayerController.settings.let { it.loaded.first { l -> l }; it.settings.value.wave }
                val initial = feeder.start(seed, ws)
                replaceQueue(initial, 0, QueueSource.Wave(seed), ws, keepFeeder = true)
                startCurrent(0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                loading = false
                error = if (!network.isOnline.value) "Нет сети: волна недоступна" else "Не удалось запустить волну"
                log("волна: запуск не удался (${e.javaClass.simpleName})")
                publish()
            }
        }
    }

    override fun togglePlayPause() { scope.launch {
        if (queue.isEmpty) return@launch
        togglePlayPauseNow(forcePlay = false)
    } }

    /** Продолжить/начать (медиа-клавиши): не переключает, если уже играет. */
    fun play() { scope.launch {
        if (queue.isEmpty) return@launch
        if (!wantPlay || engine.state.value.status == EngineStatus.PAUSED || engineId != queue.current?.videoId) togglePlayPauseNow(forcePlay = true)
    } }

    /** Пауза (медиа-клавиши): не переключает, если уже на паузе. */
    fun pause() { scope.launch { if (wantPlay) pauseNow() } }

    private fun togglePlayPauseNow(forcePlay: Boolean) {
        error = null
        val e = engine.state.value
        when {
            engineId != queue.current?.videoId -> { wantPlay = true; startCurrent(restoredPositionMs) }
            wantPlay && !forcePlay && e.status != EngineStatus.ENDED -> pauseNow()
            e.status == EngineStatus.ENDED || e.status == EngineStatus.IDLE -> { wantPlay = true; startCurrent(0) }
            else -> { wantPlay = true; engine.resume(); publish() }
        }
    }

    private fun pauseNow() {
        wantPlay = false
        engine.pause()
        tracker.paused()
        publish()
        persist(force = true)
    }

    override fun next() { scope.launch { skipForward(LeaveKind.SKIPPED) } }

    override fun previous() { scope.launch {
        val pos = engine.state.value.positionMs
        if (pos > PREVIOUS_RESTART_THRESHOLD_MS || queue.peekPrevious() == null || engineId != queue.current?.videoId) {
            if (engineId == queue.current?.videoId) engine.seekTo(0) else restoredPositionMs = 0
            wantPlay = true
            if (engine.state.value.status == EngineStatus.PAUSED) engine.resume()
            publish()
        } else {
            val fade = manualFadeMs()
            leave(LeaveKind.SILENT)
            if (queue.stepBack()) { wantPlay = true; startCurrent(0, fade) }
        }
    } }

    override fun seekTo(positionMs: Long) { scope.launch {
        val p = positionMs.coerceAtLeast(0)
        if (engineId == queue.current?.videoId) engine.seekTo(p) else restoredPositionMs = p
        publish()
    } }

    override fun skipToIndex(index: Int) { scope.launch { skipTo(index) } }

    private fun skipTo(index: Int) {
        if (index !in queue.tracks.indices) return
        val fade = manualFadeMs()
        leave(LeaveKind.SKIPPED)
        if (queue.moveTo(index)) { wantPlay = true; error = null; startCurrent(0, fade) }
    }

    override fun playNext(track: Track) { scope.launch {
        if (queue.isEmpty) { replaceQueue(listOf(track), 0, QueueSource.Other, null, false); startCurrent(0); return@launch }
        queue.insertNext(track)
        rearmNext(); publish(); persist()
    } }

    override fun addToQueue(tracks: List<Track>) { scope.launch {
        if (tracks.isEmpty()) return@launch
        if (queue.isEmpty) { replaceQueue(tracks, 0, QueueSource.Other, null, false); startCurrent(0); return@launch }
        queue.append(tracks)
        rearmNext(); publish(); persist()
    } }

    override fun removeFromQueue(index: Int) { scope.launch { remove(index) } }

    private fun remove(index: Int) {
        if (index !in queue.tracks.indices) return
        val wasCurrent = index == queue.currentIndex
        if (wasCurrent) leave(LeaveKind.SILENT)
        queue.remove(index)
        if (queue.isEmpty) { stopAll(); return }
        if (wasCurrent) startCurrent(0) else { rearmNext(); publish() }
        persist()
        if (isWave()) feeder.refill()
    }

    override fun moveInQueue(from: Int, to: Int) { scope.launch { move(from, to) } }

    private fun move(from: Int, to: Int) { queue.move(from, to); rearmNext(); publish(); persist() }

    override fun setRepeat(mode: RepeatMode) { scope.launch {
        queue.repeat = if (isWave() && mode == RepeatMode.ALL) RepeatMode.OFF else mode // в волне очередь бесконечна
        rearmNext(); publish(); persist()
    } }

    override fun setShuffle(enabled: Boolean) { scope.launch {
        if (isWave()) return@launch // порядок волны определяет движок
        queue.setShuffleEnabled(enabled)
        rearmNext(); publish(); persist()
    } }

    override fun skipDisliked(videoId: String) { scope.launch {
        if (queue.current?.videoId == videoId) skipForward(LeaveKind.SILENT, instant = true)
    } }

    // ───────────── Только desktop ─────────────

    fun setVolume(v: Float) {
        val volume = v.coerceIn(0f, 1f)
        _volume.value = volume
        engine.setVolume(volume)
        runCatching { onVolumeChanged(volume) }
    }

    fun refreshOutputs() { scope.launch { refreshOutput(); publish() } }

    /** Дождаться, пока выполнятся уже отданные команды и [state] их отразит (управление из Minecraft). */
    suspend fun settle() { scope.launch {}.join() }

    /**
     * Правка очереди по номеру извне (управление из Minecraft). Сверка и действие — одним шагом в потоке плеера:
     * интерфейс, волна или автопереход не сдвинут номера между ними. false — по номеру уже не тот трек.
     */
    suspend fun editQueue(index: Int, videoId: String?, edit: QueueEdit): Boolean = scope.async {
        val tracks = queue.tracks
        if (index !in tracks.indices || (videoId != null && tracks[index].videoId != videoId)) return@async false
        when (edit) {
            QueueEdit.Skip -> skipTo(index)
            QueueEdit.Remove -> remove(index)
            is QueueEdit.Move -> { if (edit.to !in tracks.indices) return@async false; move(index, edit.to) }
        }
        true
    }.await()

    // ───────────── Очередь и запуск ─────────────

    private fun isWave() = source is QueueSource.Wave

    private fun replaceQueue(tracks: List<Track>, start: Int, src: QueueSource, wave: WaveSettings?, keepFeeder: Boolean) {
        leave(LeaveKind.SKIPPED)
        if (!keepFeeder) feeder.stop()
        waveStartJob?.cancel()
        source = src
        waveSettings = wave
        queue.replace(tracks, start)
        if (src is QueueSource.Wave && queue.repeat == RepeatMode.ALL) queue.repeat = RepeatMode.OFF
        wantPlay = true
        error = null
        consecutiveErrors = 0
        retriedFor = null
    }

    private fun appendTracks(more: List<Track>) {
        scope.launch {
            val allowed = if (isWave()) runCatching { waveEngine.filterAllowed(more) }.getOrDefault(more) else more
            if (allowed.isEmpty()) return@launch
            queue.append(allowed)
            // волна бесконечна: прошлое держим в разумных пределах
            if (isWave()) queue.trimHistory(WAVE_HISTORY)
            rearmNext(); publish(); persist()
        }
    }

    private fun leave(kind: LeaveKind) {
        val e = engine.state.value
        val onCurrent = engineId == queue.current?.videoId
        tracker.left(kind, if (onCurrent) e.positionMs else 0, if (onCurrent) (e.durationMs ?: 0) else 0)
    }

    private fun stopAll() {
        startJob?.cancel(); nextJob?.cancel(); recoverJob?.cancel(); failJob?.cancel(); startGen++
        engine.stop()
        engineId = null; armedNextId = null; endedAwaitingNext = null; wantPlay = false; loading = false; currentStarted = false
        source = null
        feeder.stop()
        snapshots?.clear()
        publish()
    }

    /** Запустить текущий трек очереди с [startMs]. */
    private fun startCurrent(startMs: Long, fadeMs: Int = 0, retry: Boolean = false) {
        val chosen = queue.current ?: return
        startJob?.cancel(); nextJob?.cancel(); recoverJob?.cancel(); failJob?.cancel()
        startGen++
        if (!retry) { attemptsFor = null; attempts = 0 }
        armedNextId = null
        loadingSince = System.nanoTime()
        lastPositionMs = startMs
        lastProgressAt = System.nanoTime(); lastProgressPos = -1
        currentStarted = false
        loading = true
        streamTech = null
        restoredPositionMs = startMs
        if (!retry || tracker.currentTrack?.videoId != chosen.videoId) tracker.trackSelected(chosen, source)
        missingArtists?.check(chosen)
        likeResolver?.ensure(chosen.videoId)
        publish()
        // клип из выпуска: ждём песню, и прежний трек не должен всё это время играть как ни в чём не бывало
        var fade = fadeMs
        if (!retry && startMs == 0L && chosen.isVideo && chosen.album != null && chosen.videoId != engineId && engineId != null) {
            engine.stop()
            engineId = null
            fade = 0
        }
        val clickAt = System.nanoTime()
        startTrace = StartTrace(chosen.videoId, clickAt)
        startJob = scope.launch {
            var t = chosen
            try {
                // повтор и продолжение с места не подменяем: позиция относится к тому, что играло
                val song = if (retry || startMs > 0) t else asSong(t)
                if (song.videoId != t.videoId) { t = song; startTrace = StartTrace(t.videoId, clickAt) }
                val et = buildEngineTrack(t)
                startTrace?.takeIf { it.id == t.videoId }?.resolvedAt = System.nanoTime()
                t = withRealDuration(t, et.durationMs)
                loading = false
                engineId = t.videoId
                engine.play(et, startMs, fade)
                if (!wantPlay) engine.pause()
                publish()
                armNext()
                if (isWave()) feeder.refill()
                persist(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                loading = false
                log("не удалось подготовить поток: ${e.javaClass.simpleName}: ${e.message?.take(200)}")
                onTrackFailed(t, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun buildEngineTrack(t: Track): EngineTrack = withContext(Dispatchers.IO) {
        val quality = StreamQualityPolicy.pick(settings.settings.value, network.isWifi.value)
        val id = t.videoId
        val info = try {
            resolver.resolve(id, quality)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            throw IOException(e.message ?: "Не удалось получить поток", e)
        }
        val refresher = RangeSourceRefresher {
            resolver.invalidate(id)
            val fresh = try { runBlocking { resolver.resolve(id, quality) } } catch (e: Exception) { throw IOException(e.message, e) }
            log("обновление ссылки: itag ${info.itag}→${fresh.itag}, клиент ${info.client}→${fresh.client}, оставалось ${(info.expiresAtMs - System.currentTimeMillis()) / 1000} с")
            if (fresh.itag != info.itag) {
                // другой формат = другой файл: этот поток продолжить нельзя, контроллер откроет трек заново с той же позиции
                streamChanged.add(id)
                throw StreamChangedException("После обновления ссылки сменился itag (${info.itag}→${fresh.itag})")
            }
            RangeSource(fresh.url, fresh.requestHeaders, fresh.contentLength, fresh.chunkSize, fresh.expiresAtMs)
        }
        val gain = info.loudnessDb?.let { minOf(0f, -it) } ?: 0f // YouTube только приглушает громкие треки
        // длина потока расходится с метаданными (клип вместо песни) — верим потоку
        val duration = if (differentDuration(t.durationMs, info.durationMs)) info.durationMs else t.durationMs ?: info.durationMs
        EngineTrack(id = id, durationMs = duration, gainDb = gain) { RangeTrackBytes(http, info, refresher) }
    }

    /** Клип из альбома заменяется песней во всей очереди. Играющий сейчас трек не трогаем. */
    private suspend fun asSong(t: Track): Track {
        if (t.videoId == engineId) return t
        val song = songs(t)
        if (song.videoId == t.videoId || t.videoId == engineId) return t
        queue.update(t.videoId) { song }
        if (tracker.currentTrack?.videoId == t.videoId) {
            tracker.trackSelected(song, source)
            missingArtists?.check(song)
            likeResolver?.ensure(song.videoId)
        }
        publish()
        return song
    }

    /** Поток оказался другой длины, чем в метаданных: дальше очередь, статистика и текст идут с настоящей. */
    private fun withRealDuration(t: Track, realMs: Long?): Track {
        val promised = t.durationMs
        if (promised == null || realMs == null || !differentDuration(promised, realMs)) return t
        log("длина «${t.videoId}»: в метаданных ${promised / 1000} с, у потока ${realMs / 1000} с")
        CorrectedDurations.note(t.videoId, promised) // до публикации: по этой пометке переспрашивается текст
        queue.update(t.videoId) { it.copy(durationMs = realMs) }
        // у трека в очереди за это время мог найтись артист
        val fixed = (queue.current?.takeIf { it.videoId == t.videoId } ?: t).copy(durationMs = realMs)
        tracker.update(fixed)
        return fixed
    }

    /** Подготовить движку следующий трек (после текущего в порядке воспроизведения). */
    private fun armNext() {
        nextJob?.cancel()
        val cur = queue.current ?: return
        prefetchAhead()
        if (sleepTimer.state.value == SleepTimerState.EndOfTrack) { armedNextId = null; return } // после этого трека надо остановиться
        val next = queue.peekNext(auto = true)
        if (next == null) {
            armedNextId = null
            if (isWave()) feeder.refill()
            return
        }
        nextJob = scope.launch {
            try {
                var upcoming = if (next.videoId == cur.videoId) next else asSong(next)
                val et = buildEngineTrack(upcoming)
                if (queue.current?.videoId != cur.videoId) return@launch // за время загрузки трек сменился
                upcoming = withRealDuration(upcoming, et.durationMs)
                armedNextId = upcoming.videoId
                engine.setNext(et, crossfadeMs(cur, upcoming).toInt())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                armedNextId = null
                engine.setNext(null)
                log("следующий трек не готов (${e.javaClass.simpleName}): переход выполнит контроллер")
            }
        }
    }

    /** Заранее получить ссылки на потоки ближайших треков очереди (кроме подготавливаемого движку), чтобы переход был мгновенным. */
    private fun prefetchAhead() {
        if (tuning.prefetchAhead <= 0) return
        // ближайший (next) готовится движку отдельно и уже резолвится; здесь — те, что идут за ним
        val later = queue.upcoming(tuning.prefetchAhead + 1).drop(1).distinctBy { it.videoId }
        if (later.isEmpty()) return
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val quality = StreamQualityPolicy.pick(settings.settings.value, network.isWifi.value)
            for (t in later) {
                try {
                    val id = (if (t.videoId == queue.current?.videoId) t else asSong(t)).videoId
                    withContext(Dispatchers.IO) { resolver.prefetch(id, quality) }
                } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }
    }

    /** Подсказка от интерфейса (наведение/нажатие на трек): получить ссылку на поток до самого клика. */
    fun prepare(videoId: String) {
        scope.launch(Dispatchers.IO) {
            val quality = StreamQualityPolicy.pick(settings.settings.value, network.isWifi.value)
            try { resolver.prefetch(videoId, quality) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }

    /** Длительность кроссфейда для ручной смены трека (по настройкам; 0 — без него: пауза, буферизация, короткий остаток). */
    private fun manualFadeMs(): Int {
        val sec = settings.settings.value.crossfadeSeconds
        val e = engine.state.value
        if (sec <= 0 || !wantPlay || loading || engineId == null || engineId != queue.current?.videoId) return 0
        if (e.trackId != engineId || e.status != EngineStatus.PLAYING) return 0
        val remaining = e.durationMs?.takeIf { it > 0 }?.let { it - e.positionMs } ?: Long.MAX_VALUE
        val fade = minOf(sec * 1000L, MANUAL_MAX_FADE_MS, remaining)
        return if (fade >= CrossfadePlanner.MIN_FADE_MS) fade.toInt() else 0
    }

    private fun rearmNext() {
        if (engineId == null || queue.isEmpty) return
        nextJob?.cancel()
        armedNextId = null
        engine.setNext(null)
        armNext()
    }

    private fun crossfadeMs(cur: Track, next: Track): Long {
        val s = settings.settings.value
        if (CrossfadePlanner.blocksSameAlbum(cur, next, s.crossfadeSkipSameAlbum)) return 0
        if (queue.repeat == RepeatMode.ONE && cur.videoId == next.videoId) return 0
        val dur = engine.state.value.durationMs ?: cur.durationMs ?: 0L
        return CrossfadePlanner.fadeMs(s.crossfadeSeconds, dur, next.durationMs)
    }

    private suspend fun skipForward(kind: LeaveKind, instant: Boolean = false) {
        if (queue.isEmpty) return
        if (queue.nextIndex(auto = false) == null) {
            if (isWave()) {
                val ok = try { feeder.ensureNext() } catch (e: CancellationException) { throw e } catch (e: Throwable) { false }
                if (!ok || queue.nextIndex(false) == null) return
            } else return
        }
        val fade = if (instant) 0 else manualFadeMs()
        leave(kind)
        if (instant) engine.stop()
        if (queue.advance(auto = false)) {
            wantPlay = true; error = null
            startCurrent(0, fade)
            if (isWave()) { queue.trimHistory(WAVE_HISTORY); feeder.refill() }
        }
    }

    // ───────────── События движка ─────────────

    private fun onEngineState() {
        val e = engine.state.value
        if (e.trackId != null && e.trackId == queue.current?.videoId) {
            // длину из самого файла декодер узнаёт уже после старта
            queue.current?.let { withRealDuration(it, e.durationMs) }
            val tech = StreamTech(e.codec, e.bitrateKbps, e.sampleRateHz)
            if (e.codec != null || e.bitrateKbps != null) streamTech = tech
            when (e.status) {
                EngineStatus.PLAYING -> if (wantPlay) tracker.playing()
                EngineStatus.PAUSED, EngineStatus.BUFFERING -> tracker.paused()
                else -> {}
            }
            tracker.progress(e.positionMs)
            if (e.status == EngineStatus.PLAYING || e.status == EngineStatus.BUFFERING || e.status == EngineStatus.PAUSED) {
                if (e.positionMs != lastProgressPos || e.status == EngineStatus.PAUSED) { lastProgressPos = e.positionMs; lastProgressAt = System.nanoTime() }
                if (e.status != EngineStatus.BUFFERING || e.positionMs > 0) lastPositionMs = e.positionMs
            }
        }
        // позиция идёт ~25 раз в секунду, а интерфейсу хватает ~4: остальное публикуем сразу, когда меняется что-то кроме позиции
        val sig = Objects.hash(e.trackId, e.status, e.durationMs, e.codec, e.bitrateKbps, e.error, e.outputError)
        val nowMs = System.currentTimeMillis()
        val posJump = Math.abs(e.positionMs - lastPublishedPos) > 1_500 && e.status != EngineStatus.PLAYING
        if (sig != lastEngineSig || posJump || nowMs - lastPublishAt >= tuning.publishMs) {
            lastEngineSig = sig; lastPublishAt = nowMs; lastPublishedPos = e.positionMs
            publish()
        } else if (!trailingPublish) {
            // последнее значение позиции не должно потеряться, если новых обновлений движка не будет
            trailingPublish = true
            scope.launch { delay(tuning.publishMs); trailingPublish = false; lastPublishAt = System.currentTimeMillis(); publish() }
        }
        persist()
    }

    private var trailingPublish = false
    private var lastEngineSig = 0
    private var lastPublishAt = 0L
    private var lastPublishedPos = 0L

    private fun onEngineEvent(ev: EngineEvent) {
        when (ev) {
            is EngineEvent.Started -> onStarted(ev.trackId)
            is EngineEvent.Ended -> onEnded(ev.trackId)
            is EngineEvent.Failed -> {
                val t = queue.current
                log("ошибка воспроизведения: ${ev.message}")
                engine.state.value.let { st -> if (st.trackId == ev.trackId && st.positionMs > 0) lastPositionMs = st.positionMs }
                if (t != null && (t.videoId == ev.trackId)) {
                    if (streamChanged.remove(t.videoId) && attempts < MAX_RETRIES + 2) reopenSamePosition(t, "сменился формат потока")
                    else onTrackFailed(t, ev.message)
                }
                else if (ev.trackId == armedNextId) {
                    armedNextId = null; engine.setNext(null)
                    val ended = endedAwaitingNext
                    if (ended != null && queue.current?.videoId == ended) {
                        // текущий уже доигран, а подготовленный следующий не открылся: переходим сразу, без ожидания сторожа
                        endedAwaitingNext = null
                        log("подготовленный следующий трек не открылся (${ev.message.take(80)}): перехожу к нему сразу")
                        advanceAfterEnd(queue.current!!)
                    }
                }
            }
        }
    }

    private class StartTrace(val id: String, val clickAt: Long, var resolvedAt: Long = 0)
    private var startTrace: StartTrace? = null

    private fun onStarted(id: String) {
        startTrace?.takeIf { it.id == id }?.let {
            val now = System.nanoTime()
            if (it.resolvedAt > 0) log("старт трека: поток получен за ${(it.resolvedAt - it.clickAt) / 1_000_000} мс, звук пошёл через ${(now - it.resolvedAt) / 1_000_000} мс, всего ${(now - it.clickAt) / 1_000_000} мс")
            startTrace = null
        }
        val cur = queue.current ?: return
        if (!currentStarted && id == cur.videoId) {
            currentStarted = true
            consecutiveErrors = 0
            tracker.playing()
            publish()
            return
        }
        // автоматический переход: движок сам начал играть заранее подготовленный трек
        if (currentStarted && id == armedNextId) {
            endedAwaitingNext = null
            leave(LeaveKind.ENDED)
            if (!queue.advance(auto = true)) return
            val now = queue.current ?: return
            engineId = now.videoId
            armedNextId = null
            retriedFor = null
            tracker.trackSelected(now, source)
            missingArtists?.check(now)
            tracker.playing()
            likeResolver?.ensure(now.videoId)
            if (sleepTimer.onTrackEnded()) pauseNow()
            if (isWave()) { queue.trimHistory(WAVE_HISTORY); feeder.refill() }
            publish(); armNext(); persist(force = true)
        }
    }

    private fun onEnded(id: String) {
        val cur = queue.current ?: return
        if (id != cur.videoId) return
        if (armedNextId != null) {
            // переход подготовлен: дальше по событию Started; если движок его так и не начал — переходим сами
            val armed = armedNextId
            endedAwaitingNext = cur.videoId
            scope.launch {
                delay(tuning.stallMs.coerceAtMost(4_000L))
                if (queue.current?.videoId == cur.videoId && armedNextId == armed && engine.state.value.trackId != armed) {
                    endedAwaitingNext = null
                    log("подготовленный следующий трек не начал играть: перехожу вручную")
                    armedNextId = null
                    advanceAfterEnd(cur)
                }
            }
            return
        }
        // следующий не был подготовлен (ошибка загрузки, пустая волна, конец очереди)
        advanceAfterEnd(cur)
    }

    private fun advanceAfterEnd(cur: Track) {
        scope.launch {
            val hasNext = queue.nextIndex(auto = true) != null ||
                (isWave() && runCatching { feeder.ensureNext() }.getOrDefault(false) && queue.nextIndex(true) != null)
            leave(LeaveKind.ENDED)
            if (sleepTimer.onTrackEnded()) {
                // «до конца трека»: переходим к следующему на паузе
                if (hasNext && queue.advance(auto = true)) { engineId = null; restoredPositionMs = 0; engine.stop() }
                wantPlay = false; tracker.paused(); publish(); persist(force = true)
            } else if (hasNext && queue.advance(auto = true)) { startCurrent(0) }
            else { wantPlay = false; tracker.paused(); publish(); persist(force = true) }
        }
    }

    /** Открыть тот же трек заново с последней известной позиции (после сбоя потока). */
    private fun reopenSamePosition(t: Track, why: String) {
        if (attemptsFor != t.videoId) { attemptsFor = t.videoId; attempts = 0 }
        attempts++
        resolver.invalidate(t.videoId)
        val pos = lastPositionMs
        log("повторное открытие трека с позиции ${pos / 1000} с ($why), попытка $attempts")
        engine.stop(); engineId = null
        startCurrent(pos, retry = true)
    }

    /**
     * Лестница восстановления: 1–2) тот же трек с той же позиции по свежей ссылке (резолвер уводит «виноватый» клиент
     * в конец цепочки и берёт другой); 3) ошибка и переход к следующему; нет следующего или подряд три ошибки — остановка с сообщением.
     */
    private fun onTrackFailed(t: Track, message: String) {
        // Сначала выясняем, не сеть ли виновата (после сна ПК и обрыва связи монитор сети узнаёт об этом с запозданием):
        // сетевой сбой — не причина пропускать треки, ждём возвращения сети и продолжаем с того же места.
        val gen = startGen
        val pos = if (engineId == t.videoId || lastPositionMs > 0) lastPositionMs else 0L
        failJob?.cancel()
        failJob = scope.launch {
            val online = network.isOnline.value && runCatching { withTimeoutOrNull(3_500) { connectivityProbe() } ?: false }.getOrDefault(false)
            if (gen != startGen || queue.current?.videoId != t.videoId) return@launch
            if (online) failLadder(t, message) else waitForNetwork(t, pos, message)
        }
    }

    /** Нет сети: пауза на месте без счётчиков ошибок; как только сеть появилась, трек открывается с сохранённой позиции. */
    private fun waitForNetwork(t: Track, pos: Long, message: String) {
        log("нет сети (${message.take(80)}): жду подключения, продолжу с позиции ${pos / 1000} с")
        engine.stop(); engineId = null
        loading = false; currentStarted = false
        error = "Нет сети: продолжу, когда она появится"
        lastProgressAt = System.nanoTime()
        publish()
        recoverJob?.cancel()
        val gen = startGen
        recoverJob = scope.launch {
            while (isActive && gen == startGen && wantPlay) {
                delay(tuning.netProbeMs)
                val ok = runCatching { withTimeoutOrNull(3_500) { connectivityProbe() } ?: false }.getOrDefault(false)
                if (ok) {
                    log("сеть вернулась, продолжаю с позиции ${pos / 1000} с")
                    error = null
                    if (queue.current?.videoId == t.videoId) startCurrent(pos, retry = true)
                    return@launch
                }
            }
        }
    }

    private fun failLadder(t: Track, message: String) {
        val tag = if (!network.isOnline.value) "Нет сети" else "Не удалось воспроизвести"
        if (attemptsFor != t.videoId) { attemptsFor = t.videoId; attempts = 0 }
        if (attempts < MAX_RETRIES) {
            attempts++
            resolver.invalidate(t.videoId)
            val pos = if (engineId == t.videoId || lastPositionMs > 0) lastPositionMs else 0L
            log("повтор трека со свежей ссылкой с позиции ${pos / 1000} с, попытка $attempts (${message.take(120)})")
            engine.stop(); engineId = null
            recoverJob?.cancel()
            recoverJob = scope.launch {
                if (attempts > 1) delay(tuning.retryDelayMs)
                startCurrent(pos, retry = true)
            }
            return
        }
        attemptsFor = null; attempts = 0
        consecutiveErrors++
        leave(LeaveKind.SILENT)
        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS || queue.nextIndex(auto = false) == null) {
            error = "$tag: «${t.title}»"
            wantPlay = false
            loading = false
            engine.stop(); engineId = null
            publish()
            return
        }
        error = "$tag: «${t.title}», пропускаю"
        queue.advance(auto = false)
        startCurrent(0)
    }

    /** Раз в секунду: ничто не должно «висеть» — зависшая загрузка или буферизация превращаются в повтор, затем в ошибку со скипом. */
    private fun watchdog() {
        val cur = queue.current ?: return
        val now = System.nanoTime()
        if (loading) {
            if ((now - loadingSince) / 1_000_000 > tuning.resolveStallMs) {
                log("получение потока зависло, прерываю")
                startJob?.cancel(); loading = false
                onTrackFailed(cur, "таймаут получения потока")
            }
            return
        }
        if (!wantPlay || engineId != cur.videoId) return
        val e = engine.state.value
        if (e.outputError != null) { lastProgressAt = now; return } // нет устройства вывода: это не поломка трека
        if (!network.isOnline.value) { lastProgressAt = now; return } // без сети ждём её возвращения, а не перебираем треки
        val stalled = when (e.status) {
            EngineStatus.BUFFERING, EngineStatus.PLAYING -> (now - lastProgressAt) / 1_000_000 > tuning.stallMs
            EngineStatus.ERROR -> (now - lastProgressAt) / 1_000_000 > tuning.stallMs / 3
            else -> false
        }
        if (stalled) {
            lastProgressAt = now
            log("воспроизведение зависло (${e.status}), восстанавливаю")
            onTrackFailed(cur, "поток завис")
        }
    }

    private fun onBusEvent(e: PlaybackEvent) {
        if (e is PlaybackEvent.Disliked) removeDisliked(e.track.videoId)
    }

    private fun onLikeStatuses(prev: Map<String, LikeStatus>, cur: Map<String, LikeStatus>) {
        for ((id, st) in cur) if (st == LikeStatus.DISLIKE && prev[id] != LikeStatus.DISLIKE) removeDisliked(id)
        publish()
    }

    /** Дизлайк: текущий трек пропускается сразу, все его вхождения в очереди удаляются. */
    private fun removeDisliked(videoId: String) {
        scope.launch {
            if (queue.isEmpty || queue.indicesOf(videoId).isEmpty()) return@launch
            if (queue.current?.videoId == videoId) {
                val hasNext = queue.nextIndex(auto = false) != null || (isWave() && runCatching { feeder.ensureNext() }.getOrDefault(false))
                if (hasNext) skipForward(LeaveKind.SILENT, instant = true)
                else { leave(LeaveKind.SILENT); engine.stop(); engineId = null; wantPlay = false }
            }
            var changed = false
            while (true) {
                val i = queue.indicesOf(videoId).firstOrNull() ?: break
                queue.remove(i); changed = true
            }
            if (queue.isEmpty) { stopAll(); return@launch }
            if (changed) { rearmNext(); publish(); persist(force = true); if (isWave()) feeder.refill() }
        }
    }

    private fun onSleepState(prev: SleepTimerState?, now: SleepTimerState) {
        val wasEnd = prev == SleepTimerState.EndOfTrack
        val isEnd = now == SleepTimerState.EndOfTrack
        if (isEnd && !wasEnd) { nextJob?.cancel(); armedNextId = null; if (engineId != null) engine.setNext(null) }
        else if (wasEnd && !isEnd && now == SleepTimerState.Off && wantPlay) rearmNext()
    }

    // ───────────── Публикация и сохранение ─────────────

    private fun refreshOutput() {
        audioOutput = runCatching { engine.outputs().firstOrNull { it.isDefault }?.let { AudioOutput(it.name) } }.getOrNull()
    }

    private fun publish() {
        val e = engine.state.value
        val cur = queue.current
        val onCurrent = cur != null && engineId == cur.videoId && e.trackId == cur.videoId
        val status = if (onCurrent) e.status else EngineStatus.IDLE
        val playing = wantPlay && (loading || status == EngineStatus.PLAYING || status == EngineStatus.BUFFERING)
        _state.value = PlayerState(
            current = cur?.let { c -> likes?.resolve(c)?.let { c.copy(likeStatus = it) } ?: c },
            isPlaying = playing,
            isBuffering = loading || (onCurrent && status == EngineStatus.BUFFERING),
            positionMs = if (onCurrent) e.positionMs else restoredPositionMs,
            bufferedMs = if (onCurrent) maxOf(e.bufferedMs, e.positionMs) else 0,
            durationMs = (if (onCurrent) e.durationMs else null) ?: cur?.durationMs ?: 0,
            queue = queue.tracks,
            currentIndex = queue.currentIndex,
            repeat = queue.repeat,
            shuffle = queue.shuffle,
            source = source,
            isOffline = false,
            error = error ?: e.outputError?.let { "Нет устройства вывода звука" } ?: (if (onCurrent && status == EngineStatus.ERROR) e.error else null),
            streamTech = streamTech,
            audioOutput = audioOutput,
        )
    }

    private fun persist(force: Boolean = false) {
        val store = snapshots ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistAt < PERSIST_EVERY_MS) return
        if (queue.isEmpty) return
        lastPersistAt = now
        val pos = if (engineId == queue.current?.videoId) engine.state.value.positionMs else restoredPositionMs
        val snap = QueueSnapshot.of(queue.tracks, queue.currentIndex, pos, queue.shuffle, queue.repeat, source, waveSettings)
        scope.launch(Dispatchers.IO) { runCatching { store.save(snap) } }
    }

    private suspend fun restore() {
        val snap = withContext(Dispatchers.IO) { snapshots?.load() } ?: return
        val tracks = snap.toTracks()
        if (tracks.isEmpty() || queue.current != null) return
        val src = snap.toSource()
        source = src
        waveSettings = if (src is QueueSource.Wave) snap.toWaveSettings() else null
        queue.setShuffleEnabled(snap.shuffle && src !is QueueSource.Wave)
        queue.repeat = snap.toRepeat()
        queue.replace(tracks, snap.index)
        restoredPositionMs = snap.positionMs
        if (src is QueueSource.Wave) { feeder.resume(src.seed, snap.toWaveSettings()); feeder.refill() }
        wantPlay = false
        publish()
    }

    override fun close() {
        runCatching { tracker.interrupted(engine.state.value.positionMs, engine.state.value.durationMs ?: 0) }
        // сохранение очереди при выходе — синхронно (фоновая запись не успела бы до отмены scope)
        val store = snapshots
        if (store != null && !queue.isEmpty) runCatching {
            val pos = if (engineId == queue.current?.videoId) engine.state.value.positionMs else restoredPositionMs
            store.save(QueueSnapshot.of(queue.tracks, queue.currentIndex, pos, queue.shuffle, queue.repeat, source, waveSettings))
        }
        scope.coroutineContext[Job]?.cancel()
    }

    private companion object {
        const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
        const val MAX_CONSECUTIVE_ERRORS = 3
        const val WAVE_HISTORY = 20
        const val PERSIST_EVERY_MS = 10_000L
        const val MAX_RETRIES = 2
        const val MANUAL_MAX_FADE_MS = 2_500L
    }
}

/** Есть ли сеть: TCP до music.youtube.com:443 (как у монитора сети, но на каждый вызов). */
private fun tcpProbe(): Boolean = runCatching {
    java.net.Socket().use { it.connect(java.net.InetSocketAddress("music.youtube.com", 443), 3_000) }
}.isSuccess
