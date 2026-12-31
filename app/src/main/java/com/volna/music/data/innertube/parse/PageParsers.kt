package com.volna.music.data.innertube.parse

import com.volna.music.domain.model.Album
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.MoodCategory
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Playlist
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.SearchResults
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistSummary
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder
import okio.ByteString.Companion.decodeBase64

/** Разбор целых ответов InnerTube в доменные модели. Чистые функции — без сети и Android. */
internal object PageParsers {

    private fun JsonElement?.firstValue(): JsonElement? = (this as? JsonObject)?.values?.firstOrNull()

    // ───────── Поиск ─────────

    fun parseSuggestions(root: JsonElement?): List<String> =
        root.findAll("searchSuggestionRenderer", "historySuggestionRenderer")
            .mapNotNull { it.second["suggestion"].text().ifBlank { null } }
            .distinct()

    /**
     * Чипы фильтров из ответа неотфильтрованного поиска. Параметры берём из ответа, а не хардкодим;
     * чип определяем по типу, закодированному в params (после префикса `EgWKAQ`), с запасным вариантом по подписи.
     */
    fun parseSearchChips(root: JsonElement?): Map<SearchFilter, String> {
        val out = LinkedHashMap<SearchFilter, String>()
        for (chip in root.findAllValues("chipCloudChipRenderer")) {
            val params = chip["navigationEndpoint"]["searchEndpoint"]["params"].str ?: continue
            val filter = filterByParams(params) ?: filterByLabel(chip["text"].text().ifBlank { chip["uniqueId"].str.orEmpty() }) ?: continue
            out.putIfAbsent(filter, params)
        }
        return out
    }

    internal fun filterByParams(params: String): SearchFilter? {
        val p = runCatching { URLDecoder.decode(params, "UTF-8") }.getOrDefault(params)
        if (!p.startsWith("EgWKAQ") || p.length < 8) return null
        return when (p.substring(6, 8)) {
            "II" -> SearchFilter.SONGS
            "IQ" -> SearchFilter.VIDEOS
            "IY" -> SearchFilter.ALBUMS
            "Ig" -> SearchFilter.ARTISTS
            "Io" -> SearchFilter.PLAYLISTS
            else -> null
        }
    }

    internal fun filterByLabel(label: String): SearchFilter? = when (label.trim().lowercase()) {
        "песни", "songs" -> SearchFilter.SONGS
        "видео", "videos" -> SearchFilter.VIDEOS
        "альбомы", "albums" -> SearchFilter.ALBUMS
        "исполнители", "артисты", "artists" -> SearchFilter.ARTISTS
        "плейлисты", "playlists" -> SearchFilter.PLAYLISTS
        else -> null
    }

    /**
     * @param firstPage true для первой страницы выдачи: безымянные полки (плоский список строк, как у гостя)
     * перегруппировываются по типам с русскими заголовками.
     */
    fun parseSearch(root: JsonElement?, firstPage: Boolean = true): SearchResults {
        val sections = pageSections(root)
        return SearchResults(if (firstPage) regroupFlat(sections) else sections, ShelfParser.responseContinuation(root))
    }

    /** Первая страница поиска без фильтра: группировка по типам и порядок по запросу ([SearchRanking]). */
    fun parseSearchAll(query: String, root: JsonElement?): SearchResults {
        val sections = SearchRanking.arrange(
            query, pageSections(root), SearchRanking.videoKinds(root), hasCard = root.findFirst("musicCardShelfRenderer") != null,
            rare = SearchRanking.rarelyPlayed(root),
        )
        return SearchResults(sections, ShelfParser.responseContinuation(root))
    }

    /** Безымянные полки (itemSectionRenderer по одной строке) → полки «Песни», «Видео», «Альбомы»… в порядке появления. */
    internal fun regroupFlat(sections: List<Section>): List<Section> {
        if (sections.none { it.title.isBlank() }) return sections
        val named = sections.filter { it.title.isNotBlank() }
        val flat = sections.filter { it.title.isBlank() }.flatMap { it.items }
        val groups = LinkedHashMap<String, MutableList<BrowseItem>>()
        for (item in flat) {
            val title = when (item) {
                is BrowseItem.TrackItem -> if (item.track.isVideo) "Видео" else "Песни"
                is BrowseItem.AlbumItem -> "Альбомы"
                is BrowseItem.ArtistItem -> "Исполнители"
                is BrowseItem.PlaylistItem -> "Плейлисты"
            }
            groups.getOrPut(title) { ArrayList() } += item
        }
        // Карточка топ-результата (если есть) остаётся первой, затем именованные полки, затем сгруппированные строки.
        return named + groups.map { (t, items) -> Section(t, null, items) }
    }

