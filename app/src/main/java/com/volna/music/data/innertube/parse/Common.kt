package com.volna.music.data.innertube.parse

import com.volna.music.data.innertube.InnertubeLog
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.LikeStatus
import kotlinx.serialization.json.JsonElement

/** Типы страниц (`browseEndpointContextMusicConfig.pageType`). */
internal object PageType {
    const val ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    const val USER_CHANNEL = "MUSIC_PAGE_TYPE_USER_CHANNEL"
    const val LIBRARY_ARTIST = "MUSIC_PAGE_TYPE_LIBRARY_ARTIST"
    const val ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
    const val AUDIOBOOK = "MUSIC_PAGE_TYPE_AUDIOBOOK"
    const val PLAYLIST = "MUSIC_PAGE_TYPE_PLAYLIST"
    const val PODCAST_SHOW = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
    const val TRACK_LYRICS = "MUSIC_PAGE_TYPE_TRACK_LYRICS"
    const val TRACK_RELATED = "MUSIC_PAGE_TYPE_TRACK_RELATED"

    val artistTypes = setOf(ARTIST, USER_CHANNEL, LIBRARY_ARTIST)
    val albumTypes = setOf(ALBUM, AUDIOBOOK)
}

/** Разобранная ссылка browseEndpoint: id + тип страницы (если есть). */
internal data class BrowseLink(val browseId: String, val pageType: String?, val params: String?)

internal fun JsonElement?.browseLink(): BrowseLink? {
    val be = this["browseEndpoint"] ?: return null
    val id = be["browseId"].str ?: return null
    val type = be["browseEndpointContextSupportedConfigs"]["browseEndpointContextMusicConfig"]["pageType"].str
    return BrowseLink(id, type, be["params"].str)
}

/** Ссылка из run'а: `{text, navigationEndpoint:{browseEndpoint}}`. */
internal fun JsonElement?.runBrowseLink(): BrowseLink? = this["navigationEndpoint"].browseLink()

internal fun BrowseLink.isArtist(): Boolean =
    pageType in PageType.artistTypes || (pageType == null && browseId.startsWith("UC"))

internal fun BrowseLink.isAlbum(): Boolean =
    pageType in PageType.albumTypes || (pageType == null && browseId.startsWith("MPRE"))

/** Тип музыкального видео из watchEndpoint: ATV (трек), OMV (клип), UGC (пользовательское)… */
internal fun JsonElement?.musicVideoType(): String? =
    this["watchEndpointMusicSupportedConfigs"]["watchEndpointMusicConfig"]["musicVideoType"].str

internal fun isVideoType(type: String?): Boolean =
    type == "MUSIC_VIDEO_TYPE_OMV" || type == "MUSIC_VIDEO_TYPE_UGC"

private val durationRe = Regex("""^\d{1,3}(:\d{2}){1,2}$""")

internal fun looksLikeDuration(s: String) = durationRe.matches(s.trim())

/** "3:45" -> 225000, "1:02:03" -> 3723000; для «2 ч 29 мин» / «45 мин» тоже работает. */
internal fun parseDurationMs(raw: String?): Long? {
    val s = raw?.trim().orEmpty()
    if (s.isEmpty()) return null
    if (looksLikeDuration(s)) {
        val parts = s.split(":").map { it.toLongOrNull() ?: return null }
        var sec = 0L
        for (p in parts) sec = sec * 60 + p
        return sec * 1000
    }
    val h = Regex("""(\d+)\s*(?:ч|h)""").find(s)?.groupValues?.get(1)?.toLongOrNull()
    val m = Regex("""(\d+)\s*(?:мин|min|m\b)""").find(s)?.groupValues?.get(1)?.toLongOrNull()
    val sec = Regex("""(\d+)\s*(?:сек|sec|s\b)""").find(s)?.groupValues?.get(1)?.toLongOrNull()
    if (h == null && m == null && sec == null) return null
    return (((h ?: 0) * 60 + (m ?: 0)) * 60 + (sec ?: 0)) * 1000
}

private val sizeRe = Regex("""=w\d+-h\d+""")
private val sizeSRe = Regex("""=s\d+""")

/** Самая крупная миниатюра; для googleusercontent дополнительно просим размер побольше. */
internal fun bestThumbnailUrl(thumbs: List<Thumb>, target: Int = 1200): String? {
    val best = thumbs.maxByOrNull { it.width * it.height }?.url ?: return null
    if (!best.contains("googleusercontent.com") && !best.contains("ggpht.com")) return best
    return when {
        sizeRe.containsMatchIn(best) -> best.replace(sizeRe, "=w$target-h$target")
        sizeSRe.containsMatchIn(best) -> best.replace(sizeSRe, "=s$target")
        else -> best
    }
}

internal fun JsonElement?.bestThumbnail(): String? = bestThumbnailUrl(this.thumbnails())

