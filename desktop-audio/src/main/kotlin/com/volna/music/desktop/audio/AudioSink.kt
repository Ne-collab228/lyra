package com.volna.music.desktop.audio

import java.util.concurrent.locks.LockSupport
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Line
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine

/** Приёмник готового PCM (48 кГц, стерео, float interleaved). Заменяем в тестах, чтобы не нужна была звуковая карта. */
internal interface AudioSink : AutoCloseable {
    /** Запускает устройство (после [stop] или первого раза). */
    fun start()
    /** Останавливает устройство; вызывается, когда всё записанное уже проиграно. */
    fun stop()
    /** Блокируется, пока приёмник не примет [frames] кадров. */
    fun write(samples: FloatArray, frames: Int)
    /** Сколько кадров реально проиграно устройством с момента открытия (монотонно). */
    fun playedFrames(): Long
    /** Размер аппаратной очереди в кадрах (для оценки задержки). */
    val latencyFrames: Int
}

/** Вывод не работает (нет линии, устройство пропало); движок закрывает приёмник и повторяет попытку позже. */
class AudioSinkException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

internal interface SinkFactory {
    fun outputs(): List<OutputDevice>
    /** [deviceId] == null — системное устройство по умолчанию. */
    fun create(deviceId: String?): AudioSink
}

/** Вывод через javax.sound.sampled: 16 бит с TPDF-дизерингом, небольшой буфер линии, переоткрытие при смене устройства. */
internal class JavaSoundSinkFactory(private val log: (String) -> Unit) : SinkFactory {
    override fun outputs(): List<OutputDevice> {
        val result = ArrayList<OutputDevice>()
        val infos = try { AudioSystem.getMixerInfo() } catch (_: Throwable) { return emptyList() }
        val format = pcmFormat()
        val lineInfo = DataLine.Info(SourceDataLine::class.java, format)
        for (info in infos) {
            val ok = try { AudioSystem.getMixer(info).isLineSupported(lineInfo) } catch (_: Throwable) { false }
            if (ok) result += OutputDevice(info.name, info.name, false)
        }
        // на Windows «Primary Sound Driver» следует системному устройству по умолчанию
        val def = result.firstOrNull { it.name.startsWith("Primary Sound", true) || it.name.equals("default", true) || it.name.startsWith("Default Audio Device", true) }
            ?: result.firstOrNull()
        return result.map { if (it === def) it.copy(isDefault = true) else it }
    }

    override fun create(deviceId: String?): AudioSink = JavaSoundSink(deviceId, log)

    companion object {
        fun pcmFormat() = AudioFormat(48_000f, 16, 2, true, false)
    }
}

/** Запись в журнал идёт на диск: из потока микшера она сама задержала бы звук, поэтому пишет отдельный поток. */
internal object OffMixerLog {
    private val worker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-audio-log").apply { isDaemon = true } }
    }

    fun post(log: (String) -> Unit, message: String) = worker.execute { log(message) }
}

internal class JavaSoundSink(private val deviceId: String?, private val log: (String) -> Unit) : AudioSink {
    private val format = JavaSoundSinkFactory.pcmFormat()
    private var line: SourceDataLine? = null
    private var bytes = ByteArray(BLOCK_MAX * 4)
    private var written = 0L
    private var base = 0L
    private var linePosAtOpen = 0L
    private var started = false
    private var rng = 0x2545F491
    private var lastProgressNs = System.nanoTime()
    private var lastPos = 0L
    @Volatile private var deviceChanged = false
    private var deviceFallback = false
    private var gaps = 0
    private var lastGapLogNs = 0L
    @Volatile private var closed = false
    private var watcher: Thread? = null
    private var knownDevices: Set<String> = emptySet()

    override val latencyFrames: Int get() = LINE_FRAMES

    init {
        openLine()
        if (deviceId == null) startWatcher()
    }

    private fun candidates(): List<Mixer.Info> {
        val all = try { AudioSystem.getMixerInfo().toList() } catch (_: Throwable) { emptyList() }
        if (deviceFallback) return emptyList()
        val chosen = deviceId?.let { id -> all.filter { it.name == id } }.orEmpty()
        return chosen // пустой список = системное устройство по умолчанию
    }

    private fun openLine() {
        closeLine()
        val info = DataLine.Info(SourceDataLine::class.java, format, LINE_FRAMES * 4)
        var l: SourceDataLine? = null
        for (m in candidates()) {
            try {
                l = AudioSystem.getMixer(m).getLine(info) as SourceDataLine
                break
            } catch (e: Throwable) { log("sink: устройство '${m.name}' недоступно: ${e.javaClass.simpleName}") }
        }
        if (l == null) {
            try { l = AudioSystem.getLine(info) as SourceDataLine }
            catch (e: LineUnavailableException) { throw IllegalStateException("Нет доступного устройства вывода: ${e.message}", e) }
        }
        l.open(format, LINE_FRAMES * 4)
        line = l
        linePosAtOpen = 0
        base = written
        started = false
        lastProgressNs = System.nanoTime()
        lastPos = 0
        knownDevices = deviceNames()
        deviceChanged = false
    }

