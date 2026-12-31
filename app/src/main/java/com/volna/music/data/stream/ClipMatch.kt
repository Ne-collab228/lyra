package com.volna.music.data.stream

import com.volna.music.data.innertube.parse.findAllValues
import com.volna.music.data.innertube.parse.findFirst
import com.volna.music.data.innertube.parse.get
import com.volna.music.data.innertube.parse.list
import com.volna.music.data.innertube.parse.looksLikeDuration
import com.volna.music.data.innertube.parse.musicVideoType
import com.volna.music.data.innertube.parse.parseDurationMs
import com.volna.music.data.innertube.parse.str
import com.volna.music.data.innertube.parse.text
import com.volna.music.domain.ClipSegment
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import kotlin.math.abs

/*
 * Чем считать клипом трека: разбор ответов `next` (официальная пара «песня ↔ клип») и осторожное сопоставление
 * результатов поиска видео. Правило: лучше не показать клип, чем показать чужой или другую версию. Клип, не
 * совпадающий по длине, показывается (без точной синхронизации), но только после всех точных вариантов.
 */

object ClipTypes {
    const val ATV = "MUSIC_VIDEO_TYPE_ATV"
    const val OMV = "MUSIC_VIDEO_TYPE_OMV"
    private const val UGC = "MUSIC_VIDEO_TYPE_UGC"
    private const val OFFICIAL_SOURCE = "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC"

    /** Трек такого типа сам является видео. ATV — статичная обложка, клипом не считается. */
    val SELF_VIDEO = setOf(OMV, UGC, OFFICIAL_SOURCE)

    /** Допустимая разница длительностей, когда карты времени нет. */
    const val DURATION_TOLERANCE_MS = 3_000L

    /** Границы для неточного клипа, когда длина песни неизвестна. */
    private val UNKNOWN_SONG_RANGE_MS = 45_000L..15 * 60_000L

    /** Неточный клип: не тизер и не часовая запись — от 0,5 до 2,5 длины песни. */
    fun plausibleLength(clipMs: Long, songMs: Long?): Boolean =
        if (songMs == null || songMs <= 0) clipMs in UNKNOWN_SONG_RANGE_MS else clipMs * 2 >= songMs && clipMs * 2 <= songMs * 5
}

/**
 * Найденный клип: какое видео брать и как его время соотносится со временем трека ([loose] — только примерно).
 * [otherVersion] — в названии другая пометка версии: годится, только если звук уверенно совпал.
 * [plain] — клип той же длины, вместо которого играет песня: без совпадения звука идёт как пара без карты времени.
 */
data class ClipCandidate(
    val videoId: String,
    val segments: List<ClipSegment> = emptyList(),
    val loose: Boolean = false,
    val otherVersion: Boolean = false,
    val plain: Boolean = false,
)

/** Что известно о треке из ответа `next`: его тип и официальная пара (приходит не всем, гостю обычно нет). */
data class WatchClipInfo(val selfType: String?, val pair: ClipCandidate?, val selfDurationMs: Long? = null)

object ClipPairs {
    fun parse(root: JsonElement?, videoId: String): WatchClipInfo {
        val panel = root.findFirst("playlistPanelRenderer")
        for (entry in panel["contents"].list()) {
            val wrapper = entry["playlistPanelVideoWrapperRenderer"]
            if (wrapper == null) {
                val r = entry["playlistPanelVideoRenderer"] ?: continue
                if (r["videoId"].str == videoId) return WatchClipInfo(typeOf(r), null, lengthOf(r))
                continue
            }
            val primary = wrapper["primaryRenderer"]["playlistPanelVideoRenderer"] ?: continue
            for (c in wrapper["counterpart"].list()) {
                val other = c["counterpartRenderer"]["playlistPanelVideoRenderer"] ?: continue
                // segmentMap записан как «основной → парный»; если играем парный, стороны меняются местами
                val swapped = when (videoId) {
                    primary["videoId"].str -> false
                    other["videoId"].str -> true
                    else -> continue
                }
                val self = if (swapped) other else primary
                return WatchClipInfo(typeOf(self), pairOf(self, if (swapped) primary else other, c["segmentMap"], swapped), lengthOf(self))
            }
            if (primary["videoId"].str == videoId) return WatchClipInfo(typeOf(primary), null, lengthOf(primary))
        }
        return WatchClipInfo(null, null)
    }

    private fun typeOf(r: JsonElement) = r["navigationEndpoint"]["watchEndpoint"].musicVideoType()

    private fun lengthOf(r: JsonElement) = parseDurationMs(r["lengthText"].text())

