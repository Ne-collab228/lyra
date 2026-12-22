package com.volna.music.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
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

/** Сырой ответ одного источника маршрута: список устройств, ошибка или «нет данных» (например, нет живого AudioTrack). */
internal sealed interface Probe {
    data class Devices(val list: List<Dev>) : Probe
    data class Failed(val error: String) : Probe
    data class None(val why: String) : Probe
}

internal data class Dev(val type: Int, val product: String?, val id: Int = 0)

private fun Probe.devices(): List<Dev> = (this as? Probe.Devices)?.list.orEmpty()

internal fun kindOfType(type: Int): AudioOutputKind = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> AudioOutputKind.BLUETOOTH
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> AudioOutputKind.WIRED
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputKind.USB
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioOutputKind.SPEAKER
    else -> AudioOutputKind.OTHER
}

private fun rank(kind: AudioOutputKind) = when (kind) {
    AudioOutputKind.BLUETOOTH -> 0
    AudioOutputKind.WIRED -> 1
    AudioOutputKind.USB -> 2
    AudioOutputKind.OTHER -> 3
    AudioOutputKind.SPEAKER -> 4
}

private fun List<Dev>.best(): Dev? = minByOrNull { rank(kindOfType(it.type)) }
private fun Dev.kind() = kindOfType(type)
private fun Dev.external() = kind().let { it == AudioOutputKind.BLUETOOTH || it == AudioOutputKind.WIRED || it == AudioOutputKind.USB }

private fun typeName(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "SPEAKER"
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "SCO"
    AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
    AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
    AudioDeviceInfo.TYPE_HEARING_AID -> "HEARING_AID"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HP"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HS"
    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HS"
    AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEV"
    else -> "type$type"
}

/** Имена устройств в журнал не попадают (могут содержать имя владельца): только статус. */
internal fun nameStatus(name: String?, phoneNames: Set<String>): String = when {
    name.isNullOrBlank() -> "имя пусто"
    name.trim().lowercase() in phoneNames -> "имя=модель телефона"
    else -> "имя есть"
}

internal fun Probe.describe(phoneNames: Set<String>): String = when (this) {
    is Probe.Devices -> if (list.isEmpty()) "[] (пусто)" else list.joinToString(prefix = "[", postfix = "]") {
        "${typeName(it.type)}#${it.id}(${nameStatus(it.product, phoneNames)})"
    }
    is Probe.Failed -> "ОШИБКА $error"
    is Probe.None -> "нет ($why)"
}

/** Итог выбора: устройство (или null — ничего не известно) и причина для журнала. */
internal data class RouteChoice(val dev: Dev?, val reason: String, val bluetoothNames: List<String?> = emptyList())

/**
 * Выбор источника. Реальный маршрут живого AudioTrack ([routed]) побеждает всегда, даже если это динамик при
 * подключённых наушниках. Без него: список для атрибутов (если назвал внешнее устройство) → выбранный маршрут
 * MediaRouter (разрешает спор «динамик в атрибутах, но наушники подключены») → подключённые внешние устройства.
 */
internal fun chooseRoute(routed: Probe, attrs: Probe, outputs: Probe, router: Probe): RouteChoice {
    routed.devices().firstOrNull()?.let { return RouteChoice(it, "routed") }
    val attrsBest = attrs.devices().best()
    if (attrsBest != null && attrsBest.kind() != AudioOutputKind.SPEAKER) return RouteChoice(attrsBest, "attrs")
    val connected = (outputs.devices() + attrs.devices()).filter { it.external() }.best()
    val routerDev = router.devices().firstOrNull()
    if (routerDev != null) when (routerDev.kind()) {
        AudioOutputKind.BLUETOOTH -> return RouteChoice(
            outputs.devices().filter { it.kind() == AudioOutputKind.BLUETOOTH }.best() ?: routerDev, "router-bt",
        )
        AudioOutputKind.SPEAKER -> return RouteChoice(attrsBest ?: routerDev, "router-speaker")
        else -> {}
    }
    if (connected != null) return RouteChoice(connected, if (attrsBest != null) "connected(attrs=speaker,router=?)" else "connected")
    if (attrsBest != null) return RouteChoice(attrsBest, "attrs-speaker")
    val builtin = outputs.devices().firstOrNull { it.kind() == AudioOutputKind.SPEAKER }
    if (builtin != null) return RouteChoice(builtin, "outputs-speaker")
    return RouteChoice(null, "нет данных ни из одного источника")
}

