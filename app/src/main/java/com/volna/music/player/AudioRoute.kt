package com.volna.music.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import com.volna.music.domain.AudioOutput
import com.volna.music.domain.AudioOutputKind
import com.volna.music.domain.StreamTech

/** Читает кодек/битрейт/частоту выбранной аудиодорожки ExoPlayer. */
internal fun readStreamTech(player: Player): StreamTech? {
    for (group in player.currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSelected(i)) continue
            return group.getTrackFormat(i).toStreamTech()
        }
    }
    return null
}

internal fun Format.toStreamTech(): StreamTech? {
    val codec = codecName(sampleMimeType, codecs)
    val bps = listOf(averageBitrate, bitrate, peakBitrate).firstOrNull { it != Format.NO_VALUE && it > 0 }
    val rate = sampleRate.takeIf { it != Format.NO_VALUE && it > 0 }
    if (codec == null && bps == null && rate == null) return null
    return StreamTech(codec, bps?.let { (it + 500) / 1000 }, rate)
}

internal fun codecName(mime: String?, codecs: String?): String? {
    val c = codecs?.lowercase().orEmpty()
    return when {
        MimeTypes.AUDIO_OPUS == mime || c.startsWith("opus") -> "opus"
        MimeTypes.AUDIO_AAC == mime || c.startsWith("mp4a") -> "aac"
        MimeTypes.AUDIO_VORBIS == mime || c.startsWith("vorbis") -> "vorbis"
        MimeTypes.AUDIO_MPEG == mime -> "mp3"
        MimeTypes.AUDIO_FLAC == mime || c.startsWith("flac") -> "flac"
        MimeTypes.AUDIO_AC3 == mime -> "ac3"
        mime != null && mime.startsWith("audio/") -> mime.removePrefix("audio/").substringAfter("x-")
        else -> null
    }
}

/**
 * Следит за активным устройством вывода звука. Вызывать с главного потока.
 *
 * Android добавляет Bluetooth-устройство в список раньше, чем реально переключает на него медиа-маршрут, поэтому
 * мгновенный опрос после onAudioDevicesAdded даёт «Динамик телефона», который потом залипал в кеше. Теперь после
 * каждого события устройств (и старта воспроизведения) маршрут перепроверяется с задержками [RECHECK_DELAYS_MS],
 * а кеш живёт не дольше [CACHE_TTL_MS]. При изменении вызывается [onChanged].
 */
internal class AudioRouteMonitor(
    context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val uptimeMs: () -> Long = android.os.SystemClock::uptimeMillis,
    private val onChanged: () -> Unit,
) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var cached: AudioOutput? = null
    private var cachedAt = 0L
    private var rechecks = emptyList<Runnable>()

    fun current(): AudioOutput {
        val c = cached
        if (c != null && uptimeMs() - cachedAt <= CACHE_TTL_MS) return c
        val fresh = resolveSafe()
        store(fresh)
        // кеш протух и маршрут за это время сменился — сообщаем (асинхронно: current() зовут из publish())
        if (c != null && c != fresh) handler.post { onChanged() }
        return fresh
    }

    fun start() {
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = deviceEvent()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = deviceEvent()
        }, handler)
    }

    /** Начало воспроизведения: именно тут Android обычно окончательно выбирает A2DP — перепроверить маршрут. */
    fun onPlaybackStarted() = scheduleRechecks()

    private fun deviceEvent() {
        cached = null
        onChanged()
        scheduleRechecks()
    }

    private fun scheduleRechecks() {
        rechecks.forEach(handler::removeCallbacks)
        rechecks = RECHECK_DELAYS_MS.map { delay -> Runnable { recheck() }.also { handler.postDelayed(it, delay) } }
    }

    private fun recheck() {
        val before = cached
        val fresh = resolveSafe()
        store(fresh)
        if (fresh != before) onChanged()
    }

    private fun store(o: AudioOutput) { cached = o; cachedAt = uptimeMs() }

    private fun resolveSafe(): AudioOutput = runCatching { resolve() }.getOrDefault(AudioOutput("Динамик телефона"))

    private fun resolve(): AudioOutput {
        val devices: List<AudioDeviceInfo> = if (Build.VERSION.SDK_INT >= 33) {
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
            audio.getAudioDevicesForAttributes(attrs)
        } else {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        // приоритет: внешние устройства над встроенным динамиком
        val ranked = devices.sortedBy { rank(it.type) }
        val best = ranked.firstOrNull() ?: return AudioOutput("Динамик телефона")
        return AudioOutput(nameOf(best), kindOf(best.type))
    }

    private fun rank(type: Int) = when (kindOf(type)) {
        AudioOutputKind.BLUETOOTH -> 0
        AudioOutputKind.WIRED -> 1
        AudioOutputKind.USB -> 2
        AudioOutputKind.OTHER -> 3
        AudioOutputKind.SPEAKER -> 4
    }

    private fun kindOf(type: Int): AudioOutputKind = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> AudioOutputKind.BLUETOOTH
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> AudioOutputKind.WIRED
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputKind.USB
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioOutputKind.SPEAKER
        else -> AudioOutputKind.OTHER
    }

    private fun kindOf(d: AudioDeviceInfo) = kindOf(d.type)

    private fun nameOf(d: AudioDeviceInfo): String {
        val product = d.productName?.toString()?.trim().orEmpty()
        return when (kindOf(d.type)) {
            AudioOutputKind.SPEAKER -> "Динамик телефона"
            AudioOutputKind.WIRED -> "Проводные наушники"
            else -> product.ifBlank { "Внешнее устройство" }
        }
    }

    companion object {
        val RECHECK_DELAYS_MS = listOf(500L, 1_500L, 3_000L)
        const val CACHE_TTL_MS = 5_000L
    }
}
