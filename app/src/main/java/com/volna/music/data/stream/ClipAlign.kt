package com.volna.music.data.stream

import com.volna.music.domain.ClipSegment
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Где в клипе начинается песня: сравнение их звука. Без Android и без сети.
 *
 * Признаки — энергии полос 80–3600 Гц каждые 20 мс за вычетом среднего за секунду: остаются удары и смены нот,
 * а громкость, эквалайзер и кодек не влияют. Окна песни ищутся во всём клипе взаимной корреляцией, из найденных
 * сдвигов выбирается цепочка с наименьшим числом переключений (вставка или вырез в клипе меняют сдвиг).
 * Не та же запись (концерт, другая версия) — корреляция низкая, ответа нет.
 */

/** Признаки звука: [frames] кадров по [AudioPrint.BANDS] значений подряд в [data]. */
class AudioPrint(val data: FloatArray, val frames: Int) {
    val durationMs: Long get() = frames.toLong() * FRAME_MS

    companion object {
        const val BANDS = 10
        const val FRAME_MS = 20
    }
}

/** Собирает [AudioPrint] из моно PCM, поступающего кусками. Звук целиком нигде не копится. */
class AudioPrintBuilder(sampleRate: Int) {
    private val step = sampleRate.toDouble() / RATE
    private var sum = 0.0
    private var room = step

    private val window = FloatArray(WINDOW)
    private var filled = 0
    private val hann = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }
    private val re = FloatArray(WINDOW)
    private val im = FloatArray(WINDOW)
    private val cosTable = FloatArray(WINDOW / 2) { cos(2 * PI * it / WINDOW).toFloat() }
    private val sinTable = FloatArray(WINDOW / 2) { sin(2 * PI * it / WINDOW).toFloat() }

    /** Границы полос в бинах спектра, по логарифмической шкале. */
    private val edges = IntArray(AudioPrint.BANDS + 1) {
        (LOW_HZ * (HIGH_HZ / LOW_HZ).pow(it.toDouble() / AudioPrint.BANDS) * WINDOW / RATE).roundToInt()
    }

    private var energy = FloatArray(1024 * AudioPrint.BANDS)
    var frames = 0
        private set

    fun add(samples: FloatArray, count: Int) {
        for (i in 0 until count) {
            // передискретизация усреднением: каждый входной отсчёт делится между соседними выходными
            val v = samples[i].toDouble()
            var rest = 1.0
            while (rest >= room) {
                sum += v * room
                rest -= room
                push((sum / step).toFloat())
                sum = 0.0
                room = step
            }
            sum += v * rest
            room -= rest
        }
    }

    private fun push(sample: Float) {
        window[filled++] = sample
        if (filled < WINDOW) return
        frame()
        System.arraycopy(window, HOP, window, 0, WINDOW - HOP)
        filled = WINDOW - HOP
    }

    private fun frame() {
        for (i in 0 until WINDOW) {
            re[i] = window[i] * hann[i]
            im[i] = 0f
        }
        fft()
        if ((frames + 1) * AudioPrint.BANDS > energy.size) energy = energy.copyOf(energy.size * 2)
        for (b in 0 until AudioPrint.BANDS) {
            var e = 0f
            for (k in edges[b] until max(edges[b + 1], edges[b] + 1)) e += re[k] * re[k] + im[k] * im[k]
            energy[frames * AudioPrint.BANDS + b] = e
        }
        frames++
    }

    private fun fft() {
        var j = 0
        for (i in 1 until WINDOW) {
            var bit = WINDOW shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= WINDOW) {
            val stride = WINDOW / len
            var start = 0
            while (start < WINDOW) {
                for (k in 0 until len / 2) {
                    val wr = cosTable[k * stride]
                    val wi = -sinTable[k * stride]
                    val a = start + k
                    val b = a + len / 2
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                }
                start += len
            }
            len = len shl 1
        }
    }

    fun build(): AudioPrint {
        val bands = AudioPrint.BANDS
        var top = 0f
        for (i in 0 until frames * bands) top = max(top, energy[i])
        // порог относительно самого громкого места: шум в тишине не превращается в «события»
        val floor = max(top * 1e-6f, 1e-9f)
        val logs = FloatArray(frames * bands) { ln(energy[it] + floor) }
        val out = FloatArray(frames * bands)
        for (b in 0 until bands) {
            var total = 0.0
            var from = 0
            var to = 0
            for (t in 0 until frames) {
                while (to < min(frames, t + MEAN_HALF + 1)) total += logs[to++ * bands + b]
                while (from < t - MEAN_HALF) total -= logs[from++ * bands + b]
                out[t * bands + b] = logs[t * bands + b] - (total / (to - from)).toFloat()
            }
        }
        return AudioPrint(out, frames)
    }

    private companion object {
        const val RATE = 8_000
        const val WINDOW = 512
        /** 20 мс. */
        const val HOP = 160
        const val LOW_HZ = 80.0
        const val HIGH_HZ = 3_600.0
        /** Половина окна среднего, кадров. */
        const val MEAN_HALF = 25
    }
}

