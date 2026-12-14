package com.volna.music.wave.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.tanh

/**
 * Сессионная модель вкуса («контекст сессии»): быстрое обучение по признакам СТИЛЯ, а не по конкретному артисту.
 * Признаки трека — его теги (жанр, настроение, язык…) и «соседство артистов» из графа радио ([RadioGraph.artistSim]):
 * пропуск трека опускает вес всех его тегов и всех близких ему артистов, поэтому скор любого кандидата из того же
 * стиля падает сразу, даже если этот артист в сессии ещё не встречался. Дослушивание/лайк поднимают.
 * Веса затухают по числу событий (λ на событие) и частично переносятся в следующую сессию ([inherit]).
 */
class SessionTaste(private val capPos: Double = 2.0, private val capNeg: Double = 4.0) {
    private val tagW = HashMap<String, Double>()
    private val artW = HashMap<String, Double>()
    /** Растёт при каждом обучении: кэши скоринга ([Scorer]) привязаны к версии. */
    var version = 0
        private set

    val isEmpty: Boolean get() = tagW.isEmpty() && artW.isEmpty()

    /** Событие: [w] > 0 — понравилось, < 0 — не понравилось. Старые веса сначала затухают на [lambda]. */
    fun learn(tags: Map<String, Float>, artistKey: String, w: Double, lambda: Double, lambdaNeg: Double = lambda) {
        decay(tagW, lambda, lambdaNeg); decay(artW, lambda, lambdaNeg)
        for ((t, tw) in tags) {
            val k = tagScale(t)
            if (k > 0.0) tagW.merge(t, w * tw * k) { a, b -> clamp(a + b) }
        }
        artW.merge(artistKey, w) { a, b -> clamp(a + b) }
        version++
    }

    /** Потолок накопления: много дослушиваний не должны делать стиль «непробиваемым» (несколько пропусков разворачивают знак). */
    private fun clamp(x: Double) = x.coerceIn(-capNeg, capPos)

    /** Минус («не нравится») забывается медленнее плюса: случайное дослушивание нелюбимого не должно сразу стирать недавние пропуски. */
    private fun decay(m: HashMap<String, Double>, lambda: Double, lambdaNeg: Double) {
        val it = m.entries.iterator()
        while (it.hasNext()) { val e = it.next(); val v = e.value * (if (e.value < 0) lambdaNeg else lambda); if (abs(v) < 0.02) it.remove() else e.setValue(v) }
    }

    /** Вклад тегов кандидата: Σ вес_сессии(тег) × вес_тега_кандидата. */
    fun tagScore(tags: Map<String, Float>): Double {
        if (tagW.isEmpty()) return 0.0
        var s = 0.0
        for ((t, tw) in tags) { val w = tagW[t] ?: continue; s += w * tw }
        return s
    }

    /** Как [tagScore], но только по жанру и настроению: язык/«вокал» общие у половины каталога и ничего не говорят о близости стиля. */
    fun styleTagScore(tags: Map<String, Float>): Double {
        if (tagW.isEmpty()) return 0.0
        var s = 0.0
        for ((t, tw) in tags) { if (!t.startsWith("genre:") && !t.startsWith("mood:")) continue; val w = tagW[t] ?: continue; s += w * tw }
        return s
    }

    fun tagWeight(tag: String): Double = tagW[tag] ?: 0.0

    /** Артисты с заметным сессионным весом (знак: минус — «уходим»). */
    fun artistWeights(): Map<String, Double> = artW

    /** Сумма по «соседним» артистам: Σ вес_сессии(A) × близость(A, [artistKey]); сам артист не входит (его считает sessionArtist). */
    fun neighbourScore(artistKey: String, sim: (String, String) -> Double): Double {
        var s = 0.0
        for ((a, w) in artW) { if (a == artistKey) continue; val k = sim(a, artistKey); if (k > 0.0) s += w * k }
        return s
    }

    /** Новая сессия: переносим [factor] долю весов прошлой (остальное забывается). */
    fun inherit(from: SessionTaste, factor: Double) {
        for ((k, v) in from.tagW) { val x = v * factor; if (abs(x) >= 0.05) tagW[k] = x }
        for ((k, v) in from.artW) { val x = v * factor; if (abs(x) >= 0.05) artW[k] = x }
        version++
    }

    fun clear() { tagW.clear(); artW.clear(); version++ }

    /** Для хранилища: «t|тег|вес;a|артист|вес». */
    fun serialize(): String =
        (tagW.entries.map { "t\u0001${it.key}\u0001${"%.3f".format(java.util.Locale.US, it.value)}" } +
            artW.entries.map { "a\u0001${it.key}\u0001${"%.3f".format(java.util.Locale.US, it.value)}" }).joinToString("\u0002")

    fun load(raw: String?) {
        tagW.clear(); artW.clear()
        if (raw.isNullOrEmpty()) return
        for (p in raw.split("\u0002")) {
            val f = p.split("\u0001")
            if (f.size != 3) continue
            val v = f[2].toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(-MAX_ABS, MAX_ABS) ?: continue
            if (f[0] == "t") tagW[f[1]] = v else if (f[0] == "a") artW[f[1]] = v
        }
        version++
    }

    companion object {
        private const val MAX_ABS = 10.0
        /** Какие теги описывают «стиль»: жанр — главный, настроение/язык — слабее; служебные (x:live) — нет. */
        fun tagScale(tag: String): Double = when {
            tag.startsWith("genre:") -> 1.0
            tag.startsWith("mood:") -> 0.6
            tag.startsWith("vocal:") -> 0.4
            tag.startsWith("lang:") -> 0.3
            tag.startsWith("act:") -> 0.3
            else -> 0.0
        }

        fun squash(x: Double, scale: Double): Double = tanh(x / max(scale, 1e-6))
    }
}
