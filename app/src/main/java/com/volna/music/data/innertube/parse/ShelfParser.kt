package com.volna.music.data.innertube.parse

import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import kotlinx.serialization.json.JsonElement

/** Парсинг полок (карусели, списки, сетки, карточка топ-результата) и токенов продолжения. */
internal object ShelfParser {

    private val SHELF_KEYS = arrayOf(
        "musicCarouselShelfRenderer",
        "musicImmersiveCarouselShelfRenderer",
        "musicShelfRenderer",
        "musicCardShelfRenderer",
        "gridRenderer",
        "musicPlaylistShelfRenderer",
        // Гостевой/«смешанный» поиск: каждая строка в своём itemSectionRenderer без заголовка.
        "itemSectionRenderer",
    )

    /** Заголовок карточки топ-результата, если в ответе его нет. */
    const val TOP_RESULT_TITLE = "Лучший результат"

    /** Все полки из любого ответа, в порядке документа. Пустые полки отбрасываются. */
    fun parseSections(root: JsonElement?, d: ItemParser.Defaults = ItemParser.Defaults()): List<Section> =
        root.findAll(*SHELF_KEYS).mapNotNull { (key, node) ->
            safely("полка $key") { parseShelf(key, node, d) }
        }

    fun parseShelf(key: String, node: JsonElement, d: ItemParser.Defaults = ItemParser.Defaults()): Section? {
        return when (key) {
            "musicCardShelfRenderer" -> parseCard(node, d)
            "gridRenderer" -> {
                val hdr = node["header"].firstValue()
                val items = parseItems(node["items"].list(), d)
                if (items.isEmpty()) null else Section(hdr["title"].text(), hdr["strapline"].text().ifBlank { null }, items, moreOf(hdr, node))
            }
            "musicPlaylistShelfRenderer" -> {
                val items = parseItems(node["contents"].list(), d)
                if (items.isEmpty()) null else Section("", null, items)
            }
            else -> { // carousel / immersive carousel / shelf
                val hdr = node["header"].firstValue()
                val title = hdr["title"].text().ifBlank { node["title"].text() }
                val subtitle = hdr["strapline"].text().ifBlank { null }
                val items = parseItems(node["contents"].list(), d)
                if (items.isEmpty()) null else Section(title, subtitle, items, moreOf(hdr, node))
            }
        }
    }

    /** Карточка «Лучший результат» поиска: сам результат + связанные строки. */
    private fun parseCard(node: JsonElement, d: ItemParser.Defaults): Section? {
        val hdr = node["header"].firstValue()
        val title = node["title"].text()
        val nav = node["title"].runs().firstOrNull()?.get("navigationEndpoint") ?: node["onTap"]
        val top = ItemParser.parseNav(nav, title, node["subtitle"].runs(), node["thumbnail"].bestThumbnail(), node, d)
        // Под карточкой артиста его песни идут без артиста («Композиция • 2:58»): берём его из карточки; у альбома — так же.
        val rows = when {
            d.artists.isNotEmpty() -> d
            top is BrowseItem.ArtistItem -> d.copy(artists = listOf(ArtistRef(top.artist.id, top.artist.name)))
            top is BrowseItem.AlbumItem -> d.copy(artists = top.album.artists)
            else -> d
        }
        val items = listOfNotNull(top) + parseItems(node["contents"].list(), rows)
        if (items.isEmpty()) return null
        return Section(hdr["title"].text().ifBlank { TOP_RESULT_TITLE }, null, items)
    }

    private fun JsonElement?.firstValue(): JsonElement? =
        (this as? kotlinx.serialization.json.JsonObject)?.values?.firstOrNull()