/**
 * Найденное соответствие: участки по порядку, покрывают всю песню; [score] — средняя схожесть найденного (0..1),
 * [covered] — какая доля песни (из того, что помещается в клип) нашлась.
 */
class ClipAlignment(val segments: List<ClipSegment>, val score: Float, val covered: Float = 1f)

object ClipAlign {
    private const val BANDS = AudioPrint.BANDS
    private const val FRAME_MS = AudioPrint.FRAME_MS

    /** Окно песни для поиска по всему клипу и его шаг, кадров. */
    private const val WINDOW = 300
    private const val STEP = 200
    private const val MAX_WINDOWS = 48

    /** Участок цепочки и окружение, по которому он оценивается. */
    private const val BLOCK = 25
    private const val CONTEXT = 50

    /** Схожесть, ниже которой считаем, что в этом месте не та запись. */
    private const val MATCH = 0.35f
    private const val SWITCH_PENALTY = 1.5f
    private const val MAX_CANDIDATES = 12
    private const val MIN_RUN = 8

    /** Уверенность: доля песни, найденная в клипе, средняя схожесть найденного и наименьшая найденная длина. */
    private const val MIN_COVERED = 0.6f
    private const val MIN_SCORE = 0.5f
    private const val MIN_COVERED_MS = 20_000L

    private class Peak(val lag: Int, val score: Float)