/** Человекочитаемое имя: «Динамик телефона» только для встроенного динамика, у BT — имя продукта или «Bluetooth-наушники». */
internal fun outputOf(choice: RouteChoice, allBluetooth: List<Dev>, router: Probe, phoneNames: Set<String>): AudioOutput {
    val d = choice.dev ?: return AudioOutput("Устройство вывода", AudioOutputKind.OTHER)
    fun useful(n: String?): String? = n?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in phoneNames }
    return when (val kind = d.kind()) {
        AudioOutputKind.SPEAKER -> AudioOutput("Динамик телефона", kind)
        AudioOutputKind.WIRED -> AudioOutput("Проводные наушники", kind)
        AudioOutputKind.BLUETOOTH -> {
            // имя — только того же устройства (тот же id); чужое имя другого подключённого устройства не подставляем.
            // У выбранного маршрута MediaRouter id нет: его имя годится, лишь когда подключено не больше одного BT-устройства.
            val sameDevice = if (d.id != 0) allBluetooth.filter { it.id == d.id } else emptyList()
            val onlyOne = allBluetooth.map { it.id }.distinct().size <= 1
            val name = useful(d.product)
                ?: sameDevice.firstNotNullOfOrNull { useful(it.product) }
                ?: if (onlyOne) router.devices().firstNotNullOfOrNull { useful(it.product) } else null
            AudioOutput(name ?: "Bluetooth-наушники", kind)
        }
        else -> AudioOutput(useful(d.product) ?: "Внешнее устройство", kind)
    }
}

/**
 * Следит за активным устройством вывода звука. Вызывать с главного потока.
 *
 * Главный источник: устройство, на которое реально маршрутизирован AudioTrack основного плеера ([tap]; обновляется
 * через слушатель маршрутизации трека). Если трека нет/он освобождён/ничего не сообщает — [chooseRoute]. Сырые ответы
 * всех источников пишутся в DiagLog (тег «Route») при каждом событии устройств и при любом их изменении.
 * При изменении вызывается [onChanged].
 */
