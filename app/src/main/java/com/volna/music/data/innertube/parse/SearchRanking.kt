package com.volna.music.data.innertube.parse

import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.domain.searchNormalize
import com.volna.music.domain.searchWords
import kotlinx.serialization.json.JsonElement

/**
 * Порядок выдачи «Всё». Основа — порядок YouTube: строки только поднимаются и опускаются (устойчиво), а не
 * сортируются заново. Ничего не теряется: мусор уходит в конец отдельной полкой.
 *
 *  - профили пользователей и подкасты — в конец, если их не просили словами запроса;
 *  - треки и альбомы: сначала официальные с совпадением по названию и артисту (кириллица = латиница), потом всё
 *    остальное, затем перезаливы найденных песен, затем slowed/sped up/реакции/каверы/минусовки, если их не искали;
 *  - лучший результат-клип или переделка уступает место самой песне, если она есть в выдаче;
 *  - настоящий артист — сразу после лучшего результата.
 */
internal object SearchRanking {

    const val ARTIST_TITLE = "Исполнитель"
    const val JUNK_TITLE = "Профили и подкасты"
    const val PODCASTS_TITLE = "Подкасты"
    const val PROFILES_TITLE = "Профили"

    private const val ATV = "MUSIC_VIDEO_TYPE_ATV"
    private const val UGC = "MUSIC_VIDEO_TYPE_UGC"
    private const val PODCAST = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"

    /** videoId → тип (песня, клип, загрузка пользователя, выпуск подкаста): в [Track] его нет. */
    fun videoKinds(root: JsonElement?): Map<String, String> {
        val out = HashMap<String, String>()
        for (r in root.findAllValues("musicResponsiveListItemRenderer")) {
            val id = r["playlistItemData"]["videoId"].str ?: r["overlay"].findFirst("watchEndpoint")["videoId"].str ?: continue
            r.findFirst("musicVideoType").str?.let { out[id] = it }
        }
        for (card in root.findAllValues("musicCardShelfRenderer")) {
            val we = card["title"].runs().firstOrNull()["navigationEndpoint"]["watchEndpoint"] ?: card["onTap"]["watchEndpoint"]
            val id = we["videoId"].str ?: continue
            we.musicVideoType()?.let { out[id] = it }
        }
        return out
    }

    private val underThousand = Regex("""^\d{1,3}[\s\u00a0]+(прослуш|просмотр|воспроизв|plays|views)""")

    /** Записи, которые почти никто не слушал (меньше тысячи): тёзки с ними наверх не поднимаются. */
    fun rarelyPlayed(root: JsonElement?): Set<String> = root.findAllValues("musicResponsiveListItemRenderer").mapNotNullTo(HashSet()) { r ->
        val rare = r["flexColumns"].list().any { c ->
            c["musicResponsiveListItemFlexColumnRenderer"]["text"].runs().any { underThousand.containsMatchIn(it["text"].str.orEmpty()) }
        }
        if (rare) r["playlistItemData"]["videoId"].str else null
    }

    // ───────── Слова запроса ─────────

    private enum class Variant { EDIT, REACTION, COVER, MINUS, REMIX }

    /** Явные пометки переделок — в любом месте названия. */
    private val strongMarks = mapOf(
        Variant.EDIT to listOf("slowed", "sped", "spedup", "speedup", "nightcore", "reverb", "8d", "слоуд", "замедлен", "ускорен"),
        Variant.REACTION to listOf("reaction", "реакция", "реакции"),
        Variant.MINUS to listOf("минусовка", "karaoke", "караоке"),
        Variant.REMIX to listOf("remix", "ремикс"),
    )

    /** Слова, бывающие и названием («Cover Me», «Минус»): пометка только в скобках, после «|» или у загрузок пользователей. */
    private val weakMarks = mapOf(
        Variant.COVER to listOf("cover", "кавер"),
        Variant.MINUS to listOf("минус", "instrumental", "инструментал"),
        Variant.EDIT to listOf("slow", "boosted"),
    )

    private val stopWords = setOf("песня", "песни", "трек", "треки", "слушать", "скачать", "song", "official", "официальный", "клип", "видео", "video", "clip")
    private val videoWords = setOf("клип", "видео", "video", "clip", "live")
    private val brackets = Regex("""[(\[{]([^)\]}]*)[)\]}]?""")

