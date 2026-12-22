package com.volna.music.desktop.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Копия player/SpectrumAnalyzer.kt из Android-приложения (модуль не зависит от :app). Анализ трёх полос (бас 20–150 Гц, середина 150–2000 Гц, верх 2–12 кГц) по окну из [SIZE] моно-сэмплов:
 * окно Ханна -> FFT radix-2 -> энергия полос -> автогейн (медленный пик на каждую полосу) -> сглаживание
 * (быстрая атака, медленный спад). Все буферы выделены один раз: [process] не аллоцирует. Не потокобезопасен.
 */
internal class SpectrumAnalyzer(val sampleRate: Int) {
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2.0 * PI * it / (SIZE - 1))).toFloat() }
    private val cosT = FloatArray(SIZE / 2) { cos(2.0 * PI * it / SIZE).toFloat() }
    private val sinT = FloatArray(SIZE / 2) { (-sin(2.0 * PI * it / SIZE)).toFloat() }
    private val rev = IntArray(SIZE).also { r ->
        val bits = Integer.numberOfTrailingZeros(SIZE)
        for (i in 0 until SIZE) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    private val binHz = sampleRate.toFloat() / SIZE
    private val bassLo = bin(20f).coerceAtLeast(1)
    private val bassHi = max(bin(150f), bassLo)
    private val midLo = bassHi + 1
    private val midHi = max(bin(2000f), midLo)
    private val trebLo = midHi + 1
    private val trebHi = max(min(bin(12000f), SIZE / 2 - 1), trebLo)

    private fun bin(hz: Float) = (hz / binHz).toInt()

    private var peakBass = 0f
    private var peakMid = 0f
    private var peakTreb = 0f
    private var sBass = 0f
    private var sMid = 0f
    private var sTreb = 0f

    /** Сырые амплитуды полос последнего [process] (для тестов). */
    var rawBass = 0f; private set
    var rawMid = 0f; private set
    var rawTreb = 0f; private set

    /** Кадр анализа: [samples] — минимум [SIZE] моно-сэмплов в диапазоне -1..1; берутся первые [SIZE]. */
    fun process(samples: FloatArray): Levels {
        for (i in 0 until SIZE) {
            re[i] = samples[rev[i]] * window[rev[i]]
            im[i] = 0f
        }
        fft()
        rawBass = bandAmp(bassLo, bassHi)
        rawMid = bandAmp(midLo, midHi)
        rawTreb = bandAmp(trebLo, trebHi)
        return step(rawBass, rawMid, rawTreb)
    }

    /** Тишина: без FFT, значения плавно спадают к нулю. */
    fun processSilence(): Levels {
        rawBass = 0f; rawMid = 0f; rawTreb = 0f
        return step(0f, 0f, 0f)
    }

    private fun step(b: Float, m: Float, t: Float): Levels {
        peakBass = max(b, peakBass * PEAK_DECAY)
        peakMid = max(m, peakMid * PEAK_DECAY)
        peakTreb = max(t, peakTreb * PEAK_DECAY)
        val global = max(peakBass, max(peakMid, peakTreb))
        // полоса нормируется на свой пик, но не глубже 15% от общего пика: тихая полоса не раздувается в шум
        val floor = max(ABS_FLOOR, global * 0.15f)
        sBass = smooth(sBass, level(b, max(peakBass, floor)))
        sMid = smooth(sMid, level(m, max(peakMid, floor)))
        sTreb = smooth(sTreb, level(t, max(peakTreb, floor)))
        return Levels(sBass, sMid, sTreb)
    }

    private fun level(v: Float, denom: Float): Float = (v / denom).coerceIn(0f, 1f).pow(1.2f)

    private fun smooth(prev: Float, target: Float): Float {
        val k = if (target > prev) ATTACK else RELEASE
        val r = prev + (target - prev) * k
        return if (r < 0.005f && target == 0f) 0f else r
    }

    private fun bandAmp(lo: Int, hi: Int): Float {
        var e = 0f
        for (k in lo..hi) e += re[k] * re[k] + im[k] * im[k]
        return sqrt(e) / (SIZE / 4f)
    }

    private fun fft() {
        var len = 2
        while (len <= SIZE) {
            val half = len shr 1
            val step = SIZE / len
            var i = 0
            while (i < SIZE) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]
                    val wi = sinT[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr
                    im[j + half] = im[j] - xi
                    re[j] += xr
                    im[j] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        const val SIZE = 1024
        private const val ATTACK = 0.7f
        private const val RELEASE = 0.15f
        private const val PEAK_DECAY = 0.992f // ~4 с на спад пика при 30 Гц
        private const val ABS_FLOOR = 0.002f
    }
}