/** Строка подзаголовка, разбитая по « • » на группы run'ов. */
internal fun splitRuns(runs: List<JsonElement>): List<List<JsonElement>> {
    val groups = ArrayList<MutableList<JsonElement>>()
    var cur = ArrayList<JsonElement>()
    for (r in runs) {
        if (r["text"].str?.trim() == "•") {
            groups += cur; cur = ArrayList()
        } else cur += r
    }
    groups += cur
    return groups.filter { it.isNotEmpty() }
}

private val separatorTexts = setOf(",", "&", "и", "×", "x", "/", "feat.", "feat", "ft.", "ft", "&amp;", "with", "при участии", ";")
private val symbolOnlyRe = Regex("""^[^\p{L}\p{N}]+$""")

/**
 * Run-разделитель между исполнителями («, », « & », « × », « feat. »): символьные — всегда, словесные («x», «with», «ft», «и») —
 * только когда run обрамлён пробелами. Голый run «X»/«With»/«Ft» без пробелов — настоящее имя артиста.
 */
internal fun isRunSeparator(raw: String): Boolean {
    val t = raw.trim()
    if (t.isEmpty()) return true
    if (t.lowercase() !in separatorTexts) return false
    return symbolOnlyRe.matches(t) || t != raw
}
private val leadingFeatRe = Regex("""^(feat\.?|ft\.?|при участии|with)\s+""", RegexOption.IGNORE_CASE)
private val nameSplitRe = Regex("""\s*,\s*|\s+&\s+|\s+и\s+|\s+×\s+|\s*;\s*|\s+(?:feat\.?|ft\.?)\s+""", RegexOption.IGNORE_CASE)

/** Имена из текста с несколькими исполнителями: режет «А, Б & В», «feat.»; реальные имена («X», «With») не выбрасывает. */
internal fun splitArtistNames(text: String): List<String> =
    text.trim().replace(leadingFeatRe, "").split(nameSplitRe)
        .map { it.trim().replace(leadingFeatRe, "").trim() }
        .filter { it.isNotEmpty() && !symbolOnlyRe.matches(it) && it.lowercase() != "feat." && it.lowercase() != "ft." }

/** Режет по запятым/«feat.» всегда, а по « & » и « и » — только если уже была запятая или feat (иначе «Simon & Garfunkel» — одно имя). */
internal fun splitPlainArtistNames(text: String): List<String> {
    val t = text.trim()
    val strong = Regex("""\s*,\s*|\s*;\s*|\s+(?:feat\.?|ft\.?)\s+""", RegexOption.IGNORE_CASE)
    return if (strong.containsMatchIn(t) || leadingFeatRe.containsMatchIn(t)) splitArtistNames(t) else listOf(t).filter { it.isNotEmpty() }
}
// английские слова — только целиком: «Interviews» и «Displays» не счётчики
private val statsRe = Regex("""(просмотр|прослуш|воспроизведен|подписчик|нравится|слушател|(?<![a-z])(views|plays|likes|subscribers|listeners)(?![a-z]))""", RegexOption.IGNORE_CASE)
private val typeLabels = setOf(
    "песня", "видео", "клип", "трек", "композиция", "эпизод", "выпуск", "подкаст", "альбом", "сингл", "ep", "плейлист", "исполнитель", "артист",
    "song", "video", "track", "episode", "podcast", "album", "single", "playlist", "artist", "profile", "профиль",
)

internal fun isTypeLabel(text: String) = text.trim().lowercase() in typeLabels
/** Счётчик («12 млн просмотров»): без числа это имя («The Plays», «Просмотр»), а не счётчик. */
internal fun isStats(text: String) = statsRe.containsMatchIn(text) && (text.any { it.isDigit() } || text.trim().lowercase().startsWith("нет ") || text.trim().lowercase().startsWith("no "))
internal fun isYear(text: String) = Regex("""^\d{4}$""").matches(text.trim())

private const val MONTHS = "(янв|фев|мар|апр|мая|май|июн|июл|авг|сен|окт|ноя|дек|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*\\.?"
private val dateRes = listOf(
    Regex("""^\d{1,2} $MONTHS( \d{4}( г\.?)?)?$"""),
    Regex("""^$MONTHS \d{1,2}(, \d{4})?$"""),
    Regex("""^\d+ (секунд|минут|час|дн|ден|недел|месяц|год|лет)\p{L}* назад$"""),
    Regex("""^\d+ (second|minute|hour|day|week|month|year)s? ago$"""),
    Regex("""^(сегодня|вчера|today|yesterday)$"""),
)

/** Дата выпуска подкаста или видео («3 февр. 2025 г.», «2 дня назад»): артистом не становится. */
internal fun isDate(text: String): Boolean {
    val t = text.replace('\u00a0', ' ').replace('\u202f', ' ').trim().lowercase()
    return dateRes.any { it.matches(t) }
}