    private fun marks(words: List<String>, dictionary: Map<Variant, List<String>>): Set<Variant> {
        val out = HashSet<Variant>()
        for ((variant, list) in dictionary) {
            if (words.any { w -> list.any { m -> if (m.length >= 6) w.startsWith(m) else w == m } }) out += variant
        }
        if (dictionary === strongMarks && words.zipWithNext().any { (a, b) -> a == "speed" && b == "up" }) out += Variant.EDIT
        return out
    }

    private fun variantsOf(title: String, artists: List<ArtistRef>, userUpload: Boolean): Set<Variant> {
        val words = searchWords(title)
        val aside = brackets.findAll(title).joinToString(" ") { it.groupValues[1] } + " " + title.substringAfter('|', "")
        val found = HashSet(marks(words, strongMarks))
        found += marks(if (userUpload) words else searchWords(aside), weakMarks)
        if (artists.any { "nightcore" in searchNormalize(it.name) }) found += Variant.EDIT
        return found
    }

    // ───────── Совпадение: кириллица и латиница, одна опечатка ─────────

    private val translit = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "i",
        'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "i", 'ь' to "", 'э' to "e",
        'ю' to "iu", 'я' to "ia",
    )
    private val doubles = Regex("""(\p{L})\1+""")

    /** «моргенштерн» и «Morgenshtern» дают одно и то же. */
    fun canon(word: String): String {
        val latin = buildString { word.forEach { append(translit[it] ?: it.toString()) } }
        return latin.replace("sch", "sh").replace("ph", "f").replace("ck", "k").replace("kh", "h")
            .replace('w', 'v').replace('y', 'i').replace(doubles, "$1")
    }

    private fun words(text: String) = searchWords(text).map(::canon)

    /** Не больше одной правки: замена, вставка, пропуск или перестановка соседних букв. */
    private fun oneTypo(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        if (i == a.length || i == b.length) return true
        val restA = a.substring(i)
        val restB = b.substring(i)
        return restA.drop(1) == restB.drop(1) || restA.drop(1) == restB || restA == restB.drop(1) ||
            (restA.length > 1 && restB.length > 1 && restA[0] == restB[1] && restA[1] == restB[0] && restA.drop(2) == restB.drop(2))
    }

    private fun wordFound(q: String, text: List<String>): Boolean =
        text.any { it == q || (q.length >= 3 && it.startsWith(q)) || (q.length >= 5 && oneTypo(q, it)) }

    private fun covers(query: List<String>, text: List<String>) = query.isNotEmpty() && query.all { wordFound(it, text) }

    private class Query(raw: String) {
        private val plain = searchWords(raw)
        val words: List<String> = plain.filter { it !in stopWords }.ifEmpty { plain }.map(::canon)
        val asked: Set<Variant> = marks(plain, strongMarks) + marks(plain, weakMarks)
        /** Слова без пометок переделок: по ним ищется сама песня. */
        val subject: List<String> = plain.filter { it !in stopWords && marks(listOf(it), strongMarks).isEmpty() && marks(listOf(it), weakMarks).isEmpty() }
            .map(::canon).ifEmpty { words }
        val wantsVideo = plain.any { it in videoWords }
        val wantsPodcasts = plain.any { w -> listOf("подкаст", "podcast", "выпуск", "эпизод", "episode").any { w.startsWith(it) } }
        val wantsProfiles = plain.any { it.startsWith("профил") || it.startsWith("profile") } || '@' in raw
        val normalized = searchNormalize(raw)
        val wantsPlaylists = plain.any { it.startsWith("плейлист") || it.startsWith("playlist") }
    }

    // ───────── Виды строк ─────────

    private fun isProfile(item: BrowseItem): Boolean {
        val sub = (item as? BrowseItem.ArtistItem)?.artist?.subtitle?.trim() ?: return false
        return sub.startsWith("Профиль") || sub.startsWith("Profile")
    }

    private fun isPodcast(item: BrowseItem, kinds: Map<String, String>): Boolean = when (item) {
        is BrowseItem.TrackItem -> kinds[item.track.videoId] == PODCAST
        is BrowseItem.PlaylistItem -> item.playlist.id.startsWith("MPSP")
        else -> false
    }

    private fun groupTitle(item: BrowseItem): String = when (item) {
        is BrowseItem.TrackItem -> if (item.track.isVideo) "Видео" else "Песни"
        is BrowseItem.AlbumItem -> "Альбомы"
        is BrowseItem.ArtistItem -> "Исполнители"
        is BrowseItem.PlaylistItem -> "Плейлисты"
    }

    private fun artistsOf(item: BrowseItem?): List<ArtistRef> = when (item) {
        is BrowseItem.TrackItem -> item.track.artists
        is BrowseItem.AlbumItem -> item.album.artists
        else -> emptyList()
    }

    /** Название без скобок и хвоста после «|». */
    private fun baseTitle(title: String) = words(title.substringBefore('|').replace(brackets, " "))

    private fun sameArtist(a: List<ArtistRef>, b: List<ArtistRef>) =
        a.any { x -> b.any { y -> (x.id != null && x.id == y.id) || searchNormalize(x.name) == searchNormalize(y.name) } }

    private class Ranker(val query: Query, val kinds: Map<String, String>, val rare: Set<String>, items: List<BrowseItem>) {
        /** Сами песни (и клипы артистов) без пометок переделок: с ними сравниваются перезаливы. */
        val originals: List<Track> = items.mapNotNull { (it as? BrowseItem.TrackItem)?.track }.filter {
            kinds[it.videoId] != UGC && kinds[it.videoId] != PODCAST && variantsOf(it.title, it.artists, false).isEmpty()
        }

        fun userUpload(t: Track) = kinds[t.videoId] == UGC

        fun matches(title: String, artists: List<ArtistRef>) = covers(query.words, words(title) + artists.flatMap { words(it.name) })

        /** Загрузка «Артист - Название» с чужого канала при найденной самой песне. */
        fun isReupload(t: Track): Boolean {
            if (!userUpload(t)) return false
            val title = words(t.title)
            val matched = matches(t.title, t.artists)
            return originals.any { o ->
                val name = baseTitle(o.title)
                name.isNotEmpty() && title.containsAll(name) &&
                    o.artists.any { a -> words(a.name).let { it.isNotEmpty() && title.containsAll(it) } } &&
                    // единственное, что совпало с запросом, не опускаем
                    (!matched || matches(o.title, o.artists))
            }
        }

        /** 0 — выше, 1 — как есть, 2 — перезалив, 3 — переделка, которую не искали. */
        fun tier(item: BrowseItem): Int = when (item) {
            is BrowseItem.TrackItem -> {
                val t = item.track
                val variants = variantsOf(t.title, t.artists, userUpload(t)).let { if (userUpload(t)) it else it - Variant.REMIX }
                when {
                    (variants - query.asked).isNotEmpty() -> 3
                    query.asked.isEmpty() && isReupload(t) -> 2
                    t.videoId !in rare && matches(t.title, t.artists) && (!userUpload(t) || variants.any { it in query.asked }) -> 0
                    else -> 1
                }
            }
            is BrowseItem.AlbumItem -> {
                val variants = variantsOf(item.album.title, item.album.artists, false) - Variant.REMIX
                when {
                    (variants - query.asked).isNotEmpty() -> 3
                    matches(item.album.title, item.album.artists) -> 0
                    else -> 1
                }
            }
            else -> 1
        }

        /** Песня, которой лучший результат-клип или переделка должен уступить место. */
        fun songInsteadOf(top: Track): Track? {
            val video = top.isVideo && !query.wantsVideo
            val changed = (variantsOf(top.title, top.artists, userUpload(top)) - query.asked).isNotEmpty()
            if (!video && !changed) return null
            val title = words(top.title)
            val candidates = originals.filter { o ->
                if (o.videoId == top.videoId || kinds[o.videoId] != ATV) return@filter false
                if (!variantsOf(o.title, o.artists, false).containsAll(query.asked)) return@filter false
                val name = baseTitle(o.title)
                if (name.isEmpty()) return@filter false
                (name == baseTitle(top.title) && sameArtist(o.artists, top.artists)) ||
                    (userUpload(top) && title.containsAll(name) && o.artists.any { a -> title.containsAll(words(a.name)) })
            }
            return candidates.firstOrNull()
        }
    }

    // ───────── Сборка выдачи ─────────

    private class Row(val item: BrowseItem, val index: Int)

    /**
     * @param sections разобранные полки до группировки: карточка (если [hasCard]), именованные и безымянные строки.
     */
    fun arrange(
        rawQuery: String, sections: List<Section>, kinds: Map<String, String>, hasCard: Boolean, rare: Set<String> = emptySet(),
    ): List<Section> {
        val query = Query(rawQuery)
        val card = if (hasCard) sections.firstOrNull()?.takeIf { it.title.isNotBlank() } else null
        val rest = if (card != null) sections.drop(1) else sections
        val ranker = Ranker(query, kinds, rare, sections.flatMap { it.items })

        val podcasts = ArrayList<BrowseItem>()
        val profiles = ArrayList<BrowseItem>()
        fun junk(item: BrowseItem): Boolean = when {
            isProfile(item) -> { profiles += item; true }
            isPodcast(item, kinds) -> { podcasts += item; true }
            else -> false
        }

        var top = card?.items?.firstOrNull()
        val cardRows = ArrayList<BrowseItem>()
        // строки, переехавшие из карточки: прежний лучший результат — вперёд, перезаливы и переделки — в конец своих полок
        val moved = ArrayList<Row>()
        var replaced: Track? = null
        (top as? BrowseItem.TrackItem)?.let { current ->
            ranker.songInsteadOf(current.track)?.let { song ->
                replaced = song
                moved += Row(current, -1)
                top = BrowseItem.TrackItem(song)
            }
        }
        fun isReplacement(item: BrowseItem) = replaced != null && (item as? BrowseItem.TrackItem)?.track?.videoId == replaced?.videoId
        card?.items?.drop(1)?.forEachIndexed { i, item ->
            when {
                isReplacement(item) || junk(item) -> Unit
                ranker.tier(item) >= 2 -> moved += Row(item, Int.MAX_VALUE / 2 + i)
                else -> cardRows += item
            }
        }

        val named = ArrayList<Section>()
        val flat = ArrayList<Row>()
        // порядок полок у YouTube: песня, ушедшая в лучший результат, свою полку всё равно держит на месте
        val youtubeOrder = rest.filter { it.title.isBlank() }.flatMap { it.items }
            .filter { !isProfile(it) && !isPodcast(it, kinds) }.map(::groupTitle).distinct()
        for (section in rest) {
            val items = section.items.filter { !isReplacement(it) && !junk(it) }
            if (section.title.isBlank()) items.forEach { flat += Row(it, flat.size) }
            else if (items.isNotEmpty()) named += section.copy(items = items.sortedBy { ranker.tier(it) })
        }

        // настоящий артист
        var artist: BrowseItem.ArtistItem? = null
        val best = top ?: named.firstOrNull()?.items?.firstOrNull() ?: flat.firstOrNull()?.item
        if (best != null && best !is BrowseItem.ArtistItem) {
            val found = (cardRows + named.flatMap { it.items } + flat.map { it.item }).filterIsInstance<BrowseItem.ArtistItem>()
            artist = mainArtist(query, ranker, best, found, sections.flatMap { it.items })
        }
        val hoisted = artist?.artist?.id
        fun isHoisted(item: BrowseItem) = item is BrowseItem.ArtistItem && item.artist.id == hoisted

        val out = ArrayList<Section>()
        if (card != null && top != null) {
            out += card.copy(items = listOf(top!!) + cardRows.filterNot(::isHoisted))
        }
        val artistSection = artist?.let { Section(ARTIST_TITLE, null, listOf(it)) }
        if (artistSection != null && card != null) out += artistSection
        if (query.wantsPodcasts && podcasts.isNotEmpty()) out += Section(PODCASTS_TITLE, null, podcasts.toList())
        // профиль, названный по нику, искали намеренно
        val wanted = profiles.filter { p ->
            query.wantsProfiles || (p as BrowseItem.ArtistItem).artist.subtitle.orEmpty().substringAfter('@', "")
                .let { it.isNotEmpty() && searchNormalize(it) == query.normalized }
        }
        if (wanted.isNotEmpty()) out += Section(PROFILES_TITLE, null, wanted)

        named.forEach { s -> s.items.filterNot(::isHoisted).takeIf { it.isNotEmpty() }?.let { out += s.copy(items = it) } }

        // безымянные строки по типам; полки — в порядке YouTube, вниз уходят только мусорные
        val groups = LinkedHashMap<String, MutableList<Row>>()
        (flat + moved).filterNot { isHoisted(it.item) }.forEach { groups.getOrPut(groupTitle(it.item)) { ArrayList() } += it }
        fun sinks(title: String, rows: List<Row>): Boolean = when {
            // случайные плейлисты пользователей и тёзки с горсткой подписчиков не должны стоять над песнями
            title == "Плейлисты" -> !query.wantsPlaylists
            title == "Исполнители" -> rows.none { established((it.item as BrowseItem.ArtistItem).artist) }
            // одни перезаливы и переделки (или строки, переехавшие из карточки)
            else -> rows.filter { it.index in flat.indices }.all { ranker.tier(it.item) >= 2 }
        }
        groups.entries
            .sortedWith(compareBy(
                { (title, rows) -> if (sinks(title, rows)) 1 else 0 },
                { (title, _) -> youtubeOrder.indexOf(title).let { if (it < 0) youtubeOrder.size else it } },
            ))
            .forEach { (title, rows) ->
                val items = rows.sortedWith(compareBy({ ranker.tier(it.item) }, { it.index })).map { it.item }
                // полка с таким названием уже есть (YouTube прислал её сам): второй такой же заголовок не нужен
                val same = out.indexOfFirst { it.title == title }
                if (same < 0) out += Section(title, null, items) else out[same] = out[same].copy(items = out[same].items + items)
            }

        if (artistSection != null && card == null) {
            // без карточки первая строка выдачи рисуется как лучший результат
            if (covers(query.words, words(artist!!.artist.name))) out.add(0, artistSection) else out.add(minOf(1, out.size), artistSection)
        }

        val tail = (if (query.wantsProfiles) emptyList() else profiles.filterNot { it in wanted }) +
            (if (query.wantsPodcasts) emptyList() else podcasts)
        if (tail.isNotEmpty()) out += Section(JUNK_TITLE, null, tail)
        return out
    }

    /** «5 подписчиков» — случайный тёзка; у настоящих артистов тысячи подписчиков или слушатели в месяц. */
    private fun established(a: ArtistSummary): Boolean {
        val s = a.subtitle.orEmpty()
        return listOf("слушател", "listener", "тыс", "млн", "K ", "M ").any { it in s }
    }

    /**
     * Артист лучшего результата, затем названный в запросе, затем артист найденной песни. Если отдельной строкой
     * его нет, а у лучших песен он один и со ссылкой, карточка строится по этой ссылке.
     */
    private fun mainArtist(
        query: Query, ranker: Ranker, best: BrowseItem, found: List<BrowseItem.ArtistItem>, all: List<BrowseItem>,
    ): BrowseItem.ArtistItem? {
        val songs = all.mapNotNull { (it as? BrowseItem.TrackItem)?.track }
            .filter { ranker.kinds[it.videoId] == ATV && covers(query.subject, words(it.title) + it.artists.flatMap { a -> words(a.name) }) }
        val bestArtist = artistsOf(best).firstOrNull()?.id
        found.firstOrNull { it.artist.id == bestArtist }?.let { return it }
        found.firstOrNull { covers(query.words, words(it.artist.name)) && established(it.artist) }?.let { return it }
        val ofSong = songs.firstOrNull()?.artists?.firstOrNull()?.id
        found.firstOrNull { it.artist.id == ofSong }?.let { return it }

        val bestSong = (best as? BrowseItem.TrackItem)?.track?.takeIf { ranker.kinds[it.videoId] == ATV }
        val leading = (listOfNotNull(bestSong) + songs).distinctBy { it.videoId }.take(3)
        val only = leading.map { it.artists.firstOrNull() }.distinctBy { it?.id }.singleOrNull() ?: return null
        val id = only.id ?: return null
        return BrowseItem.ArtistItem(ArtistSummary(id, only.name, null, "Исполнитель"))
    }
}