    private fun pairOf(self: JsonElement, clip: JsonElement, segmentMap: JsonElement?, swapped: Boolean): ClipCandidate? {
        val id = clip["videoId"].str ?: clip["navigationEndpoint"]["watchEndpoint"]["videoId"].str ?: return null
        if (typeOf(clip) == ClipTypes.ATV) return null
        if (segmentMap == null) {
            // без карты времени точным считаем только клип той же длины, что и песня
            val a = lengthOf(self)
            val b = lengthOf(clip)
            return ClipCandidate(id, loose = a == null || b == null || abs(a - b) > ClipTypes.DURATION_TOLERANCE_MS)
        }
        val raw = segmentMap["segment"].list()
        val segments = raw.mapNotNull { s ->
            val primaryStart = s["primaryVideoStartTimeMilliseconds"].long() ?: return@mapNotNull null
            val otherStart = s["counterpartVideoStartTimeMilliseconds"].long() ?: return@mapNotNull null
            val duration = s["durationMilliseconds"].long() ?: return@mapNotNull null
            ClipSegment(
                trackStartMs = if (swapped) otherStart else primaryStart,
                clipStartMs = if (swapped) primaryStart else otherStart,
                durationMs = duration,
            )
        }
        // карта есть, но прочитать её целиком не вышло — клип официальный, а время только примерное
        return if (segments.isEmpty() || segments.size != raw.size) ClipCandidate(id, loose = true) else ClipCandidate(id, segments)
    }

    private fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.content?.toLongOrNull()
}

/** Строка выдачи поиска видео. */
data class VideoHit(val videoId: String, val title: String, val artists: List<String>, val durationMs: Long?, val type: String?)

object ClipSearch {
    /** Свой разбор (без [com.volna.music.data.innertube.parse.ItemParser]): гостевая выдача не должна трогать лайки. */
    fun parse(root: JsonElement?): List<VideoHit> = root.findAllValues("musicResponsiveListItemRenderer").mapNotNull { r ->
        val cols = r["flexColumns"].list().map { it["musicResponsiveListItemFlexColumnRenderer"]["text"] }
        val watch = r["overlay"].findFirst("watchEndpoint") ?: cols.getOrNull(0).findFirst("watchEndpoint")
        val videoId = r["playlistItemData"]["videoId"].str ?: watch["videoId"].str ?: return@mapNotNull null
        val title = cols.getOrNull(0).text().ifBlank { return@mapNotNull null }
        // «Артист • 10 млн просмотров • 3:20»: артист — первая часть, есть у него ссылка или нет
        val groups = cols.drop(1).joinToString(" • ") { it.text() }.split('•').map { it.trim() }.filter { it.isNotEmpty() }
        val artist = groups.firstOrNull { it.lowercase() !in TYPE_LABELS }
        val fixed = r["fixedColumns"][0]["musicResponsiveListItemFixedColumnRenderer"]["text"].text()
        val duration = fixed.ifBlank { groups.lastOrNull { looksLikeDuration(it) }.orEmpty() }
        VideoHit(videoId, title, listOfNotNull(artist), parseDurationMs(duration), watch.musicVideoType())
    }

    private val TYPE_LABELS = setOf("видео", "video")

    /** Только официальный клип с тем же названием (включая пометки версии) и тем же артистом. */
    private fun sameSong(track: Track, hits: List<VideoHit>): List<VideoHit> {
        val artists = track.artists.map { it.name }
        val primary = artists.firstOrNull() ?: return emptyList()
        val title = ClipTitles.normalize(track.title, artists)
        if (title.isEmpty()) return emptyList()
        return hits.filter { h ->
            h.type == ClipTypes.OMV && h.videoId != track.videoId &&
                ClipTitles.sameArtist(primary, h.artists) &&
                ClipTitles.normalize(h.title, artists + h.artists) == title
        }
    }

    /**
     * Клипы того же артиста с тем же названием без пометок в скобках, но с другой пометкой версии («ДУЛО» и
     * «ДУЛО (ROCK REMIX)»). Сами по себе не подходят: только после совпадения звука.
     */
    fun pickOtherVersion(track: Track, hits: List<VideoHit>): List<VideoHit> {
        val artists = track.artists.map { it.name }
        val primary = artists.firstOrNull() ?: return emptyList()
        val full = ClipTitles.normalize(track.title, artists)
        val base = ClipTitles.normalize(ClipTitles.withoutBrackets(track.title), artists)
        if (base.isEmpty()) return emptyList()
        val duration = track.durationMs
        return hits.filter { h ->
            h.type == ClipTypes.OMV && h.videoId != track.videoId && ClipTitles.sameArtist(primary, h.artists) &&
                ClipTitles.normalize(ClipTitles.withoutBrackets(h.title), artists + h.artists) == base &&
                ClipTitles.normalize(h.title, artists + h.artists) != full &&
                (h.durationMs == null || ClipTypes.plausibleLength(h.durationMs, duration))
        }.sortedBy { h -> if (duration == null || h.durationMs == null) Long.MAX_VALUE else abs(h.durationMs - duration) }
    }

