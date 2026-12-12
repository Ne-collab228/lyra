package com.volna.music.data.innertube.parse

import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.JsonElement

/** Парсинг отдельных элементов (строк списков, карточек, элементов очереди). */
internal object ItemParser {

    private const val EXPLICIT_ICON = "MUSIC_EXPLICIT_BADGE"

    /** Контекст, подставляемый в элементы, у которых нет собственных данных (страницы альбома/артиста). */
    data class Defaults(
        val artists: List<ArtistRef> = emptyList(),
        val album: AlbumRef? = null,
        val thumbnailUrl: String? = null,
        val likeStatus: LikeStatus = LikeStatus.NONE,
        val year: String? = null,
    )

    /** Статус из меню строки; реально распарсенный (не дефолт) уходит в [LikeSink] — единое хранилище лайков. */
    private fun likeOf(videoId: String, menu: JsonElement?, d: Defaults): LikeStatus {
        val parsed = menu.likeStatusIn()
        if (parsed != null) LikeSink.report(videoId, parsed)
        return parsed ?: d.likeStatus
    }

    private fun isExplicit(r: JsonElement?): Boolean =
        r["badges"].list().any { it.findFirst("iconType").str == EXPLICIT_ICON }

    /** Элемент очереди `next`: playlistPanelVideoRenderer. */
    fun parsePanelVideo(r: JsonElement, d: Defaults = Defaults()): Track? {
        val videoId = r["videoId"].str ?: r["navigationEndpoint"]["watchEndpoint"]["videoId"].str ?: return null
        val title = r["title"].text().ifBlank { return null }
        val sub = parseSubtitle(r["longBylineText"].runs().ifEmpty { r["shortBylineText"].runs() })
        val duration = parseDurationMs(r["lengthText"].text().ifBlank { null })
        val type = r["navigationEndpoint"]["watchEndpoint"].musicVideoType()
        return Track(
            videoId = videoId,
            title = title,
            artists = sub.artists.ifEmpty { d.artists },
            album = sub.album ?: d.album,
            durationMs = duration,
            thumbnailUrl = r["thumbnail"].bestThumbnail() ?: d.thumbnailUrl,
            isExplicit = isExplicit(r),
            isVideo = isVideoType(type),
            setVideoId = r["playlistSetVideoId"].str,
            likeStatus = likeOf(videoId, r["menu"], d),
        )
    }

    /** Из элемента `contents[]` очереди (с учётом playlistPanelVideoWrapperRenderer). */
    fun parsePanelEntry(entry: JsonElement, d: Defaults = Defaults()): Track? {
        entry["playlistPanelVideoRenderer"]?.let { return parsePanelVideo(it, d) }
        entry["playlistPanelVideoWrapperRenderer"]["primaryRenderer"]["playlistPanelVideoRenderer"]?.let { return parsePanelVideo(it, d) }
        return null
    }

    private fun videoIdOfRow(r: JsonElement): String? =
        r["playlistItemData"]["videoId"].str
            ?: r["overlay"].findFirst("watchEndpoint")["videoId"].str
            ?: r["flexColumns"][0]["musicResponsiveListItemFlexColumnRenderer"]["text"].runs().firstNotNullOfOrNull {
                it["navigationEndpoint"]["watchEndpoint"]["videoId"].str
            }
            ?: r["navigationEndpoint"]["watchEndpoint"]["videoId"].str

    /** musicResponsiveListItemRenderer → BrowseItem (трек / артист / альбом / плейлист). */
    fun parseResponsiveRow(r: JsonElement, d: Defaults = Defaults()): BrowseItem? {
        val cols = r["flexColumns"].list().map { it["musicResponsiveListItemFlexColumnRenderer"]["text"] }
        val title = cols.getOrNull(0).text().ifBlank { return null }
        // Строка с собственной browse-ссылкой и без playlistItemData — артист/альбом/плейлист, а не трек.
        val videoId = if (r["navigationEndpoint"].browseLink() != null && r["playlistItemData"]["videoId"].str == null) null else videoIdOfRow(r)
        val subRuns = cols.drop(1).flatMapIndexed { i, c ->
            // Колонки склеиваем через « • », чтобы парсер подзаголовка видел границы.
            val runs = c.runs()
            if (i == 0 || runs.isEmpty()) runs else listOf(sepRun()) + runs
        }
        val thumb = r["thumbnail"].bestThumbnail()
        if (videoId != null) {
            val sub = parseSubtitle(subRuns)
            val fixed = r["fixedColumns"][0]["musicResponsiveListItemFixedColumnRenderer"]["text"].text()
            val duration = parseDurationMs(fixed.ifBlank { sub.durationText })
            val wp = r["overlay"].findFirst("watchEndpoint")
            val type = (wp ?: r["flexColumns"][0].findFirst("watchEndpoint")).musicVideoType()
            return BrowseItem.TrackItem(
                Track(
                    videoId = videoId,
                    title = title,
                    artists = sub.artists.ifEmpty { d.artists },
                    album = sub.album ?: d.album,
                    durationMs = duration,
                    thumbnailUrl = thumb ?: d.thumbnailUrl,
                    isExplicit = isExplicit(r),
                    isVideo = isVideoType(type),
                    setVideoId = r["playlistItemData"]["playlistSetVideoId"].str,
                    likeStatus = likeOf(videoId, r["menu"], d),
                ),
            )
        }
        val link = r["navigationEndpoint"].browseLink()
            ?: r["flexColumns"][0]["musicResponsiveListItemFlexColumnRenderer"]["text"].runs().firstNotNullOfOrNull { it.runBrowseLink() }
        if (link != null) {
            return navItem(link, title, subRuns, thumb, d)
        }
        val plId = r["overlay"].findFirst("watchPlaylistEndpoint")["playlistId"].str
        if (plId != null) return BrowseItem.PlaylistItem(PlaylistSummary(plId, title, subRuns.text(), thumb))
        return null
    }

