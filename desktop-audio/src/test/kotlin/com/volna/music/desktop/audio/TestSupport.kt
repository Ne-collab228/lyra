package com.volna.music.desktop.audio

import java.io.File
import java.io.IOException
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Тестовые файлы: синусы ffmpeg-ом в Opus/WebM и AAC/M4A, кэш в build/test-media. */
object Media {
    private val dir = File(System.getProperty("user.dir"), "build/test-media").also { it.mkdirs() }

    fun hasFfmpeg(): Boolean = try { ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor() == 0 } catch (_: Exception) { false }

    /** [rate] — частота дискретизации входа (AAC обычно 44.1 кГц: проверяет ресемплинг). */
    fun sine(freq: Int, seconds: Double, ext: String, amp: Double = 0.5, rate: Int = if (ext == "m4a") 44100 else 48000): File {
        val f = File(dir, "sine2_${freq}_${seconds}_${amp}_$rate.$ext")
        if (f.exists() && f.length() > 0) return f
        val codec = if (ext == "m4a") listOf("-c:a", "aac", "-b:a", "128k") else listOf("-c:a", "libopus", "-b:a", "96k")
        val cmd = listOf("ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "sine=frequency=$freq:duration=$seconds:sample_rate=$rate,volume=${amp * 8},pan=stereo|c0=c0|c1=c0") +
            codec + listOf(f.absolutePath + ".tmp.$ext")
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val outp = p.inputStream.readBytes().decodeToString()
        check(p.waitFor() == 0) { "ffmpeg: $outp" }
        File(f.absolutePath + ".tmp.$ext").renameTo(f)
        return f
    }
}

object SteppedMedia {
    /** Тон меняется каждые [stepMs]: частота = 300 + 150*i. Позволяет по содержимому узнать позицию. */
    fun make(ext: String, seconds: Int, stepMs: Int = 1000): File {
        val f = File(System.getProperty("user.dir"), "build/test-media/step_${seconds}_${stepMs}.$ext")
        if (f.exists() && f.length() > 0) return f
        val expr = "0.5*sin(2*PI*(300+150*floor(t*1000/$stepMs))*t)"
        val codec = if (ext == "m4a") listOf("-c:a", "aac", "-b:a", "128k", "-ar", "44100") else listOf("-c:a", "libopus", "-b:a", "96k")
        val cmd = listOf("ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "aevalsrc=$expr|$expr:s=48000:d=$seconds") + codec + listOf(f.absolutePath + ".tmp.$ext")
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val outp = p.inputStream.readBytes().decodeToString()
        check(p.waitFor() == 0) { "ffmpeg: $outp" }
        File(f.absolutePath + ".tmp.$ext").renameTo(f)
        return f
    }
    fun freq(i: Int) = 300.0 + 150 * i
}

/** TrackBytes поверх массива с управляемыми задержками, остановками и ошибками. */
class FakeBytes(
    private val data: ByteArray,
    private val maxChunk: Int = 16 * 1024,
    private val gate: Gate? = null,
    private val failAfter: Long = -1,
    private val knownLength: Boolean = true,
    private val stallAfter: Long = -1,
) : TrackBytes {
    class Gate(open: Boolean = true) {
        @Volatile var open = open
        @Volatile var closedFlag = false
        fun await() { while (!open && !closedFlag) LockSupport.parkNanos(2_000_000) }
    }

    @Volatile var closed = false
    @Volatile var maxPosRead = 0L
    override val length: Long? get() = if (knownLength) data.size.toLong() else null
    override val mimeType: String? = null
    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (stallAfter < 0 || position >= stallAfter) gate?.await()
        if (closed) throw IOException("closed")
        if (failAfter >= 0 && position >= failAfter) throw IOException("test failure")
        if (position >= data.size) return -1
        val n = minOf(count, maxChunk, (data.size - position).toInt())
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        maxPosRead = maxOf(maxPosRead, position + n)
        return n
    }
    override fun close() { closed = true; gate?.closedFlag = true }
}

fun track(id: String, file: File, gainDb: Float = 0f, durationMs: Long? = null, gate: FakeBytes.Gate? = null, failAfter: Long = -1, stallAfter: Long = -1, onOpen: (FakeBytes) -> Unit = {}): EngineTrack {
    val bytes = file.readBytes()
    return EngineTrack(id, durationMs, gainDb) { FakeBytes(bytes, gate = gate, failAfter = failAfter, stallAfter = stallAfter).also(onOpen) }
}

/** Приёмник для тестов: записывает PCM, ускоренное время ([speed] x реального), «аппаратная» очередь [latency] кадров. */
internal class TestSink(private val speed: Double = 20.0, override val latencyFrames: Int = 3360, failAt: Long = -1) : AudioSink {
    @Volatile private var failAtFrame = failAt
    fun failAtFrame(n: Long) { failAtFrame = n }
    private var data = FloatArray(48_000 * 2 * 60)
    @Volatile var frames = 0L; private set
    @Volatile var started = false; private set
    @Volatile var closedFlag = false
    private val lock = Any()
    private var nextDue = 0L