/** Результат разбора строки подзаголовка «тип • исполнители • альбом • год • длительность». */
internal data class Subtitle(
    val type: String? = null,
    val artists: List<ArtistRef> = emptyList(),
    val album: AlbumRef? = null,
    val year: String? = null,
    val durationText: String? = null,
    val plainGroups: List<String> = emptyList(),
)

/**
 * Разбор набора run'ов. Артисты и альбом берутся по ссылкам (pageType), а не по позициям.
 * Если ссылок нет, исполнитель — первая «неслужебная» группа.
 */
internal fun parseSubtitle(runs: List<JsonElement>, typeFirst: Boolean = false): Subtitle {
    val groups = splitRuns(runs)
    val artists = ArrayList<ArtistRef>()
    var album: AlbumRef? = null
    var year: String? = null
    var duration: String? = null
    var type: String? = null
    val plain = ArrayList<String>()
    var linkedArtists = false
    for ((gi, g) in groups.withIndex()) {
        val gtext = g.joinToString("") { it["text"].str.orEmpty() }.trim()
        val links = g.mapNotNull { r -> r.runBrowseLink()?.let { r to it } }
        when {
            links.any { it.second.isArtist() } -> {
                linkedArtists = true
                for (r in g) {
                    val txt = r["text"].str.orEmpty()
                    val link = r.runBrowseLink()
                    if (link != null && link.isArtist()) artists += ArtistRef(link.browseId, txt)
                    else if (link == null && !isRunSeparator(txt) && !isStats(txt)) splitPlainArtistNames(txt).forEach { artists += ArtistRef(null, it) }
                }
            }
            links.any { it.second.isAlbum() } -> {
                val (r, l) = links.first { it.second.isAlbum() }
                if (album == null) album = AlbumRef(l.browseId, r["text"].str.orEmpty())
            }
            looksLikeDuration(gtext) -> duration = gtext
            isYear(gtext) -> year = gtext
            isDate(gtext) -> {}
            isStats(gtext) -> plain += gtext
            gi == 0 && groups.size > 1 && links.isEmpty() && (typeFirst || isTypeLabel(gtext) || (groups.size >= 3 && looksLikeName(groups[1]))) -> type = gtext
            else -> plain += gtext
        }
    }
    if (!linkedArtists && plain.isNotEmpty()) {
        val name = plain.firstOrNull { !isStats(it) }
        if (name != null) {
            splitPlainArtistNames(name).forEach { artists += ArtistRef(null, it) }
            plain.remove(name)
        }
    }
    return Subtitle(type, artists, album, year, duration, plain)
}

/**
 * Вторая группа похожа на имя исполнителя: тогда незнакомое слово перед ней — это тип («Аудиокнига • Имя • …»).
 * Если дальше альбом, счётчик, год или длительность, то первая группа и есть исполнитель без ссылки
 * («MC ETERNA • Альбом • 2026» в очереди и радио).
 */
private fun looksLikeName(group: List<JsonElement>): Boolean {
    val text = group.joinToString("") { it["text"].str.orEmpty() }.trim()
    val links = group.mapNotNull { it.runBrowseLink() }
    if (links.any { it.isArtist() }) return true
    return links.none { it.isAlbum() } && !looksLikeDuration(text) && !isYear(text) && !isDate(text) && !isStats(text)
}

internal fun mapLikeStatus(s: String?): LikeStatus? = when (s) {
    "LIKE" -> LikeStatus.LIKE
    "DISLIKE" -> LikeStatus.DISLIKE
    "INDIFFERENT" -> LikeStatus.NONE
    else -> null
}

/** Лайк-статус из меню строки (`likeButtonRenderer.likeStatus`), если он там есть. */
internal fun JsonElement?.likeStatusIn(): LikeStatus? =
    mapLikeStatus(this.findFirst("likeStatus").str)

/**
 * Лайк-статус текущего трека из ответа `next`: `playerOverlays.playerOverlayRenderer.actions[].likeButtonRenderer`
 * (`target.videoId` + `likeStatus`). Если рендерер указывает на другой videoId — null.
 */
internal fun parseWatchLikeStatus(root: JsonElement?, videoId: String): LikeStatus? {
    val actions = root["playerOverlays"]["playerOverlayRenderer"]["actions"].list()
    for (a in actions) {
        val r = a["likeButtonRenderer"] ?: continue
        val target = r["target"]["videoId"].str
        if (target != null && target != videoId) continue
        mapLikeStatus(r["likeStatus"].str)?.let { return it }
    }
    return null
}

internal fun BrowseEndpoint?.orNullIfBlank(): BrowseEndpoint? = this?.takeIf { it.browseId.isNotBlank() }

/** Выполнить [block], при исключении записать в лог и вернуть null — парсинг не должен падать. */
internal inline fun <T> safely(what: String, block: () -> T?): T? = try {
    block()
} catch (e: Exception) {
    InnertubeLog.warn("Сбой разбора: $what", e)
    null
}
