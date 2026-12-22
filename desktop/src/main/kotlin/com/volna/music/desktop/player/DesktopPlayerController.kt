package com.volna.music.desktop.player

import com.volna.music.data.likes.LikeStatusResolver
import com.volna.music.desktop.audio.AudioEngine
import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.desktop.audio.EngineTrack
import com.volna.music.desktop.log.AppLog
import com.volna.music.domain.AudioOutput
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
import com.volna.music.domain.model.Track
import com.volna.music.data.stats.ListenSink
import com.volna.music.player.CrossfadePlanner
import com.volna.music.player.LeaveKind
import com.volna.music.player.PlaybackTracker
import com.volna.music.player.QueueSnapshot
import com.volna.music.player.QueueSnapshotStore
import com.volna.music.player.SleepTimer
import com.volna.music.player.StreamQualityPolicy
import com.volna.music.player.WaveFeeder
import com.volna.music.player.WaveQueue
import com.volna.music.player.source.RangeSourceRefresher
import com.volna.music.player.source.RangeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException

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
) : PlayerController, AutoCloseable {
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
    private var retriedFor: String? = null
    private var restoredPositionMs = 0L
    private var streamTech: StreamTech? = null
    private var audioOutput: AudioOutput? = null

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
        error = null
        val e = engine.state.value
        when {
            engineId != queue.current?.videoId -> { wantPlay = true; startCurrent(restoredPositionMs) }
            wantPlay && e.status != EngineStatus.ENDED -> pauseNow()
            e.status == EngineStatus.ENDED || e.status == EngineStatus.IDLE -> { wantPlay = true; startCurrent(0) }
            else -> { wantPlay = true; engine.resume(); publish() }
        }
    } }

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
            leave(LeaveKind.SILENT)
            if (queue.stepBack()) { wantPlay = true; startCurrent(0) }
        }
    } }

    override fun seekTo(positionMs: Long) { scope.launch {
        val p = positionMs.coerceAtLeast(0)
        if (engineId == queue.current?.videoId) engine.seekTo(p) else restoredPositionMs = p
        publish()
    } }

    override fun skipToIndex(index: Int) { scope.launch {
        if (index !in queue.tracks.indices) return@launch
        leave(LeaveKind.SKIPPED)
        if (queue.moveTo(index)) { wantPlay = true; error = null; startCurrent(0) }
    } }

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

    override fun removeFromQueue(index: Int) { scope.launch {
        if (index !in queue.tracks.indices) return@launch
        val wasCurrent = index == queue.currentIndex
        if (wasCurrent) leave(LeaveKind.SILENT)
        queue.remove(index)
        if (queue.isEmpty) { stopAll(); return@launch }
        if (wasCurrent) startCurrent(0) else { rearmNext(); publish() }
        persist()
        if (isWave()) feeder.refill()
    } }

    override fun moveInQueue(from: Int, to: Int) { scope.launch { queue.move(from, to); rearmNext(); publish(); persist() } }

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
    }

    fun refreshOutputs() { scope.launch { refreshOutput(); publish() } }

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
        startJob?.cancel(); nextJob?.cancel()
        engine.stop()
        engineId = null; armedNextId = null; wantPlay = false; loading = false; currentStarted = false
        source = null
        feeder.stop()
        snapshots?.clear()
        publish()
    }

    /** Запустить текущий трек очереди с [startMs]. */
    private fun startCurrent(startMs: Long) {
        val t = queue.current ?: return
        startJob?.cancel(); nextJob?.cancel()
        armedNextId = null
        currentStarted = false
        loading = true
        streamTech = null
        restoredPositionMs = startMs
        tracker.trackSelected(t, source)
        likeResolver?.ensure(t.videoId)
        publish()
        startJob = scope.launch {
            try {
                val et = buildEngineTrack(t)
                loading = false
                engineId = t.videoId
                engine.play(et, startMs, 0)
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
            if (fresh.itag != info.itag) throw IOException("После обновления ссылки сменился itag")
            RangeSource(fresh.url, fresh.requestHeaders, fresh.contentLength, fresh.chunkSize, fresh.expiresAtMs)
        }
        val gain = info.loudnessDb?.let { minOf(0f, -it) } ?: 0f // YouTube только приглушает громкие треки
        EngineTrack(id = id, durationMs = t.durationMs ?: info.durationMs, gainDb = gain) { RangeTrackBytes(http, info, refresher) }
    }

    /** Подготовить движку следующий трек (после текущего в порядке воспроизведения). */
    private fun armNext() {
        nextJob?.cancel()
        val cur = queue.current ?: return
        val next = queue.peekNext(auto = true)
        if (next == null) {
            armedNextId = null
            if (isWave()) feeder.refill()
            return
        }
        val fadeMs = crossfadeMs(cur, next)
        nextJob = scope.launch {
            try {
                val et = buildEngineTrack(next)
                if (queue.current?.videoId != cur.videoId) return@launch // за время загрузки трек сменился
                armedNextId = next.videoId
                engine.setNext(et, fadeMs.toInt())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                armedNextId = null
                engine.setNext(null)
                log("следующий трек не готов (${e.javaClass.simpleName}): переход выполнит контроллер")
            }
        }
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
        leave(kind)
        if (instant) engine.stop()
        if (queue.advance(auto = false)) {
            wantPlay = true; error = null
            startCurrent(0)
            if (isWave()) { queue.trimHistory(WAVE_HISTORY); feeder.refill() }
        }
    }

    // ───────────── События движка ─────────────

    private fun onEngineState() {
        val e = engine.state.value
        if (e.trackId != null && e.trackId == queue.current?.videoId) {
            val tech = StreamTech(e.codec, e.bitrateKbps, e.sampleRateHz)
            if (e.codec != null || e.bitrateKbps != null) streamTech = tech
            when (e.status) {
                EngineStatus.PLAYING -> if (wantPlay) tracker.playing()
                EngineStatus.PAUSED, EngineStatus.BUFFERING -> tracker.paused()
                else -> {}
            }
            tracker.progress(e.positionMs)
        }
        publish()
        persist()
    }

    private fun onEngineEvent(ev: EngineEvent) {
        when (ev) {
            is EngineEvent.Started -> onStarted(ev.trackId)
            is EngineEvent.Ended -> onEnded(ev.trackId)
            is EngineEvent.Failed -> {
                val t = queue.current
                log("ошибка воспроизведения: ${ev.message}")
                if (t != null && (t.videoId == ev.trackId)) onTrackFailed(t, ev.message)
                else if (ev.trackId == armedNextId) { armedNextId = null; engine.setNext(null) }
            }
        }
    }

    private fun onStarted(id: String) {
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
            leave(LeaveKind.ENDED)
            if (!queue.advance(auto = true)) return
            val now = queue.current ?: return
            engineId = now.videoId
            armedNextId = null
            retriedFor = null
            tracker.trackSelected(now, source)
            tracker.playing()
            likeResolver?.ensure(now.videoId)
            if (sleepTimer.onTrackEnded()) pauseNow()
            if (isWave()) { queue.trimHistory(WAVE_HISTORY); feeder.refill() }
            publish(); armNext(); persist(force = true)
        }
    }

    private fun onEnded(id: String) {
        val cur = queue.current ?: return
        if (id != cur.videoId || armedNextId != null) return // переход подготовлен: дальше по событию Started
        // следующий не был подготовлен (ошибка загрузки, пустая волна, конец очереди)
        scope.launch {
            val hasNext = queue.nextIndex(auto = true) != null ||
                (isWave() && runCatching { feeder.ensureNext() }.getOrDefault(false) && queue.nextIndex(true) != null)
            leave(LeaveKind.ENDED)
            if (hasNext && !sleepTimer.onTrackEnded() && queue.advance(auto = true)) { startCurrent(0) }
            else { wantPlay = false; tracker.paused(); publish(); persist(force = true) }
        }
    }

    private fun onTrackFailed(t: Track, message: String) {
        val tag = if (!network.isOnline.value) "Нет сети" else "Не удалось воспроизвести"
        // одна повторная попытка с новой ссылкой
        if (retriedFor != t.videoId) {
            retriedFor = t.videoId
            resolver.invalidate(t.videoId)
            val pos = if (engineId == t.videoId) engine.state.value.positionMs else 0
            log("повтор трека со свежей ссылкой")
            startCurrent(pos)
            return
        }
        consecutiveErrors++
        leave(LeaveKind.SILENT)
        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS || queue.nextIndex(auto = false) == null) {
            error = "$tag: «${t.title}»"
            wantPlay = false
            engine.stop(); engineId = null
            publish()
            return
        }
        error = "$tag: «${t.title}», пропускаю"
        queue.advance(auto = false)
        startCurrent(0)
    }

    private fun onBusEvent(e: PlaybackEvent) {
        if (e is PlaybackEvent.Disliked && isWave()) {
            queue.dropUpcoming { it.videoId == e.track.videoId }
            rearmNext(); publish()
        }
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
            current = cur,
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
            error = error ?: (if (onCurrent && status == EngineStatus.ERROR) e.error else null),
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
        if (src is QueueSource.Wave) feeder.resume(src.seed, snap.toWaveSettings())
        wantPlay = false
        publish()
    }

    override fun close() {
        runCatching { tracker.interrupted(engine.state.value.positionMs, engine.state.value.durationMs ?: 0) }
        persist(force = true)
        scope.coroutineContext[Job]?.cancel()
    }

    private companion object {
        const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
        const val MAX_CONSECUTIVE_ERRORS = 3
        const val WAVE_HISTORY = 20
        const val PERSIST_EVERY_MS = 10_000L
    }
}