    override fun start() { started = true; nextDue = System.nanoTime() }
    override fun stop() { started = false }
    override fun write(samples: FloatArray, frames: Int) {
        if (failAtFrame >= 0 && this.frames >= failAtFrame) throw IllegalStateException("устройство отключено")
        synchronized(lock) {
            val need = ((this.frames + frames) * 2).toInt()
            if (need > data.size) data = data.copyOf(maxOf(need, data.size * 2))
            System.arraycopy(samples, 0, data, (this.frames * 2).toInt(), frames * 2)
            this.frames += frames
        }
        nextDue += (frames * 1_000_000_000.0 / 48_000 / speed).toLong()
        val wait = nextDue - System.nanoTime()
        if (wait > 0) LockSupport.parkNanos(wait)
    }
    override fun playedFrames(): Long = if (started || frames > 0) maxOf(0, frames - latencyFrames) else 0
    override fun close() { closedFlag = true }

    /** Копия записанного: interleaved L,R. */
    fun snapshot(): FloatArray = synchronized(lock) { data.copyOf((frames * 2).toInt()) }
    fun mono(): FloatArray { val s = snapshot(); return FloatArray(s.size / 2) { (s[it * 2] + s[it * 2 + 1]) / 2 } }
}

internal class TestSinkFactory(private val speed: Double = 20.0, private val latency: Int = 3360, private val failFirstAt: Long = -1) : SinkFactory {
    val sinks = ArrayList<TestSink>()
    val sink: TestSink get() = sinks.last()
    override fun outputs() = listOf(OutputDevice("test", "Тест", true))
    override fun create(deviceId: String?): AudioSink = TestSink(speed, latency, if (sinks.isEmpty()) failFirstAt else -1).also { sinks += it }
}

internal fun engineWith(speed: Double = 20.0, latency: Int = 3360, failFirstAt: Long = -1, log: (String) -> Unit = {}): Pair<DefaultAudioEngine, TestSinkFactory> {
    val f = TestSinkFactory(speed, latency, failFirstAt)
    return DefaultAudioEngine(log, f) to f
}

fun waitUntil(timeoutMs: Long = 15_000, what: String = "условие", cond: () -> Boolean) {
    val end = System.nanoTime() + timeoutMs * 1_000_000
    while (System.nanoTime() < end) { if (cond()) return; Thread.sleep(2) }
    throw AssertionError("Не дождались: $what")
}

/** Энергия на частоте (Герцель), амплитуда в единицах синуса. */
fun toneAmp(x: FloatArray, from: Int, len: Int, freq: Double, rate: Int = 48_000): Double {
    val w = 2.0 * PI * freq / rate
    val c = 2.0 * cos(w)
    var s1 = 0.0; var s2 = 0.0
    for (i in from until from + len) {
        val win = 0.5 - 0.5 * cos(2 * PI * (i - from) / (len - 1))
        val s0 = x[i] * win + c * s1 - s2
        s2 = s1; s1 = s0
    }
    val power = s1 * s1 + s2 * s2 - c * s1 * s2
    return 2.0 * sqrt(power.coerceAtLeast(0.0)) / (len * 0.5)
}

fun rms(x: FloatArray, from: Int, len: Int): Double {
    var s = 0.0
    for (i in from until from + len) s += x[i] * x[i]
    return sqrt(s / len)
}

fun db(v: Double) = 20 * log10(v.coerceAtLeast(1e-9))

/** Максимальный скачок между соседними сэмплами в окне. */
fun maxJump(x: FloatArray, from: Int, to: Int): Float {
    var m = 0f
    for (i in maxOf(from, 1) until minOf(to, x.size)) m = maxOf(m, abs(x[i] - x[i - 1]))
    return m
}

/** Первое окно (по [win] кадров), где тон [freq] громче [thr]; -1 если нет. */
fun firstToneFrame(x: FloatArray, freq: Double, thr: Double, from: Int = 0, win: Int = 960): Int {
    var i = from
    while (i + win <= x.size) { if (toneAmp(x, i, win, freq) > thr) return i; i += 240 }
    return -1
}

/** Измеренная частота по пересечениям нуля (для длинных чистых синусов). */
fun zeroCrossFreq(x: FloatArray, from: Int, len: Int, rate: Int = 48_000): Double {
    var c = 0
    for (i in from + 1 until from + len) if (x[i - 1] < 0 && x[i] >= 0) c++
    return c * rate.toDouble() / len
}

@Suppress("unused") private val keep = sin(0.0)

/** Фабрика, у которой устройство «пропадает»: пока [available] == false, create() бросает исключение. */
internal class FlakySinkFactory(var speed: Double = 10.0) : SinkFactory {
    @Volatile var available = true
    val creates = java.util.concurrent.atomic.AtomicInteger()
    val sinks = java.util.concurrent.CopyOnWriteArrayList<TestSink>()
    override fun outputs() = listOf(OutputDevice("test", "Тест", true))
    override fun create(deviceId: String?): AudioSink {
        creates.incrementAndGet()
        if (!available) throw IllegalStateException("нет устройства")
        return TestSink(speed, 3360, -1).also { sinks += it }
    }
}
