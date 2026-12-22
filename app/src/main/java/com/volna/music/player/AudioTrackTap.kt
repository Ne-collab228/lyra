@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.volna.music.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Handler
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/** Минимальный вид AudioTrack для определения маршрута (подменяется в тестах). */
internal interface RouteTrack {
    fun isReleased(): Boolean
    fun routedDevice(): AudioDeviceInfo?
    /** Слушатель смены маршрута на [handler]; закрыть [AutoCloseable] — отписаться. */
    fun listen(handler: Handler, onChange: () -> Unit): AutoCloseable
}

@Suppress("DEPRECATION")
internal class PlatformRouteTrack(private val track: AudioTrack) : RouteTrack {
    override fun isReleased() = track.state == AudioTrack.STATE_UNINITIALIZED
    override fun routedDevice(): AudioDeviceInfo? = track.routedDevice
    override fun listen(handler: Handler, onChange: () -> Unit): AutoCloseable {
        val l = AudioTrack.OnRoutingChangedListener { onChange() }
        track.addOnRoutingChangedListener(l, handler)
        return AutoCloseable { track.removeOnRoutingChangedListener(l) }
    }
}

/**
 * Перехватывает AudioTrack, который создаёт [DefaultAudioSink] основного плеера, не меняя его настройки: провайдер лишь
 * делегирует стандартному и запоминает результат. Работа на аудио-потоке — одна запись volatile-поля и вызов [onChange]
 * (монитор сам переносит обработку на главный поток).
 */
internal class AudioTrackTap {
    @Volatile var track: RouteTrack? = null
        private set
    @Volatile var onChange: (() -> Unit)? = null

    fun capture(t: RouteTrack) {
        track = t
        onChange?.invoke()
    }

    /** Забыть [t], если он всё ещё текущий (освобождён). */
    fun clear(t: RouteTrack) {
        if (track === t) track = null
    }

    fun provider(delegate: DefaultAudioSink.AudioTrackProvider = DefaultAudioSink.AudioTrackProvider.DEFAULT) =
        object : DefaultAudioSink.AudioTrackProvider {
            override fun getAudioTrack(
                config: AudioSink.AudioTrackConfig, attributes: androidx.media3.common.AudioAttributes, sessionId: Int, context: Context?,
            ): AudioTrack {
                val t = delegate.getAudioTrack(config, attributes, sessionId, context)
                runCatching { capture(PlatformRouteTrack(t)) }
                return t
            }

            override fun getAudioTrackChannelConfig(channelCount: Int) = delegate.getAudioTrackChannelConfig(channelCount)
        }
}