    /** Полки страницы; для страниц продолжения (голые строки без полки) — одна безымянная полка. */
    fun pageSections(root: JsonElement?, d: ItemParser.Defaults = ItemParser.Defaults()): List<Section> {
        val sections = ShelfParser.parseSections(root, d)
        if (sections.isNotEmpty()) return sections
        val items = ShelfParser.parseItems(ShelfParser.continuationItems(root), d)
        return if (items.isEmpty()) emptyList() else listOf(Section("", null, items))
    }

    // ───────── Главная и прочие списки полок ─────────

    fun parseHome(root: JsonElement?): Page<Section> {
        val sections = pageSections(root)
        return Page(sections, ShelfParser.responseContinuation(root))
    }

    // ───────── Очередь / радио ─────────

    fun parseQueue(root: JsonElement?): Page<Track> {
        val panel = root.findFirst("playlistPanelRenderer") ?: root.findFirst("playlistPanelContinuation")
        val tracks = panel["contents"].list().mapNotNull { e -> safely("элемент очереди") { ItemParser.parsePanelEntry(e) } }
        return Page(tracks, ShelfParser.continuationOf(panel))
    }

    data class WatchTabs(val lyricsBrowseId: String?, val relatedBrowseId: String?)

    /** Вкладки «Текст» и «Похожее» из ответа next. */
    fun parseWatchTabs(root: JsonElement?): WatchTabs {
        var lyrics: String? = null
        var related: String? = null
        for (tab in root.findAllValues("tabRenderer")) {
            val link = tab["endpoint"].browseLink() ?: continue
            when {
                link.pageType == PageType.TRACK_LYRICS || link.browseId.startsWith("MPLY") -> lyrics = lyrics ?: link.browseId
                link.pageType == PageType.TRACK_RELATED || link.browseId.startsWith("MPTR") -> related = related ?: link.browseId
            }
        }
        return WatchTabs(lyrics, related)
    }

    // ───────── Текст песни ─────────

    fun parseLyrics(root: JsonElement?): Lyrics? {
        val synced = parseSyncedLines(root)
        val shelf = root.findFirst("musicDescriptionShelfRenderer")
        val text = shelf["description"].text().replace("\r\n", "\n").replace("\r", "\n").ifBlank { null }
        val source = shelf["footer"].text().ifBlank { null }?.substringAfter(": ", missingDelimiterValue = shelf["footer"].text())?.trim()
        if (text == null && synced.isNullOrEmpty()) return null
        return Lyrics(text ?: synced!!.joinToString("\n") { it.text }, source, synced?.takeIf { it.isNotEmpty() })
    }

    /** Синхронизированный текст (формат ANDROID_MUSIC: `timedLyricsData`). */
    fun parseSyncedLines(root: JsonElement?): List<LyricLine>? {
        val data = root.findFirst("timedLyricsData").list()
        if (data.isEmpty()) return null
        return data.mapNotNull { l ->
            val t = l["lyricLine"].str ?: return@mapNotNull null
            val start = ((l["cueRange"]["startTimeMilliseconds"] as? JsonPrimitive)?.content)?.toLongOrNull() ?: return@mapNotNull null
            LyricLine(start, t)
        }
    }

    // ───────── Артист ─────────

    fun parseArtist(id: String, root: JsonElement?): Artist {
        val h = root["header"].firstValue()
        val name = h["title"].text()
        val me = ArtistRef(id, name)
        val sections = ShelfParser.parseSections(root, ItemParser.Defaults(artists = listOf(me)))
        val about = root.findFirst("musicDescriptionShelfRenderer")
        val description = h["description"].text().ifBlank { about["description"].text() }.ifBlank { null }
        val subscribers = h.findFirst("subscriberCountText").text().ifBlank { null } ?: h["monthlyListenerCount"].text().ifBlank { null }
        val thumb = h["thumbnail"].bestThumbnail() ?: h["foregroundThumbnail"].bestThumbnail() ?: h["thumbnails"].bestThumbnail()
        return Artist(
            id = id,
            name = name,
            thumbnailUrl = thumb,
            description = description,
            subscribersText = subscribers,
            sections = sections,
            radioPlaylistId = h["startRadioButton"].findFirst("playlistId").str,
            shufflePlaylistId = h["playButton"].findFirst("playlistId").str,
            isSubscribed = h.findFirst("subscribed").bool ?: false,
        )
    }

    // ───────── Выпуски артиста ─────────