    /** musicTwoRowItemRenderer → BrowseItem. */
    fun parseTwoRow(r: JsonElement, d: Defaults = Defaults()): BrowseItem? {
        val title = r["title"].text().ifBlank { return null }
        val subRuns = r["subtitle"].runs()
        val thumb = r["thumbnailRenderer"].bestThumbnail()
        return parseNav(r["navigationEndpoint"] ?: r["title"].runs().firstOrNull()?.get("navigationEndpoint"), title, subRuns, thumb, r, d)
    }

    /** musicMultiRowListItemRenderer (выпуски подкастов) → трек. */
    fun parseMultiRow(r: JsonElement): BrowseItem? {
        val title = r["title"].text().ifBlank { return null }
        val we = r["onTap"]["watchEndpoint"] ?: r["overlay"].findFirst("watchEndpoint") ?: return null
        val videoId = we["videoId"].str ?: return null
        val show = r["secondTitle"].runs().firstOrNull()
        val showName = show["text"].str
        val showId = show?.runBrowseLink()?.browseId
        val dur = r["playbackProgress"].findFirst("durationText").text().trim().removePrefix("•").trim()
        return BrowseItem.TrackItem(
            Track(
                videoId = videoId,
                title = title,
                artists = if (showName != null) listOf(ArtistRef(showId, showName)) else emptyList(),
                durationMs = parseDurationMs(dur),
                thumbnailUrl = r["thumbnail"].bestThumbnail(),
                isVideo = false,
            ),
        )
    }

    /**
     * Общая логика «карточка с навигацией»: watchEndpoint → трек; browseEndpoint → по pageType; watchPlaylistEndpoint → плейлист/микс.
     */
    fun parseNav(nav: JsonElement?, title: String, subRuns: List<JsonElement>, thumb: String?, container: JsonElement?, d: Defaults = Defaults()): BrowseItem? {
        if (nav == null) return null
        nav["watchEndpoint"]?.let { we ->
            val videoId = we["videoId"].str
            if (videoId != null) {
                val sub = parseSubtitle(subRuns)
                return BrowseItem.TrackItem(
                    Track(
                        videoId = videoId,
                        title = title,
                        artists = sub.artists.ifEmpty { d.artists },
                        album = sub.album ?: d.album,
                        thumbnailUrl = thumb ?: d.thumbnailUrl,
                        isExplicit = isExplicit(container),
                        isVideo = isVideoType(we.musicVideoType()),
                        likeStatus = likeOf(videoId, container?.get("menu"), d),
                    ),
                )
            }
            we["playlistId"].str?.let { return BrowseItem.PlaylistItem(PlaylistSummary(it, title, subRuns.text(), thumb)) }
        }
        nav["watchPlaylistEndpoint"]?.get("playlistId")?.str?.let {
            return BrowseItem.PlaylistItem(PlaylistSummary(it, title, subRuns.text(), thumb))
        }
        val link = nav.browseLink() ?: return null
        return navItem(link, title, subRuns, thumb, d)
    }

    private fun navItem(link: BrowseLink, title: String, subRuns: List<JsonElement>, thumb: String?, d: Defaults): BrowseItem? {
        val subtitleText = subRuns.text().takeIf { it.isNotBlank() }
        return when {
            link.isArtist() && !link.browseId.startsWith("FE") ->
                BrowseItem.ArtistItem(ArtistSummary(link.browseId, title, thumb, subtitleText))
            link.isAlbum() -> {
                val sub = parseSubtitle(subRuns)
                BrowseItem.AlbumItem(
                    AlbumSummary(
                        id = link.browseId,
                        title = title,
                        artists = sub.artists.ifEmpty { d.artists },
                        year = sub.year ?: sub.plainGroups.firstOrNull { isYear(it) } ?: d.year,
                        thumbnailUrl = thumb,
                        type = sub.type,
                    ),
                )
            }
            link.pageType == PageType.PLAYLIST || link.browseId.startsWith("VL") || link.pageType == PageType.PODCAST_SHOW ->
                BrowseItem.PlaylistItem(PlaylistSummary(playlistIdOf(link.browseId), title, subtitleText, thumb))
            else -> null
        }
    }

    /** VLPL… → PL…; прочие (MPSP…) возвращаются как есть. */
    fun playlistIdOf(browseId: String): String = if (browseId.startsWith("VL")) browseId.removePrefix("VL") else browseId

    private fun List<JsonElement>.text(): String = joinToString("") { it["text"].str.orEmpty() }

    private fun sepRun(): JsonElement = kotlinx.serialization.json.buildJsonObject {
        put("text", kotlinx.serialization.json.JsonPrimitive(" • "))
    }
}