    /** null — уверенности нет (другая запись, слишком мало общего). [check] зовётся между шагами: отмена. */
    fun align(song: AudioPrint, clip: AudioPrint, check: () -> Unit = {}): ClipAlignment? {
        if (song.frames < WINDOW * 2 || clip.frames < WINDOW * 2) return null
        val s = Matcher(song, clip)
        val lags = candidates(s, check)
        if (lags.isEmpty()) return null

        val blocks = song.frames / BLOCK
        val scores = Array(blocks) { b ->
            check()
            val from = max(0, b * BLOCK - CONTEXT)
            val to = min(song.frames, (b + 1) * BLOCK + CONTEXT)
            FloatArray(lags.size) { s.similarity(from, to, lags[it]) }
        }
        val path = chain(scores, lags.size)

        // участки с одним сдвигом; короткие случайные совпадения отбрасываются
        val runs = ArrayList<IntArray>() // начало и конец в участках, сдвиг в кадрах
        var b = 0
        while (b < blocks) {
            val state = path[b]
            var end = b + 1
            while (end < blocks && path[end] == state) end++
            if (state >= 0 && end - b >= MIN_RUN) {
                val last = runs.lastOrNull()
                if (last != null && abs(last[2] - lags[state]) <= 3) last[1] = end else runs += intArrayOf(b, end, lags[state])
            }
            b = end
        }
        if (runs.isEmpty()) return null

        var covered = 0
        var possible = 0
        var total = 0f
        for (run in runs) for (i in run[0] until run[1]) {
            val state = path[i].coerceAtLeast(0)
            total += scores[i][state]
            covered++
        }
        // из участков песни, где вообще есть что сравнивать (не тишина)
        for (i in 0 until blocks) if (!s.silent(i * BLOCK, (i + 1) * BLOCK)) possible++
        val coveredMs = covered.toLong() * BLOCK * FRAME_MS
        val score = total / covered
        // клип короче песни: спрашиваем долю от того, что в нём помещается
        val reachable = min(possible, clip.frames / BLOCK)
        if (coveredMs < MIN_COVERED_MS || covered < reachable * MIN_COVERED || score < MIN_SCORE) return null

        val starts = LongArray(runs.size)
        for (i in 1 until runs.size) starts[i] = (runs[i - 1][1] + runs[i][0]).toLong() * BLOCK * FRAME_MS / 2
        val segments = runs.indices.map { i ->
            val run = runs[i]
            val lagMs = s.refineMs(run[0] * BLOCK, run[1] * BLOCK, run[2])
            val end = if (i + 1 < runs.size) starts[i + 1] else song.durationMs
            ClipSegment(trackStartMs = starts[i], clipStartMs = starts[i] + lagMs, durationMs = end - starts[i])
        }
        return ClipAlignment(segments, score, (covered.toFloat() / max(1, reachable)).coerceAtMost(1f))
    }

    /**
     * Какие сдвиги (время клипа минус время песни, в кадрах) вообще проверять: по три лучших места каждого окна песни
     * во всём клипе, затем самые поддержанные. Ищем с шагом 40 мс (вчетверо дешевле), уточняем по 20 мс.
     */
    private fun candidates(fine: Matcher, check: () -> Unit): IntArray {
        val coarse = Matcher(halve(fine.song), halve(fine.clip))
        val window = WINDOW / 2
        val peaks = ArrayList<Pair<Int, Peak>>() // начало окна в кадрах 20 мс
        // у длинной песни окна реже: не больше [MAX_WINDOWS], чтобы расчёт не рос квадратично
        val step = max(STEP / 2, (coarse.song.frames - window) / MAX_WINDOWS)
        var from = 0
        while (from + window <= coarse.song.frames) {
            check()
            if (!coarse.silent(from, from + window)) {
                val first = -from
                val last = coarse.clip.frames - (from + window)
                if (last >= first) {
                    val line = FloatArray(last - first + 1) { coarse.similarity(from, from + window, first + it) }
                    repeat(3) {
                        var best = 0
                        for (i in line.indices) if (line[i] > line[best]) best = i
                        if (line[best] >= MATCH) peaks += from * 2 to Peak((first + best) * 2, line[best])
                        for (i in max(0, best - 12)..min(line.size - 1, best + 12)) line[i] = -1f
                    }
                }
            }
            from += step
        }
        // поддержка сдвига: сколько окон на нём похожи (точно, по 20 мс)
        val chosen = ArrayList<Int>()
        val support = ArrayList<Float>()
        for ((start, peak) in peaks.sortedByDescending { it.second.score }) {
            check()
            var lag = peak.lag
            var best = -1f
            for (d in peak.lag - 3..peak.lag + 3) {
                val v = fine.similarity(start, min(fine.song.frames, start + WINDOW), d)
                if (v > best) {
                    best = v
                    lag = d
                }
            }
            if (chosen.any { abs(it - lag) <= 5 }) continue
            var sum = 0f
            var t = 0
            while (t + WINDOW <= fine.song.frames) {
                val v = fine.similarity(t, t + WINDOW, lag)
                if (v >= MATCH) sum += v
                t += STEP
            }
            if (sum <= 0f && best < MATCH) continue
            chosen += lag
            support += max(sum, best)
        }
        return chosen.indices.sortedByDescending { support[it] }.take(MAX_CANDIDATES).map { chosen[it] }.toIntArray()
    }

