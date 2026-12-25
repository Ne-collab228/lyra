package com.volna.music.data.lyrics

import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Track
import java.text.Normalizer
import kotlin.math.abs

/** Что ищем: очищенное название и исполнители. */
data class LyricsQuery(
    val title: String,
    val artists: List<String>,
    val album: String?,
    val durationMs: Long,
)

/** Кандидат из внешней базы. */
data class LyricsCandidate(
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Double?,
    val syncedLrc: String?,
)

/**
 * Подбор чужих таймингов. Чужие тайминги хуже сплошного текста, поэтому совпасть должны и название
 * (пометки версии — slowed, remix, live и т. п. — остаются частью названия), и исполнитель, и длительность.
 */
object LyricsMatcher {
    const val DURATION_TOLERANCE_MS = 3_000L

    /** Слова, из которых состоят «хвосты», не меняющие саму запись. */
    private val NOISE = setOf(
        "official", "officiel", "oficial", "video", "audio", "music", "musicvideo", "lyric", "lyrics", "hd", "hq", "4k",
        "visualizer", "visualiser", "mv", "clip", "explicit", "clean", "remaster", "remastered", "the",
        "клип", "клипа", "официальный", "официальное", "официальная", "аудио", "видео", "текст", "песни", "премьера",
    )
    private val BRACKETS = Regex("""\s*[(\[【]([^()\[\]【】]*)[)\]】]""")
    private val TAIL = Regex("""\s+[-–—|]\s+([^-–—|]+)$""")
    private val FEAT_BRACKET = Regex("""(?i)^\s*(?:feat\.?|ft\.?|featuring)\s+(.+)$""")
    private val FEAT_PLAIN = Regex("""(?i)\s+(?:feat\.|ft\.|featuring)\s+([^()\[\]]+?)(?=\s*[(\[]|\s+[-–—|]\s|$)""")
    private val VERSION = Regex("""(?i)\b(remix|mix|edit|version|live|acoustic|slowed|sped|reverb|instrumental|karaoke|cover|demo|nightcore)\b""")
    private val ARTIST_SPLIT = Regex("""(?i)\s*(?:,|;|&|\+|\s+x\s+|\s+×\s+|\s+and\s+|\s+и\s+|\s+vs\.?\s+|\bfeat\.?\s+|\bft\.?\s+|\bfeaturing\s+)\s*""")
    private val CHANNEL_SUFFIX = Regex("""(?i)(\s*-\s*topic|\s*vevo|\s+official)$""")
    private val DASH = Regex("""\s+[-–—]\s+""")

    private fun isNoise(s: String): Boolean {
        val words = s.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
        return words.any { it in NOISE } && words.all { it in NOISE || it.all(Char::isDigit) }
    }

    /** Название без (Official Video), feat. и подобного; второе значение — найденные приглашённые исполнители. */
    fun cleanTitle(title: String): Pair<String, List<String>> {
        val featured = ArrayList<String>()
        var t = BRACKETS.replace(title) { m ->
            val inner = m.groupValues[1]
            val feat = FEAT_BRACKET.find(inner)?.takeUnless { VERSION.containsMatchIn(inner) }
            when {
                feat != null -> { featured += feat.groupValues[1].trim(); "" }
                isNoise(inner) -> ""
                else -> m.value
            }
        }
        t = FEAT_PLAIN.replace(t) { m ->
            if (VERSION.containsMatchIn(m.groupValues[1])) m.value else { featured += m.groupValues[1].trim(); "" }
        }
        while (true) {
            val m = TAIL.find(t)?.takeIf { isNoise(it.groupValues[1]) } ?: break
            t = t.substring(0, m.range.first)
        }
        t = t.trim()
        return (t.ifEmpty { title.trim() }) to featured
    }

    internal fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase().replace('ё', 'е'), Normalizer.Form.NFD)
            .replace(Regex("""(?<=[a-z])\p{Mn}+"""), "") // é → e, но «й» остаётся «й»
            .let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .replace(Regex("""['’`´]"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()

    /** Все варианты имён: целиком («Simon & Garfunkel») и по частям («A, B»). */
    private fun artistKeys(names: List<String>): Set<String> =
        names.flatMap { n ->
            val name = n.replace(CHANNEL_SUFFIX, "")
            listOf(name) + name.split(ARTIST_SPLIT)
        }.map(::normalize).filter { it.isNotEmpty() }.toSet()

    /** null — по метаданным нельзя надёжно искать (нет названия, исполнителя или длительности). */
    fun query(track: Track): LyricsQuery? {
        val duration = track.durationMs?.takeIf { it > 0 } ?: return null
        var artists = track.artists.map { it.name.replace(CHANNEL_SUFFIX, "").trim() }.filter { it.isNotEmpty() }
        var title = track.title
        // «Исполнитель - Песня» в названии (обычно у клипов).
        DASH.find(title)?.let { dash ->
            val left = title.substring(0, dash.range.first)
            val right = title.substring(dash.range.last + 1)
            val sameArtist = artistKeys(listOf(left)).any { it in artistKeys(artists) }
            if (!isNoise(right) && (sameArtist || track.isVideo)) {
                title = right
                if (!sameArtist) artists = listOf(left.trim()) // название канала — не исполнитель
            }
        }
        val (clean, featured) = cleanTitle(title)
        val all = artists + featured
        if (normalize(clean).isEmpty() || artistKeys(all).isEmpty()) return null
        return LyricsQuery(clean, all, track.album?.title?.takeIf { it.isNotBlank() }, duration)
    }

    private fun matches(q: LyricsQuery, c: LyricsCandidate): Boolean {
        val duration = c.durationSec ?: return false
        if (abs((duration * 1000).toLong() - q.durationMs) > DURATION_TOLERANCE_MS) return false
        val (title, featured) = cleanTitle(c.title)
        if (normalize(title) != normalize(q.title)) return false
        val ours = artistKeys(q.artists)
        return artistKeys(listOf(c.artist) + featured).any { it in ours }
    }

    /** Лучшие тайминги среди подходящих кандидатов: сначала тот же альбом, затем ближайшая длительность. */
    fun pick(q: LyricsQuery, candidates: List<LyricsCandidate>): List<LyricLine>? {
        val album = q.album?.let(::normalize)
        return candidates.asSequence()
            .filter { !it.syncedLrc.isNullOrBlank() && matches(q, it) }
            .sortedWith(
                compareBy<LyricsCandidate> { if (album != null && it.album?.let(::normalize) == album) 0 else 1 }
                    .thenBy { abs((it.durationSec!! * 1000).toLong() - q.durationMs) },
            )
            .map { LrcParser.parse(it.syncedLrc!!) }
            .firstOrNull { lines ->
                lines.count { it.text.isNotBlank() } >= 2 &&
                    lines.first().startMs < lines.last().startMs &&
                    lines.last { it.text.isNotBlank() }.startMs <= q.durationMs + DURATION_TOLERANCE_MS
            }
    }
}
