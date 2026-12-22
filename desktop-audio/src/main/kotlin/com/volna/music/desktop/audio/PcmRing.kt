package com.volna.music.desktop.audio

import java.util.concurrent.atomic.AtomicLong

/**
 * Кольцевой буфер interleaved-стерео (float) один писатель / один читатель без блокировок.
 * [reset] вызывает только писатель и только когда читатель гарантированно не трогает буфер (см. эпохи в [Source]).
 */
internal class PcmRing(capacityFrames: Int) {
    private val cap = Integer.highestOneBit((maxOf(capacityFrames, 1024) - 1) shl 1)
    private val mask = cap - 1
    private val data = FloatArray(cap * 2)
    private val w = AtomicLong(0)
    private val r = AtomicLong(0)

    val capacity: Int get() = cap

    fun available(): Int = (w.get() - r.get()).toInt()
    fun free(): Int = cap - available()

    /** Писатель. Записывает не больше [free]; возвращает число записанных кадров. */
    fun write(src: FloatArray, off: Int, frames: Int): Int {
        val n = minOf(frames, free())
        if (n <= 0) return 0
        val wi = w.get()
        val start = (wi and mask.toLong()).toInt()
        val first = minOf(n, cap - start)
        System.arraycopy(src, off * 2, data, start * 2, first * 2)
        if (n > first) System.arraycopy(src, (off + first) * 2, data, 0, (n - first) * 2)
        w.lazySet(wi + n)
        return n
    }

    /** Читатель. Копирует до [frames] кадров и продвигает чтение. */
    fun read(dst: FloatArray, off: Int, frames: Int): Int {
        val n = minOf(frames, available())
        if (n <= 0) return 0
        copyOut(dst, off, n)
        r.lazySet(r.get() + n)
        return n
    }

    /** Читатель. Копирует без продвижения. */
    fun peek(dst: FloatArray, off: Int, frames: Int): Int {
        val n = minOf(frames, available())
        if (n > 0) copyOut(dst, off, n)
        return n
    }

    private fun copyOut(dst: FloatArray, off: Int, n: Int) {
        val ri = r.get()
        val start = (ri and mask.toLong()).toInt()
        val first = minOf(n, cap - start)
        System.arraycopy(data, start * 2, dst, off * 2, first * 2)
        if (n > first) System.arraycopy(data, 0, dst, (off + first) * 2, (n - first) * 2)
    }

    fun reset() { r.set(w.get()) }
}