    /**
     * Токен «По давности» на странице выпусков. Вариант определяется не по подписи (она зависит от языка),
     * а по ключу элемента формы: в нём закодировано имя сортировки.
     */
    fun releaseDateSortToken(root: JsonElement?): String? =
        root.findAllValues("musicMultiSelectMenuItemRenderer").firstOrNull { o ->
            val key = o["formItemEntityKey"].str ?: return@firstOrNull false
            URLDecoder.decode(key, "UTF-8").decodeBase64()?.utf8()?.contains("RELEASE_DATE_SORT_ORDER_DESCENDING") == true
        }?.get("selectedCommand")?.findFirst("reloadContinuationData")?.get("continuation")?.str

    // ───────── Альбом ─────────

    private fun headerOf(root: JsonElement?): JsonElement? =
        root.findFirst("musicResponsiveHeaderRenderer")
            ?: root.findFirst("musicDetailHeaderRenderer")
            ?: root.findFirst("musicEditablePlaylistDetailHeaderRenderer")?.let { it["header"].firstValue() ?: it }
            ?: root.findFirst("musicImmersiveHeaderRenderer")

    private fun trackRows(root: JsonElement?, d: ItemParser.Defaults, enforce: (Track) -> Track = { it }): List<Track> {
        // Строки лежат в musicPlaylistShelfRenderer / musicShelfRenderer; берём все, кроме вложенных в заголовок.
        val shelves = root.findAll("musicPlaylistShelfRenderer", "musicShelfRenderer").map { it.second }
        val out = ArrayList<Track>()
        for (s in shelves) {
            for (e in s["contents"].list()) {
                val r = e["musicResponsiveListItemRenderer"] ?: continue
                val item = safely("строка трека") { ItemParser.parseResponsiveRow(r, d) }
                if (item is BrowseItem.TrackItem) out += enforce(item.track)
            }
        }
        return out
    }

    fun parseAlbum(id: String, root: JsonElement?): Album {
        val h = headerOf(root)
        val title = h["title"].text()
        val sub = parseSubtitle(h["subtitle"].runs(), typeFirst = true)
        // «Исполнитель» в новой разметке — straplineTextOne; в старой — в subtitle.
        val strap = parseSubtitle(h["straplineTextOne"].runs())
        // Без подписи-исполнителя остаётся стопка аватаров (facepile) с именем — как у плейлистов.
        val artists = strap.artists.ifEmpty { sub.artists }.ifEmpty { facepileArtists(h) }
        val thumb = h["thumbnail"].bestThumbnail() ?: root["background"].bestThumbnail()
        val albumRef = AlbumRef(id, title)
        val defaults = ItemParser.Defaults(artists = artists, album = albumRef, thumbnailUrl = thumb)
        val tracks = trackRows(root, defaults)
        val playlistId = audioPlaylistId(root)
        val type = sub.type
        return Album(
            id = id,
            playlistId = playlistId,
            title = title,
            artists = artists,
            year = sub.year ?: strap.year,
            thumbnailUrl = thumb,
            type = type,
            tracks = tracks,
            isLiked = h.findFirst("likeStatus").str == "LIKE",
        )
    }

    private fun facepileArtists(header: JsonElement?): List<ArtistRef> {
        val text = header["facepile"].findFirst("text")
        val name = (text["content"].str ?: text.text()).trim()
        return if (name.isEmpty()) emptyList() else splitPlainArtistNames(name).map { ArtistRef(null, it) }
    }

    /** Идентификатор аудиоплейлиста альбома (OLAK5uy…): из строк или из «Включить микс» (RDAMPL<id>). */
    private fun audioPlaylistId(root: JsonElement?): String? {
        for (s in root.findAll("musicPlaylistShelfRenderer", "musicShelfRenderer")) {
            for (e in s.second["contents"].list()) {
                e.findFirst("watchEndpoint")["playlistId"].str?.takeIf { !it.startsWith("RD") }?.let { return it }
            }
        }
        val h = headerOf(root)
        h.findFirst("watchPlaylistEndpoint")["playlistId"].str?.let { return it.removePrefix("RDAMPL") }
        return null
    }

    // ───────── Плейлист ─────────