    /** Цепочка сдвигов по участкам песни (−1 — не совпадает ничего): переключение стоит [SWITCH_PENALTY]. */
    private fun chain(scores: Array<FloatArray>, count: Int): IntArray {
        val states = count + 1 // последнее — «нет совпадения»
        var total = FloatArray(states)
        val back = Array(scores.size) { IntArray(states) }
        for ((i, row) in scores.withIndex()) {
            var best = 0
            for (k in 1 until states) if (total[k] > total[best]) best = k
            val next = FloatArray(states)
            for (k in 0 until states) {
                val gain = if (k < count) row[k] - MATCH else 0f
                val jump = total[best] - SWITCH_PENALTY
                if (i == 0 || total[k] >= jump) {
                    next[k] = total[k] + gain
                    back[i][k] = k
                } else {
                    next[k] = jump + gain
                    back[i][k] = best
                }
            }
            total = next
        }
        var state = 0
        for (k in 1 until states) if (total[k] > total[state]) state = k
        val path = IntArray(scores.size)
        for (i in scores.indices.reversed()) {
            path[i] = if (state < count) state else -1
            state = back[i][state]
        }
        return path
    }

    private fun halve(print: AudioPrint): AudioPrint {
        val frames = print.frames / 2
        return AudioPrint(FloatArray(frames * BANDS) {
            val t = it / BANDS
            val b = it % BANDS
            (print.data[2 * t * BANDS + b] + print.data[(2 * t + 1) * BANDS + b]) * 0.5f
        }, frames)
    }

    private class Matcher(val song: AudioPrint, val clip: AudioPrint) {
        private val songEnergy = energies(song)
        private val clipEnergy = energies(clip)

        private fun energies(p: AudioPrint): DoubleArray {
            val sums = DoubleArray(p.frames + 1)
            for (t in 0 until p.frames) {
                var e = 0f
                for (b in 0 until BANDS) e += p.data[t * BANDS + b].let { it * it }
                sums[t + 1] = sums[t] + e
            }
            return sums
        }

        /** Почти ничего не происходит: сравнивать нечего. */
        fun silent(from: Int, to: Int) = songEnergy[to] - songEnergy[from] < (to - from) * BANDS * 0.01

        /** Нормированная корреляция кадров песни [from, to) с клипом, сдвинутым на [lag]; вне клипа — не совпадает. */
        fun similarity(from: Int, to: Int, lag: Int): Float {
            val a = max(from, -lag)
            val b = min(to, clip.frames - lag)
            // меньше половины участка внутри клипа — считать нечего
            if (b - a < (to - from) / 2 || b <= a) return 0f
            val x = song.data
            val y = clip.data
            var i = a * BANDS
            var j = (a + lag) * BANDS
            val end = b * BANDS
            var dot = 0f
            while (i < end) dot += x[i++] * y[j++]
            val norm = sqrt((songEnergy[b] - songEnergy[a]) * (clipEnergy[b + lag] - clipEnergy[a + lag]))
            return if (norm <= 1e-6) 0f else (dot / norm).toFloat()
        }

        /** Сдвиг участка в миллисекундах с точностью лучше кадра (парабола по соседним значениям). */
        fun refineMs(from: Int, to: Int, lag: Int): Long {
            var best = lag
            var top = -2f
            for (d in lag - 2..lag + 2) {
                val v = similarity(from, to, d)
                if (v > top) {
                    top = v
                    best = d
                }
            }
            val left = similarity(from, to, best - 1)
            val right = similarity(from, to, best + 1)
            val curve = left - 2 * top + right
            val shift = if (curve < 0f) (0.5f * (left - right) / curve).coerceIn(-0.5f, 0.5f) else 0f
            return ((best + shift) * FRAME_MS).roundToInt().toLong()
        }
    }
}
