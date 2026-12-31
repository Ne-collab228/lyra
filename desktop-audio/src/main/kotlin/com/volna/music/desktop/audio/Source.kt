package com.volna.music.desktop.audio

import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs
import kotlin.math.pow

/**
 * Один трек в движке: поток-декодер наполняет кольцо PCM, микшер читает. Поля «читателя» трогает только поток микшера.
 *
 * Перемотка: микшер увеличивает [epoch] и пишет цель; пока [ackEpoch] != [epoch], кольцо считается пустым и
 * микшер его не трогает, а декодер сбрасывает кольцо и перематывает сам. Так не нужны блокировки.
 */
internal class Source(
    val track: EngineTrack,
    startMs: Long,
    private val log: (String) -> Unit,
    id: Int,
    normalizationOn: Boolean,
) {
    val ring = PcmRing(RING_FRAMES)

    // --- общее состояние (volatile) ---
    @Volatile var epoch = 0; private set
    @Volatile private var ackEpoch = -1
    @Volatile private var seekTargetMs = startMs
    @Volatile var eof = false; private set
    @Volatile var error: String? = null; private set
    @Volatile var codec: String? = null; private set
    @Volatile var sampleRateHz: Int? = null; private set
    @Volatile var bitrateKbps: Int? = null; private set
    @Volatile var decoderDurationMs: Long? = null; private set
    @Volatile var fillLimitFrames = 0
    @Volatile private var closed = false

    private val bytesRef = AtomicReference<TrackBytes?>(null)
    private val bytesClosed = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun closeBytes() { if (bytesClosed.compareAndSet(false, true)) runCatching { bytesRef.get()?.close() } }
    @Volatile private var decoderRef: FfmpegDecoder? = null

    // --- состояние читателя (поток микшера) ---
    /** Позиция следующего кадра на чтении, в кадрах 48 кГц от начала трека. */
    var posFrames = startMs * 48
    var playedFrames = 0L
    var starving = true
    var startedEmitted = false
    var natural = false
    /** Дополнительная плавная огибающая (антищелчок): rampG -> rampT. */
    var rampG = 1f
    var rampT = 1f
    var normG = normGain(normalizationOn)
    var normT = normG

    /** Обещанная длина, пока она сходится с длиной самого потока; иначе настоящая (клип вместо песни). */
    val durationMs: Long? get() {
        val promised = track.durationMs ?: return decoderDurationMs
        val real = decoderDurationMs ?: return promised
        return if (real > 0 && abs(real - promised) > DURATION_SLACK_MS) real else promised
    }

    private fun normGain(on: Boolean): Float = if (on && track.gainDb != 0f && !track.gainDb.isNaN()) 10f.pow(track.gainDb / 20f) else 1f

    fun setNormalization(on: Boolean) { normT = normGain(on) }

    private val thread = Thread(::run, "lyra-audio-src-$id").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }

    init { thread.start() }

    // ---------- сторона микшера ----------

    /** Данные доступны читателю (эпоха подтверждена декодером). */
    fun available(): Int = if (ackEpoch == epoch) ring.available() else 0

    /** Эпоха подтверждена и все данные до конца потока лежат в кольце. */
    fun atEnd(): Boolean = ackEpoch == epoch && eof && ring.available() == 0

    /** Декодер упал и в кольце больше нечего играть. */
    fun failed(): Boolean = error != null && available() == 0

    fun ready(): Boolean = ackEpoch == epoch && (ring.available() >= READY_FRAMES || eof || error != null)

    fun read(dst: FloatArray, frames: Int): Int {
        if (ackEpoch != epoch) return 0
        return ring.read(dst, 0, frames)
    }

    fun peek(dst: FloatArray, frames: Int): Int {
        if (ackEpoch != epoch) return 0
        return ring.peek(dst, 0, frames)
    }

    fun seek(ms: Long) {
        posFrames = ms * 48
        starving = true
        eof = false
        seekTargetMs = ms
        epoch++
        LockSupport.unpark(thread)
    }

    /** Вызывается из любого потока: рвёт блокирующие чтения и будит декодер. Потоки/нативы освобождает [join]. */
    fun shutdown() {
        closed = true
        decoderRef?.abort()
        closeBytes()
        LockSupport.unpark(thread)
    }

    fun join(timeoutMs: Long): Boolean {
        thread.join(timeoutMs)
        return !thread.isAlive
    }

    val isAlive: Boolean get() = thread.isAlive

    // ---------- поток-декодер ----------

    private fun run() {
        var dec: FfmpegDecoder? = null
        val t0 = System.nanoTime()
        try {
            val bytes = track.open()
            bytesRef.set(bytes)
            if (closed) { closeBytes(); return }
            dec = FfmpegDecoder(bytes).also { decoderRef = it }
            dec.open()
            val tOpen = System.nanoTime()
            codec = dec.codecName
            sampleRateHz = dec.sampleRateHz
            bitrateKbps = dec.bitrateKbps
            decoderDurationMs = dec.durationMs
            if (closed) return
            decodeLoop(dec, t0, tOpen)
        } catch (e: Throwable) {
            if (!closed) {
                error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                log("source ${track.id}: ошибка: ${error}")
            }
        } finally {
            decoderRef = null
            runCatching { dec?.close() }
            closeBytes()
        }
    }

    private fun decodeLoop(dec: FfmpegDecoder, t0: Long, tOpen: Long) {
        var myEpoch = -1
        var firstData = true
        while (!closed) {
            val e = epoch
            if (e != myEpoch) {
                // новая эпоха: сбросить кольцо, перемотать, подтвердить
                myEpoch = e
                ring.reset()
                eof = false
                val target = seekTargetMs
                if (target > 0 || e > 0) dec.seek(target)
                if (epoch != myEpoch) continue
                ackEpoch = myEpoch
                continue
            }
            if (eof || ring.available() >= fillLimitFrames.coerceAtMost(ring.capacity - 4096)) {
                LockSupport.parkNanos(10_000_000)
                continue
            }
            if (!dec.next()) {
                if (epoch == myEpoch) eof = true
                continue
            }
            if (firstData) {
                firstData = false
                val t = System.nanoTime()
                log("источник: открытие и разбор заголовка ${(tOpen - t0) / 1_000_000} мс, первые данные ещё ${(t - tOpen) / 1_000_000} мс")
            }
            var off = 0
            var left = dec.frames
            while (left > 0 && !closed && epoch == myEpoch) {
                val n = ring.write(dec.buf, off, left)
                if (n == 0) { LockSupport.parkNanos(5_000_000); continue }
                off += n; left -= n
            }
        }
    }

    companion object {
        const val RING_FRAMES = 48_000 * 20
        const val READY_FRAMES = 48_000 / 4
        /** То же, что в общем коде приложения (DURATION_SLACK_MS): модуль звука от него не зависит. */
        const val DURATION_SLACK_MS = 3_000L
    }
}