internal class AudioRouteMonitor(
    context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val uptimeMs: () -> Long = android.os.SystemClock::uptimeMillis,
    private val tap: AudioTrackTap = AudioTrackTap(),
    private val phoneNames: Set<String> = defaultPhoneNames(),
    private val routerProbe: () -> Probe = platformRouterProbe(context),
    private val onChanged: () -> Unit,
) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var cached: AudioOutput? = null
    private var cachedAt = 0L
    private var lastRaw: String? = null
    private var rechecks = emptyList<Runnable>()
    private var deviceCallback: AudioDeviceCallback? = null
    private var bound: RouteTrack? = null
    private var boundHandle: AutoCloseable? = null

    fun current(): AudioOutput {
        val c = cached
        if (c != null && uptimeMs() - cachedAt <= CACHE_TTL_MS) return c
        val fresh = evaluate(force = false)
        // кеш протух и маршрут за это время сменился — сообщаем (асинхронно: current() зовут из publish())
        if (c != null && c != fresh) handler.post { onChanged() }
        return fresh
    }

    fun start() {
        if (deviceCallback != null) return
        tap.onChange = { handler.post { onTrackEvent() } } // зовут с аудио-потока → на главный
        deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = deviceEvent("добавлено ${addedDevices?.size}")
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = deviceEvent("удалено ${removedDevices?.size}")
        }.also { audio.registerAudioDeviceCallback(it, handler) }
        onTrackEvent()
    }

    fun stop() {
        deviceCallback?.let { audio.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        tap.onChange = null
        rechecks.forEach(handler::removeCallbacks)
        rechecks = emptyList()
        unbind()
    }

    /** Начало воспроизведения: именно тут Android обычно окончательно выбирает A2DP — перепроверить маршрут. */
    fun onPlaybackStarted() = scheduleRechecks()

    /** AudioTrack создан/освобождён (главный поток). */
    fun onAudioTrackEvent() = onTrackEvent()

    private fun onTrackEvent() {
        syncTrack()
        refresh(force = true, why = "аудиотрек")
        scheduleRechecks() // освобождение трека бывает асинхронным — перепроверим позже
    }

    private fun deviceEvent(what: String) {
        syncTrack()
        refresh(force = true, why = "устройства: $what")
        scheduleRechecks()
    }

    private fun routingChanged() {
        syncTrack()
        refresh(force = true, why = "маршрут трека")
    }

    private fun scheduleRechecks() {
        rechecks.forEach(handler::removeCallbacks)
        rechecks = RECHECK_DELAYS_MS.map { delay -> Runnable { syncTrack(); refresh(force = false, why = "перепроверка") }.also { handler.postDelayed(it, delay) } }
    }

    private fun refresh(force: Boolean, why: String) {
        val before = cached
        val fresh = evaluate(force, why)
        if (fresh != before) onChanged()
    }

    /** Подписаться на текущий живой трек, отписаться от прежнего/освобождённого. */
    private fun syncTrack() {
        val t = tap.track
        val alive = t?.takeIf { !runCatching { it.isReleased() }.getOrDefault(true) }
        if (alive !== bound) {
            unbind()
            if (alive != null) {
                boundHandle = runCatching { alive.listen(handler) { routingChanged() } }
                    .onFailure { DiagLog.w("Route", "не удалось подписаться на маршрут трека", it) }.getOrNull()
                bound = alive
            }
        }
        if (t != null && alive == null) tap.clear(t)
    }

    private fun unbind() {
        runCatching { boundHandle?.close() }
        boundHandle = null
        bound = null
    }

    private fun evaluate(force: Boolean, why: String = ""): AudioOutput {
        val routed = probeRouted()
        val attrs = probeAttrs()
        val outputs = probe("getDevices") { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map(::dev) }
        val router = runCatching(routerProbe).getOrElse { Probe.Failed("${it.javaClass.simpleName}: ${it.message}") }
        val choice = chooseRoute(routed, attrs, outputs, router)
        val out = outputOf(choice, (outputs.devices() + attrs.devices()).filter { it.kind() == AudioOutputKind.BLUETOOTH }, router, phoneNames)
        val raw = "routed=${routed.describe(phoneNames)} attrs=${attrs.describe(phoneNames)} outputs=${outputs.describe(phoneNames)} " +
            "router=${router.describe(phoneNames)} → ${out.kind} (${choice.reason}, ${nameStatus(choice.dev?.product, phoneNames)})"
        if (force || raw != lastRaw) {
            val msg = (if (why.isNotEmpty()) "[$why] " else "") + raw
            if (choice.dev == null) DiagLog.w("Route", msg) else DiagLog.d("Route", msg)
            lastRaw = raw
        }
        cached = out; cachedAt = uptimeMs()
        return out
    }

    private fun probeRouted(): Probe {
        val t = tap.track ?: return Probe.None("нет живого AudioTrack")
        return try {
            if (t.isReleased()) return Probe.None("трек освобождён")
            val d = t.routedDevice() ?: return Probe.None("getRoutedDevice()=null")
            Probe.Devices(listOf(dev(d)))
        } catch (e: Throwable) {
            Probe.Failed("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun probeAttrs(): Probe {
        if (Build.VERSION.SDK_INT < 33) return Probe.None("API<33")
        return probe("getAudioDevicesForAttributes") {
            val attrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
            audio.getAudioDevicesForAttributes(attrs).map(::dev)
        }
    }

    private inline fun probe(name: String, block: () -> List<Dev>): Probe =
        try { Probe.Devices(block()) } catch (e: Throwable) { Probe.Failed("$name: ${e.javaClass.simpleName}: ${e.message}") }

    private fun dev(d: AudioDeviceInfo) = Dev(d.type, d.productName?.toString()?.trim(), d.id)

    companion object {
        val RECHECK_DELAYS_MS = listOf(500L, 1_500L, 3_000L)
        const val CACHE_TTL_MS = 5_000L

        /** На части прошивок productName BT-устройства равен модели телефона — это не имя наушников. */
        fun defaultPhoneNames(): Set<String> =
            listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT, Build.MODEL?.let { "${Build.MANUFACTURER} $it" })
                .mapNotNull { it?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }.toSet()

        /** Выбранный маршрут живого аудио в MediaRouter (без разрешений): BLUETOOTH/SPEAKER, остальное — «нет данных». */
        @Suppress("DEPRECATION")
        fun platformRouterProbe(context: Context): () -> Probe = {
            val router = context.getSystemService(Context.MEDIA_ROUTER_SERVICE) as? MediaRouter
            val route = router?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            if (route == null) Probe.None("нет выбранного маршрута") else {
                val type = when (route.deviceType) {
                    MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    else -> null
                }
                val name = route.getName(context)?.toString()
                if (type == null) Probe.None("deviceType=${route.deviceType}") else Probe.Devices(listOf(Dev(type, name)))
            }
        }
    }
}
