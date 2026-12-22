// TEMP: удалить при слиянии с модулем :desktop-audio (временная копия контракта + беззвучная заглушка).
package com.volna.music.desktop.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Random access to one track's bytes (HTTP range chunks or a file). Called from engine threads, may block; close() must unblock a pending read. */
interface TrackBytes : AutoCloseable {
    val length: Long?
    val mimeType: String?
    /** Bytes read, or -1 at the end. Throws IOException on failure. */
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int
}
class EngineTrack(val id: String, val durationMs: Long?, /** normalisation gain, 0 = none */ val gainDb: Float, val open: () -> TrackBytes)
enum class EngineStatus { IDLE, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }
data class EngineState(
    val trackId: String? = null, val status: EngineStatus = EngineStatus.IDLE,
    val positionMs: Long = 0, val bufferedMs: Long = 0, val durationMs: Long? = null,
    val codec: String? = null, val sampleRateHz: Int? = null, val bitrateKbps: Int? = null, val error: String? = null,
)
sealed interface EngineEvent {
    data class Started(val trackId: String) : EngineEvent            // audible, also after an automatic advance
    data class Ended(val trackId: String, val playedMs: Long) : EngineEvent
    data class Failed(val trackId: String, val message: String) : EngineEvent
}
data class Levels(val bass: Float, val mid: Float, val treble: Float)
data class OutputDevice(val id: String, val name: String, val isDefault: Boolean)
interface AudioEngine : AutoCloseable {
    val state: StateFlow<EngineState>
    val events: SharedFlow<EngineEvent>
    /** Smoothed 0..1, computed only while collected. */
    val levels: StateFlow<Levels>
    /** Switch now; crossfadeMs > 0 fades from whatever is audible. */
    fun play(track: EngineTrack, startMs: Long = 0, crossfadeMs: Int = 0)
    /** What follows the current track; gapless when crossfadeMs = 0. null clears it. */
    fun setNext(track: EngineTrack?, crossfadeMs: Int = 0)
    fun pause(); fun resume(); fun stop(); fun seekTo(positionMs: Long)
    fun setVolume(volume: Float)
    fun setNormalization(enabled: Boolean)
    fun outputs(): List<OutputDevice>
    fun selectOutput(id: String?)
}
fun createAudioEngine(log: (String) -> Unit): AudioEngine = SilentAudioEngine()

/** Заглушка: ничего не играет, но ведёт позицию по таймеру, чтобы очередь и интерфейс работали без звука. */
internal class SilentAudioEngine : AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(EngineState())
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    private val _levels = MutableStateFlow(Levels(0f, 0f, 0f))
    override val state = _state.asStateFlow()
    override val events = _events.asSharedFlow()
    override val levels = _levels.asStateFlow()
    private var next: EngineTrack? = null
    private var ticker: kotlinx.coroutines.Job? = null

    private fun run(track: EngineTrack, startMs: Long) {
        ticker?.cancel()
        val dur = track.durationMs ?: 180_000L
        _state.value = EngineState(track.id, EngineStatus.PLAYING, startMs, startMs, dur)
        _events.tryEmit(EngineEvent.Started(track.id))
        ticker = scope.launch {
            while (isActive) {
                delay(250)
                val s = _state.value
                if (s.status != EngineStatus.PLAYING) continue
                val p = s.positionMs + 250
                if (p >= dur) {
                    _events.tryEmit(EngineEvent.Ended(track.id, dur))
                    val n = next
                    if (n != null) { next = null; run(n, 0) } else _state.update { it.copy(status = EngineStatus.ENDED, positionMs = dur) }
                    return@launch
                }
                _state.update { it.copy(positionMs = p, bufferedMs = dur) }
            }
        }
    }
    override fun play(track: EngineTrack, startMs: Long, crossfadeMs: Int) = run(track, startMs)
    override fun setNext(track: EngineTrack?, crossfadeMs: Int) { next = track }
    override fun pause() = _state.update { if (it.status == EngineStatus.PLAYING) it.copy(status = EngineStatus.PAUSED) else it }
    override fun resume() = _state.update { if (it.status == EngineStatus.PAUSED) it.copy(status = EngineStatus.PLAYING) else it }
    override fun stop() { ticker?.cancel(); _state.value = EngineState() }
    override fun seekTo(positionMs: Long) = _state.update { it.copy(positionMs = positionMs) }
    override fun setVolume(volume: Float) {}
    override fun setNormalization(enabled: Boolean) {}
    override fun outputs(): List<OutputDevice> = emptyList()
    override fun selectOutput(id: String?) {}
    override fun close() { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
}