    fun parsePlaylist(id: String, root: JsonElement?): Playlist {
        val editableHeader = root.findFirst("musicEditablePlaylistDetailHeaderRenderer")
        val h = headerOf(root)
        val title = h["title"].text()
        val strapAuthor = h["straplineTextOne"].runs().firstOrNull()["text"].str
        val facepile = h["facepile"].findFirst("text")["content"].str ?: h["facepile"].findFirst("text").text().ifBlank { null }
        val subAuthor = parseSubtitle(h["subtitle"].runs()).artists.firstOrNull()?.name
        val author = strapAuthor ?: facepile ?: subAuthor
        val thumb = h["thumbnail"].bestThumbnail() ?: root["background"].bestThumbnail()
        val count = h["secondSubtitle"].runs().firstOrNull()["text"].str
        val shelf = root.findFirst("musicPlaylistShelfRenderer") ?: root.findFirst("musicShelfRenderer")
        // Плейлист альбома (OLAK…): строки без артиста берут его из шапки, но только настоящего (со страницей артиста).
        val headerArtists = if (ItemParser.playlistIdOf(id).startsWith("OLAK")) {
            h["straplineTextOne"].runs().mapNotNull { r ->
                r.runBrowseLink()?.takeIf { it.pageType == PageType.ARTIST }?.let { ArtistRef(it.browseId, r["text"].str.orEmpty()) }
            }
        } else emptyList()
        val tracks = trackRows(root, ItemParser.Defaults(artists = headerArtists))
        return Playlist(
            id = ItemParser.playlistIdOf(id),
            title = title,
            author = author,
            thumbnailUrl = thumb,
            trackCountText = count,
            tracks = tracks,
            continuation = ShelfParser.continuationOf(shelf),
            isEditable = editableHeader != null,
        )
    }

    /** Страница продолжения плейлиста/понравившихся. */
    fun parsePlaylistContinuation(id: String, root: JsonElement?): Playlist {
        val items = ShelfParser.continuationItems(root)
        val tracks = items.mapNotNull { e ->
            val r = e["musicResponsiveListItemRenderer"] ?: return@mapNotNull null
            (safely("строка трека") { ItemParser.parseResponsiveRow(r) } as? BrowseItem.TrackItem)?.track
        }
        return Playlist(ItemParser.playlistIdOf(id), "", null, null, null, tracks, ShelfParser.responseContinuation(root))
    }

    /** Страница треков (понравившиеся) с токеном продолжения. */
    fun parseTrackPage(root: JsonElement?, defaultLike: LikeStatus = LikeStatus.NONE): Page<Track> {
        val first = root.findFirst("musicPlaylistShelfRenderer") ?: root.findFirst("musicShelfRenderer")
        val rows = if (first != null) first["contents"].list() else ShelfParser.continuationItems(root)
        val d = ItemParser.Defaults(likeStatus = defaultLike)
        val tracks = rows.mapNotNull { e ->
            val r = e["musicResponsiveListItemRenderer"] ?: return@mapNotNull null
            (safely("строка трека") { ItemParser.parseResponsiveRow(r, d) } as? BrowseItem.TrackItem)?.track
        }
        val token = if (first != null) ShelfParser.continuationOf(first) else ShelfParser.responseContinuation(root)
        return Page(tracks, token)
    }

    // ───────── Настроения и жанры ─────────

    fun parseMoods(root: JsonElement?): List<MoodCategory> {
        val out = ArrayList<MoodCategory>()
        for (grid in root.findAllValues("gridRenderer")) {
            val group = grid["header"].firstValue()["title"].text().ifBlank { null }
            for (item in grid["items"].list()) {
                val b = item["musicNavigationButtonRenderer"] ?: continue
                safely("плитка настроения") {
                    val title = b["buttonText"].text().ifBlank { return@safely null }
                    val link = b["clickCommand"].browseLink() ?: return@safely null
                    val color = b["solid"]["leftStripeColor"].let { (it as? JsonPrimitive)?.content?.toLongOrNull() }
                    out += MoodCategory(title, BrowseEndpoint(link.browseId, link.params), color, group)
                }
            }
        }
        return out
    }

    // ───────── Библиотека ─────────

    /** Все элементы-плейлисты со страницы библиотеки. */
    fun libraryPlaylists(root: JsonElement?): List<PlaylistSummary> =
        libraryItems(root).filterIsInstance<BrowseItem.PlaylistItem>().map { it.playlist }

    fun libraryAlbums(root: JsonElement?): List<AlbumSummary> =
        libraryItems(root).filterIsInstance<BrowseItem.AlbumItem>().map { it.album }

    fun libraryArtists(root: JsonElement?): List<ArtistSummary> =
        libraryItems(root).filterIsInstance<BrowseItem.ArtistItem>().map { it.artist }

    private fun libraryItems(root: JsonElement?): List<BrowseItem> {
        val fromShelves = ShelfParser.parseSections(root).flatMap { it.items }
        if (fromShelves.isNotEmpty()) return fromShelves
        return ShelfParser.parseItems(ShelfParser.continuationItems(root))
    }
}
