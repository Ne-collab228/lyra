package com.volna.music.wave.core

import com.volna.music.domain.model.Track
import kotlin.math.sqrt

/** Источники разметки тегов (колонка source в track_tag). */
object TagSource {
    const val MOOD_PL = "MOOD_PL"
    const val KEYWORD = "KEYWORD"
    const val RADIO_PROP = "RADIO_PROP"
    const val SCRIPT = "SCRIPT"
    const val ARTIST_LANG = "ARTIST_LANG"
    /** Теги артиста, перенесённые на его неразмеченные треки. */
    const val ARTIST_PROP = "ARTIST_PROP"
    /** Жанровые теги, выведенные для трека без тегов из его соседей по графу радио. */
    const val GRAPH_PROP = "GRAPH_PROP"
}

/** Карта тегов трека с закэшированной нормой (косинус считается для каждого кандидата × каждого пропуска — норма не пересчитывается). */
class TagMap(private val d: Map<String, Float>) : Map<String, Float> by d {
    val norm: Double by lazy(LazyThreadSafetyMode.NONE) { Tags.computeNorm(d) }
}

object Tags {
    const val MOOD_ENERGETIC = "mood:energetic"
    const val MOOD_HAPPY = "mood:happy"
    const val MOOD_CALM = "mood:calm"
    const val MOOD_SAD = "mood:sad"
    const val ACT_WAKE_UP = "act:wake_up"
    const val ACT_ROAD = "act:road"
    const val ACT_WORK = "act:work"
    const val ACT_WORKOUT = "act:workout"
    const val ACT_SLEEP = "act:sleep"
    const val LANG_RU = "lang:ru"
    const val LANG_FOREIGN = "lang:foreign"
    const val INSTRUMENTAL = "vocal:instrumental"
    const val LIVE = "x:live"
    const val REMIX = "x:remix"
    /** Сезонные хиты (рождественская классика и т.п.): уместны только в контексте, где их уже слушали. */
    const val SEASONAL = "x:seasonal"

    /** (valence, energy) для настроений — таблица 2.2. */
    val moodPoint: Map<String, Pair<Double, Double>> = mapOf(
        MOOD_CALM to (0.5 to 0.2),
        MOOD_SAD to (0.15 to 0.25),
        MOOD_HAPPY to (0.85 to 0.7),
        MOOD_ENERGETIC to (0.6 to 0.9),
    )

    fun isMood(tag: String) = tag.startsWith("mood:")
    /** Теги, которые распространяются по радио (настроение/занятие/жанр/«без слов»). */
    fun isPropagatable(tag: String) = tag.startsWith("mood:") || tag.startsWith("act:") || tag.startsWith("genre:") || tag == INSTRUMENTAL

    /** Вес измерения в сходстве: язык и «вокал» — слабые признаки близости (иначе все латинские треки «похожи»). */
    private fun scale(tag: String): Float = when {
        tag.startsWith("lang:") -> 0.3f
        tag.startsWith("vocal:") -> 0.5f
        tag.startsWith("x:") -> 0.3f
        else -> 1f
    }

    fun cosine(a: Map<String, Float>, b: Map<String, Float>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val (small, big) = if (a.size <= b.size) a to b else b to a
        var dot = 0.0
        for ((k, v) in small) {
            val w = big[k] ?: continue
            val sc = scale(k)
            dot += (v * sc) * (w * sc)
        }
        if (dot == 0.0) return 0.0
        val na = norm(a)
        val nb = norm(b)
        return if (na == 0.0 || nb == 0.0) 0.0 else dot / (na * nb)
    }

    private fun norm(m: Map<String, Float>): Double {
        if (m is TagMap) return m.norm
        return computeNorm(m)
    }

    internal fun computeNorm(m: Map<String, Float>): Double {
        var s = 0.0
        for ((k, v) in m) { val x = v * scale(k); s += x * x }
        return sqrt(s)
    }

    /** Сумма по тегам, потолок 1 (для тегов, пришедших из нескольких источников). */
    fun merge(entries: List<TagEntry>): Map<String, Float> = TagMap(mergeRaw(entries))

    private fun mergeRaw(entries: List<TagEntry>): Map<String, Float> {
        val out = HashMap<String, Float>()
        for (e in entries) {
            val old = out[e.tag] ?: 0f
            // «без слов» — noisy-or признаков (спецификация 2.2), остальные теги — сумма с потолком 1
            out[e.tag] = if (e.tag == INSTRUMENTAL) 1f - (1f - old) * (1f - e.weight) else (old + e.weight).coerceAtMost(1f)
        }
        return out
    }
}

data class TagEntry(val tag: String, val source: String, val weight: Float)

/** Всё, что движок знает о треке для ранжирования. Создаётся эвристиками [TagHeuristics] и обогащается пропагацией. */
data class TrackMeta(
    val track: Track,
    val artistKey: String,
    val artistName: String,
    val albumId: String?,
    val normKey: String,
    val year: Int?,
    val tagEntries: List<TagEntry>,
    val isRemix: Boolean,
    val isLive: Boolean,
    val fetchedAt: Long,
) {
    val videoId: String get() = track.videoId
    val tags: Map<String, Float> by lazy(LazyThreadSafetyMode.NONE) { Tags.merge(tagEntries) }

    /** Оценка энергии по тегам настроения (null — настроение неизвестно). */
    val energy: Double? by lazy(LazyThreadSafetyMode.NONE) { moodMean { it.second } }
    val valence: Double? by lazy(LazyThreadSafetyMode.NONE) { moodMean { it.first } }
    val hasMoodTags: Boolean get() = tags.keys.any { Tags.isMood(it) }
    val instrumental: Float get() = tags[Tags.INSTRUMENTAL] ?: 0f
    val ruConf: Float get() = tags[Tags.LANG_RU] ?: 0f

    private fun moodMean(sel: (Pair<Double, Double>) -> Double): Double? {
        var sum = 0.0
        var wsum = 0.0
        for ((t, w) in tags) {
            val p = Tags.moodPoint[t] ?: continue
            sum += sel(p) * w
            wsum += w
        }
        return if (wsum <= 0.0) null else sum / wsum
    }

    fun withExtraTags(extra: List<TagEntry>): TrackMeta = copy(tagEntries = tagEntries + extra)
}

enum class CandSource {
    LIB, R_TRK, R_ART, SIM_ART, HOME, MOOD, NEW, CHART, SEED;
}

/** Кандидат в пуле. */
data class Candidate(
    val meta: TrackMeta,
    val source: CandSource,
    val seedKey: String? = null,
    val fetchedAt: Long = 0,
    /** 0..1: позиция в чарте/в радио (чем выше, тем лучше). */
    val prior: Float = 0.5f,
    /** Порядок в выдаче seed-радио (для «ближайших»); меньше — ближе. */
    val seedOrder: Int = Int.MAX_VALUE,
    /** Другие радио/related, в выдачу которых этот трек тоже попал (только в памяти): членство в нескольких радио любимого — сильный сигнал. */
    val seeds: Set<String> = emptySet(),
) {
    val videoId: String get() = meta.videoId
}
