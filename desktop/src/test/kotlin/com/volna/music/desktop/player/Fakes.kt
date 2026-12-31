package com.volna.music.desktop.player

import com.volna.music.desktop.audio.AudioEngine
import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.audio.EngineState
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.desktop.audio.EngineTrack
import com.volna.music.desktop.audio.Levels
import com.volna.music.desktop.audio.OutputDevice
import com.volna.music.domain.AppSettings
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.WaveState
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

class PlayCall(val id: String, val startMs: Long, val crossfadeMs: Int, val track: EngineTrack)

/** Движок-пустышка: записывает вызовы, состоянием и событиями управляет тест. */
class FakeEngine(var autoStart: Boolean = true) : AudioEngine {
    private val _state = MutableStateFlow(EngineState())
    override val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<EngineEvent> = _events.asSharedFlow()
    override val levels: StateFlow<Levels> = MutableStateFlow(Levels(0f, 0f, 0f))

    val plays = CopyOnWriteArrayList<PlayCall>()
    val nexts = CopyOnWriteArrayList<String?>()
    val stops = java.util.concurrent.atomic.AtomicInteger()
    val pauses = java.util.concurrent.atomic.AtomicInteger()
    val resumes = java.util.concurrent.atomic.AtomicInteger()
    val seeks = CopyOnWriteArrayList<Long>()
    @Volatile var lastVolume = 1f
    @Volatile var durationMs: Long = 200_000
    /** Позиция идёт вперёд, пока состояние PLAYING (иначе сторож контроллера справедливо решит, что поток завис). */
    @Volatile var ticking = false
    private val ticker = Thread({
        while (true) {
            Thread.sleep(20)
            if (ticking) { val s = _state.value; if (s.status == EngineStatus.PLAYING) _state.compareAndSet(s, s.copy(positionMs = s.positionMs + 20)) }
        }
    }, "fake-engine-ticker").apply { isDaemon = true; start() }

    override fun play(track: EngineTrack, startMs: Long, crossfadeMs: Int) {
        plays += PlayCall(track.id, startMs, crossfadeMs, track)
        onPlay?.invoke(track, startMs)
        if (autoStart) startedPlaying(track.id, startMs) else set(EngineState(track.id, EngineStatus.BUFFERING, startMs, 0, durationMs))
    }
    @Volatile var onPlay: ((EngineTrack, Long) -> Unit)? = null

    fun set(s: EngineState) { _state.value = s }
    fun startedPlaying(id: String, pos: Long) {
        set(EngineState(id, EngineStatus.PLAYING, pos, pos + 5000, durationMs, "opus", 48000, 130))
        _events.tryEmit(EngineEvent.Started(id))
    }
    fun position(id: String, pos: Long, status: EngineStatus = EngineStatus.PLAYING) = set(EngineState(id, status, pos, pos + 5000, durationMs, "opus", 48000, 130))
    fun emit(e: EngineEvent) { _events.tryEmit(e) }
    fun fail(id: String, msg: String = "boom") { set(EngineState(id, EngineStatus.ERROR, _state.value.positionMs, 0, durationMs, error = msg)); _events.tryEmit(EngineEvent.Failed(id, msg)) }
    fun buffering(id: String, pos: Long) = set(EngineState(id, EngineStatus.BUFFERING, pos, 0, durationMs))

    override fun setNext(track: EngineTrack?, crossfadeMs: Int) { nexts += track?.id }
    override fun pause() { pauses.incrementAndGet(); val s = _state.value; if (s.trackId != null) _state.value = s.copy(status = EngineStatus.PAUSED) }
    override fun resume() { resumes.incrementAndGet(); val s = _state.value; if (s.trackId != null) _state.value = s.copy(status = EngineStatus.PLAYING) }
    override fun stop() { stops.incrementAndGet(); _state.value = EngineState() }
    override fun seekTo(positionMs: Long) { seeks += positionMs; _state.value = _state.value.copy(positionMs = positionMs) }
    override fun setVolume(volume: Float) { lastVolume = volume }
    override fun setNormalization(enabled: Boolean) {}
    override fun outputs() = listOf(OutputDevice("d", "Динамики", true))
    override fun selectOutput(id: String?) {}
    override fun close() {}
}

class FakeResolver : StreamResolver {
    val resolved = CopyOnWriteArrayList<String>()
    val prefetched = CopyOnWriteArrayList<String>()
    val invalidated = CopyOnWriteArrayList<String>()
    @Volatile var itag: (String) -> Int = { 251 }
    @Volatile var length: (String) -> Long = { 200_000 }
    @Volatile var url: (String) -> String = { "http://127.0.0.1:1/$it" }
    /** Если задан — резолв этого трека не завершается, пока не будет выполнен deferred. */
    val blocked = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    @Volatile var failFor: Set<String> = emptySet()

    override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
        resolved += videoId
        blocked[videoId]?.await()
        if (videoId in failFor) throw java.io.IOException("не удалось")
        return StreamInfo(
            videoId, url(videoId), itag(videoId), "audio/webm", 130_000, 1_000_000L, length(videoId), System.currentTimeMillis() + 3_600_000, "FAKE",
            chunkSize = 1_000_000,
        )
    }
    override fun invalidate(videoId: String) { invalidated += videoId }
    override suspend fun diagnose(videoId: String): List<StreamAttempt> = emptyList()
    override suspend fun prefetch(videoId: String, quality: AudioQuality) { prefetched += videoId }
}

class FakeSettings(initial: AppSettings = AppSettings(crossfadeSeconds = 0)) : SettingsRepository {
    private val s = MutableStateFlow(initial)
    override val settings: StateFlow<AppSettings> = s
    override suspend fun update(transform: (AppSettings) -> AppSettings) { s.value = transform(s.value) }
}

class FakeNetwork(online: Boolean = true) : NetworkMonitor {
    val online = MutableStateFlow(online)
    override val isOnline: StateFlow<Boolean> = this.online
    override val isWifi: StateFlow<Boolean> = MutableStateFlow(true)
}

class FakeWave : WaveEngine {
    override val state: StateFlow<WaveState> = MutableStateFlow(WaveState())
    var batch = 0
    override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> = List(3) { Track("w${batch}_$it", "W$it") }.also { batch++ }
    override suspend fun next(count: Int): List<Track> { kotlinx.coroutines.delay(5); return nextTracks(count) }
    private fun nextTracks(count: Int): List<Track> = List(count) { Track("wn${batch++}", "WN") }
    override suspend fun shake() {}
    override suspend fun updateSettings(settings: WaveSettings) {}
    override fun stop() {}
    override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {}
    override suspend fun importFromAccount() {}
    override suspend fun resetProfile() {}
}

fun tr(id: String, durationMs: Long? = 200_000) = Track(videoId = id, title = "Трек $id", durationMs = durationMs)