    private fun deviceNames(): Set<String> = try { AudioSystem.getMixerInfo().map { it.name }.toSet() } catch (_: Throwable) { emptySet() }

    private fun closeLine() {
        val l = line ?: return
        line = null
        runCatching { l.stop() }
        runCatching { l.flush() }
        runCatching { l.close() }
    }

    private fun startWatcher() {
        watcher = Thread({
            while (!closed) {
                LockSupport.parkNanos(2_000_000_000L)
                if (closed) break
                if (deviceNames() != knownDevices) deviceChanged = true
            }
        }, "lyra-audio-devwatch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    override fun start() {
        val l = line ?: return
        if (!started) {
            base = written
            linePosAtOpen = l.longFramePosition
            l.start()
            started = true
            lastProgressNs = System.nanoTime()
        }
    }

    override fun stop() {
        line?.let { runCatching { it.stop() } }
        started = false
    }

    override fun playedFrames(): Long {
        val l = line ?: return written
        val p = (l.longFramePosition - linePosAtOpen).coerceAtLeast(0)
        return minOf(written, base + p)
    }

    override fun write(samples: FloatArray, frames: Int) {
        if (deviceChanged) { log("sink: список устройств изменился, переоткрываю вывод"); reopen() }
        if (bytes.size < frames * 4) bytes = ByteArray(frames * 4)
        convert(samples, frames)
        var off = 0
        val total = frames * 4
        var reopened = false
        while (off < total && !closed) {
            try {
                val l = line ?: throw AudioSinkException("нет линии вывода")
                if (!started) start()
                // пустая очередь перед очередным блоком посреди игры — устройству было нечего играть (щелчок или пауза)
                else if (off == 0 && written - base > LINE_FRAMES && l.available() >= l.bufferSize) reportGap()
                val room = (l.available() / 4) * 4
                if (room > 0) {
                    val n = l.write(bytes, off, minOf(room, total - off))
                    off += n
                    if (n > 0) lastProgressNs = System.nanoTime()
                } else {
                    LockSupport.parkNanos(1_000_000)
                }
                val pos = l.longFramePosition
                if (pos != lastPos) { lastPos = pos; lastProgressNs = System.nanoTime() }
                else if (started && System.nanoTime() - lastProgressNs > STALL_NS) {
                    // устройство перестало потреблять данные (отключено): одна попытка на устройстве по умолчанию, иначе сообщаем движку
                    if (reopened) throw AudioSinkException("вывод завис")
                    log("sink: вывод завис, переоткрываю на устройстве по умолчанию")
                    reopened = true
                    reopen(fallbackToDefault = true)
                }
            } catch (e: AudioSinkException) {
                throw e
            } catch (e: Throwable) {
                if (closed) break
                // ровно одна попытка переоткрыть; не вышло — возвращаем управление движку (команды не блокируются)
                if (reopened) throw AudioSinkException("ошибка вывода: ${e.javaClass.simpleName}", e)
                log("sink: ошибка вывода (${e.javaClass.simpleName}), переоткрываю")
                reopened = true
                reopen(fallbackToDefault = true)
            }
        }
        written += frames
    }

    /** В журнал не чаще раза в 10 с, со счётчиком с начала работы. */
    private fun reportGap() {
        gaps++
        val now = System.nanoTime()
        if (lastGapLogNs == 0L || now - lastGapLogNs > 10_000_000_000L) {
            lastGapLogNs = now
            OffMixerLog.post(log, "audio: провал вывода, всего с запуска устройства: $gaps")
        }
    }

    /** Открывает линию заново; при неудаче бросает [AudioSinkException] (без ожиданий внутри). */
    private fun reopen(fallbackToDefault: Boolean = false) {
        val wasStarted = started
        if (fallbackToDefault) deviceFallback = true
        try {
            openLine()
            if (fallbackToDefault && deviceId != null) log("sink: выбранное устройство недоступно, использую системное")
        } catch (e: Throwable) {
            throw AudioSinkException("не удалось переоткрыть вывод: ${e.message}", e)
        }
        if (wasStarted) start()
    }

    private fun convert(s: FloatArray, frames: Int) {
        var j = 0
        for (i in 0 until frames * 2) {
            rng = rng xor (rng shl 13); rng = rng xor (rng ushr 17); rng = rng xor (rng shl 5)
            val r1 = (rng and 0xFFFF) / 65536f
            rng = rng xor (rng shl 13); rng = rng xor (rng ushr 17); rng = rng xor (rng shl 5)
            val r2 = (rng and 0xFFFF) / 65536f
            val v = s[i] * 32767f + (r1 - r2)
            val q = (if (v >= 0) v + 0.5f else v - 0.5f).toInt().coerceIn(-32768, 32767)
            bytes[j++] = q.toByte()
            bytes[j++] = (q shr 8).toByte()
        }
    }

    override fun close() {
        closed = true
        watcher?.let { LockSupport.unpark(it); it.join(500) }
        closeLine()
    }

    companion object {
        /** ~70 мс аппаратного буфера: пауза/громкость слышны быстрее 100 мс, запас от провалов на загруженной машине. */
        const val LINE_FRAMES = 3360
        const val BLOCK_MAX = 4096
        const val STALL_NS = 1_500_000_000L
    }
}
