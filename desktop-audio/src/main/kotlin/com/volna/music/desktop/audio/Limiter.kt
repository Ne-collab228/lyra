package com.volna.music.desktop.audio

import kotlin.math.abs

/**
 * Предельный лимитер с упреждением (look-ahead) для стерео interleaved: задержка [LOOKAHEAD] кадров,
 * мин-окно по требуемому усилению -> скользящее среднее (плавная атака без щелчков) -> медленный возврат.
 * Гарантирует |y| <= ceiling. Без аллокаций в [process].
 */
internal class Limiter(private val ceiling: Float = 0.97f, releaseMs: Float = 150f, sampleRate: Int = 48_000) {
    private val delay = FloatArray(LOOKAHEAD * 2)
    private val need = FloatArray(LOOKAHEAD + 1) { 1f }
    private val avgRing = FloatArray(LOOKAHEAD + 1) { 1f }
    private var pos = 0
    private var needPos = 0
    private var sum = (LOOKAHEAD + 1).toFloat()
    private var rel = 1f
    private val relStep = 1f / (releaseMs / 1000f * sampleRate)

    /** Минимальное усиление последнего блока (для тестов/диагностики). */
    var minGain = 1f; private set

    fun process(buf: FloatArray, frames: Int) {
        var mg = 1f
        for (f in 0 until frames) {
            val l = buf[f * 2]
            val rr = buf[f * 2 + 1]
            val peak = maxOf(abs(l), abs(rr))
            val nd = if (peak > ceiling) ceiling / peak else 1f
            need[needPos] = nd
            needPos = if (needPos + 1 == need.size) 0 else needPos + 1
            var m = 1f
            for (v in need) if (v < m) m = v
            sum += m - avgRing[needPos]
            avgRing[needPos] = m
            val avg = sum / (LOOKAHEAD + 1)
            rel = minOf(avg, rel + relStep)
            if (rel < mg) mg = rel
            val dl = delay[pos * 2]
            val dr = delay[pos * 2 + 1]
            delay[pos * 2] = l
            delay[pos * 2 + 1] = rr
            pos = if (pos + 1 == LOOKAHEAD) 0 else pos + 1
            buf[f * 2] = (dl * rel).coerceIn(-1f, 1f)
            buf[f * 2 + 1] = (dr * rel).coerceIn(-1f, 1f)
        }
        minGain = mg
    }

    companion object {
        const val LOOKAHEAD = 64
    }
}
