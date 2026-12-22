package com.volna.music.desktop.audio

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Random access to one track's bytes (HTTP range chunks or a file). Called from engine threads, may block; close() must unblock a pending read. */
interface TrackBytes : AutoCloseable {
    val length: Long?
    val mimeType: String?
    /** Bytes read, or -1 at the end. Throws IOException on failure. */
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int
}

class EngineTrack(
    val id: String,
    val durationMs: Long?,
    /** normalisation gain, 0 = none */
    val gainDb: Float,
    val open: () -> TrackBytes,
)

enum class EngineStatus { IDLE, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

data class EngineState(
    val trackId: String? = null,
    val status: EngineStatus = EngineStatus.IDLE,
    val positionMs: Long = 0,
    val bufferedMs: Long = 0,
    val durationMs: Long? = null,
    val codec: String? = null,
    val sampleRateHz: Int? = null,
    val bitrateKbps: Int? = null,
    val error: String? = null,
    /** Не пусто, пока нет рабочего устройства вывода: звука нет, позиция стоит, движок пробует открыть вывод заново. */
    val outputError: String? = null,
)

sealed interface EngineEvent {
    /** audible, also after an automatic advance */
    data class Started(val trackId: String) : EngineEvent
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
    fun pause()
    fun resume()
    fun stop()
    fun seekTo(positionMs: Long)
    fun setVolume(volume: Float)
    fun setNormalization(enabled: Boolean)
    fun outputs(): List<OutputDevice>
    fun selectOutput(id: String?)
}