    /** Та же песня и та же длина ±3 с: клип идёт точно в такт. */
    fun pick(track: Track, hits: List<VideoHit>): VideoHit? {
        val duration = track.durationMs ?: return null
        return sameSong(track, hits)
            .filter { h -> h.durationMs != null && abs(h.durationMs - duration) <= ClipTypes.DURATION_TOLERANCE_MS }
            .minByOrNull { abs(it.durationMs!! - duration) }
    }

    /** Та же песня, длина не совпадает, но в разумных пределах; сначала ближайшие по длине. */
    fun pickLoose(track: Track, hits: List<VideoHit>): List<VideoHit> {
        val duration = track.durationMs
        return sameSong(track, hits)
            .filter { h -> h.durationMs == null || ClipTypes.plausibleLength(h.durationMs, duration) }
            .sortedBy { h -> if (duration == null || h.durationMs == null) Long.MAX_VALUE else abs(h.durationMs - duration) }
    }
}

object ClipTitles {
    private val BRACKETS = Regex("""[(\[\{【]([^()\[\]\{\}【】]*)[)\]\}】]""")
    private val SPACES = Regex("""\s+""")

    /** Название без всего, что в скобках. */
    fun withoutBrackets(title: String): String = title.replace(BRACKETS, " ").replace(SPACES, " ").trim()

    /** Слова, которые не меняют запись. Lyric video, visualizer, audio, slowed, remix, live сюда НЕ входят. */
    private const val NOISE =
        """(?:(?:official|original)\s+)?(?:(?:music|hd|4k)\s+)*(?:video|clip|mv|m/v)""" +
            """|official|hd|4k|1080p|(?:(?:digital|hd|4k)\s+)?remaster(?:ed)?(?:\s+(?:in\s+)?(?:hd|4k))?""" +
            """|(?:официальный\s+)?клип|официальное\s+видео|премьера(?:\s+клипа)?|clip officiel|video oficial|videoclip(?:\s+oficial)?"""
    private val NOISE_WHOLE = Regex("(?:$NOISE)")
    private val NOISE_SUFFIX = Regex("""\s*[|\-–—:]\s*(?:$NOISE)(?:[\s,]+(?:19|20)\d{2})?\s*$|\s+official\s+(?:music\s+)?video\s*$""")
    private val YEAR = Regex("""\b(?:19|20)\d{2}\b""")
    private val FEAT_IN_BRACKETS = Regex("""^(?:feat\.?|ft\.?|featuring|при уч\.?)\s.*""")
    private val FEAT_TAIL = Regex("""\s(?:feat\.|feat|ft\.|ft|featuring)\s[^()\[\]\{\}\-–—|]*""")
    private val NOT_WORD = Regex("""[^\p{L}\p{Nd}]+""")

    /** NFKC разворачивает «красивые» буквы (𝙎𝙊𝙇𝙏𝘼 → SOLTA). */
    private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().replace('ё', 'е')

    private fun words(s: String) = s.replace(NOT_WORD, " ").trim()

    fun normalize(title: String, artists: List<String>): String {
        var s = fold(title).replace(FEAT_TAIL, " ")
        s = BRACKETS.replace(s) { m ->
            val inner = m.groupValues[1].trim()
            val bare = inner.replace(YEAR, " ").replace(Regex("""[,.]"""), " ").replace(Regex("""\s+"""), " ").trim()
            if (FEAT_IN_BRACKETS.matches(inner) || (bare.isNotEmpty() && NOISE_WHOLE.matches(bare))) " " else " $inner "
        }
        s = s.trim()
        while (true) {
            val next = s.replace(NOISE_SUFFIX, "").trim()
            if (next == s) break
            s = next
        }
        // «Артист - Название»
        val dash = Regex("""\s[\-–—]\s""").find(s)
        if (dash != null && sameArtistText(s.substring(0, dash.range.first), artists)) s = s.substring(dash.range.last + 1)
        return words(s)
    }

    private fun artistName(s: String) = words(fold(s).replace(Regex("""\s-\stopic$|vevo$"""), ""))

    private fun parts(s: String) = fold(s).split(Regex("""\s*(?:&|,|\sx\s|\sи\s|\sand\s)\s*""")).map(::artistName).filter { it.isNotEmpty() }

    private fun sameArtistText(prefix: String, artists: List<String>): Boolean {
        val p = parts(prefix)
        val all = artists.flatMap { parts(it) + artistName(it) }
        return p.isNotEmpty() && p.all { it in all }
    }

    /** Главный артист трека есть среди артистов видео. Только полные имена: «Queen» не равен «Queens of the Stone Age». */
    fun sameArtist(primary: String, candidates: List<String>): Boolean {
        val p = artistName(primary)
        if (p.isEmpty() || candidates.isEmpty()) return false
        if (candidates.any { artistName(it) == p || p in parts(it) }) return true
        return artistName(candidates.first()) in parts(primary)
    }
}