    private fun moreOf(hdr: JsonElement?, node: JsonElement?): BrowseEndpoint? {
        val link = hdr["title"].runs().firstNotNullOfOrNull { it["navigationEndpoint"].browseLink() }
            ?: node["title"].runs().firstNotNullOfOrNull { it["navigationEndpoint"].browseLink() }
            ?: hdr["moreContentButton"].findFirst("navigationEndpoint").browseLink()
            ?: node["bottomEndpoint"].browseLink()
            ?: node["moreContentButton"].findFirst("navigationEndpoint").browseLink()
        return link?.let { BrowseEndpoint(it.browseId, it.params) }
    }

    fun parseItems(contents: List<JsonElement>, d: ItemParser.Defaults = ItemParser.Defaults()): List<BrowseItem> =
        contents.mapNotNull { e ->
            safely("элемент полки") {
                e["musicResponsiveListItemRenderer"]?.let { return@safely ItemParser.parseResponsiveRow(it, d) }
                e["musicTwoRowItemRenderer"]?.let { return@safely ItemParser.parseTwoRow(it, d) }
                e["musicMultiRowListItemRenderer"]?.let { return@safely ItemParser.parseMultiRow(it) }
                e["playlistPanelVideoRenderer"]?.let { r -> return@safely ItemParser.parsePanelVideo(r, d)?.let { BrowseItem.TrackItem(it) } }
                null
            }
        }

    // ───────── продолжения ─────────

    private val TOKEN_KEYS = arrayOf("nextContinuationData", "nextRadioContinuationData", "reloadContinuationData")

    /**
     * Токен продолжения узла-списка: `continuations[0].next*ContinuationData.continuation`
     * либо последний `continuationItemRenderer` среди `contents`/`continuationItems`.
     */
    fun continuationOf(node: JsonElement?): String? {
        node ?: return null
        for (c in node["continuations"].list()) {
            for (k in TOKEN_KEYS) c[k]["continuation"].str?.let { return it }
        }
        for (listKey in arrayOf("contents", "continuationItems", "items")) {
            val last = node[listKey].list().lastOrNull { it["continuationItemRenderer"] != null } ?: continue
            tokenOfItemRenderer(last["continuationItemRenderer"])?.let { return it }
        }
        return null
    }

    private fun tokenOfItemRenderer(r: JsonElement?): String? =
        r["continuationEndpoint"]["continuationCommand"]["token"].str ?: r.findFirst("continuationCommand")["token"].str

    /**
     * Токен продолжения самого ответа: для первой страницы — у sectionListRenderer/списка, для страниц
     * продолжения — у `continuationContents.*` или `appendContinuationItemsAction`.
     */
    fun responseContinuation(root: JsonElement?): String? {
        root ?: return null
        (root["continuationContents"] as? kotlinx.serialization.json.JsonObject)?.values?.forEach { n ->
            continuationOf(n)?.let { return it }
        }
        for (a in root["onResponseReceivedActions"].list() + root["onResponseReceivedCommands"].list()) {
            val items = a["appendContinuationItemsAction"]["continuationItems"].list()
            items.lastOrNull { it["continuationItemRenderer"] != null }?.let { tokenOfItemRenderer(it["continuationItemRenderer"])?.let { t -> return t } }
        }
        // Первая страница: ближайший к корню список с токеном.
        for (key in arrayOf("sectionListRenderer", "musicPlaylistShelfRenderer", "musicShelfRenderer", "playlistPanelRenderer", "gridRenderer")) {
            for (n in root.findAllValues(key)) continuationOf(n)?.let { return it }
        }
        return null
    }

    /** Элементы страницы продолжения: `continuationContents.*.contents` / `appendContinuationItemsAction.continuationItems`. */
    fun continuationItems(root: JsonElement?): List<JsonElement> {
        root ?: return emptyList()
        (root["continuationContents"] as? kotlinx.serialization.json.JsonObject)?.values?.forEach { n ->
            val l = n["contents"].list().ifEmpty { n["items"].list() }
            if (l.isNotEmpty()) return l
        }
        return (root["onResponseReceivedActions"].list() + root["onResponseReceivedCommands"].list())
            .flatMap { it["appendContinuationItemsAction"]["continuationItems"].list() }
    }
}
