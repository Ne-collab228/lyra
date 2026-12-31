package com.volna.music.data.innertube

import com.volna.music.data.innertube.parse.ItemParser
import com.volna.music.data.innertube.parse.PageParsers
import com.volna.music.data.innertube.parse.LikeSink
import com.volna.music.data.innertube.parse.ShelfParser
import com.volna.music.data.innertube.parse.parseWatchLikeStatus
import com.volna.music.data.likes.LikeStateStore
import com.volna.music.data.lyrics.LrcLib
import com.volna.music.data.lyrics.LrcResult
import com.volna.music.data.innertube.parse.get
import com.volna.music.data.innertube.parse.str
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.CorrectedDurations
import com.volna.music.domain.differentDuration
import com.volna.music.domain.playingSong
import com.volna.music.domain.songsInsteadOfClips
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.model.Album
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.Artist
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.MoodCategory
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Playlist
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.SearchResults
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Реализация [MusicRepository] поверх InnerTube (WEB_REMIX).
 * Сетевой слой — [InnertubeClient], разбор — `parse`. При сбое разбора возвращает то, что удалось разобрать.
 */
@Singleton
class InnertubeMusicRepository @Inject constructor(
    private val client: InnertubeClient,
    private val auth: AuthRepository,
    private val likes: LikeStateStore? = null,
    private val lrcLib: LrcLib? = null,
) : MusicRepository {

    init {
        if (likes != null) {
            LikeSink.target = { id, st -> if (auth.state.value is AuthState.LoggedIn) likes.recordParsed(id, st) }
        }
    }

    /** Незавершённые проходы по списку лайков: токен следующей страницы → проход (чтобы параллельные загрузки не мешались). */
    private val likedPasses = object : LinkedHashMap<String, LikeStateStore.LikedPass>(8, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LikeStateStore.LikedPass>?) = size > 8
    }

    private fun trackLikedPage(page: Page<Track>, pass: LikeStateStore.LikedPass?): Page<Track> {
        val store = likes ?: return page
        val p = pass ?: store.beginLikedPass()
        store.applyLikedPage(p, page.items.map { it.videoId })
        val next = page.continuation
        if (next != null) synchronized(likedPasses) { likedPasses[next] = p }
        else if (pass != null) store.completeLikedPass(p) // полный список — только если шли с первой страницы
        return page
    }

    // ───────── Главная / поиск ─────────

    /**
     * Вошедшему «гостевую» главную не отдавать, а сообщать об ошибке: иначе она заменит свою, показанную из кэша.
     * Включает Windows-версия.
     */
    var rejectGuestHome = false

    override suspend fun home(continuation: String?): Page<Section> {
        val personal = if (rejectGuestHome && auth.state.value is AuthState.LoggedIn) "главная" else null
        val resp = if (continuation == null) client.post("browse", body { put("browseId", "FEmusic_home") }, personal = personal)
        else client.post("browse", JsonObject(emptyMap()), continuation, personal = personal)
        return PageParsers.parseHome(resp)
    }

    private class ChipCache(val params: Map<SearchFilter, String>, val savedAtMs: Long)

    @Volatile
    private var chips: ChipCache? = null

    private fun freshChips(): Map<SearchFilter, String>? =
        chips?.takeIf { System.currentTimeMillis() - it.savedAtMs < CHIP_TTL_MS }?.params

    override suspend fun search(query: String, filter: SearchFilter, continuation: String?): SearchResults {
        if (continuation != null) {
            return PageParsers.parseSearch(client.post("search", JsonObject(emptyMap()), continuation), firstPage = false)
        }
        val q = query.trim()
        if (q.isEmpty()) return SearchResults(emptyList())
        if (filter == SearchFilter.ALL) {
            val resp = client.post("search", body { put("query", q) })
            rememberChips(resp)
            return PageParsers.parseSearchAll(q, resp)
        }
        var all: JsonElement? = null
        var params = freshChips()?.get(filter)
        if (params == null) {
            all = client.post("search", body { put("query", q) })
            rememberChips(all)
            params = freshChips()?.get(filter)
        }
        if (params != null) {
            val result = PageParsers.parseSearch(client.post("search", body { put("query", q); put("params", params) }))
            if (result.sections.isNotEmpty()) return result
            InnertubeLog.warn("Пустая выдача с params фильтра $filter; пробую обновить чипы")
            chips = null
        }
        // Нет чипа (так бывает у гостя: Songs/Albums недоступны) или он устарел — фильтруем полную выдачу.
        val resp = all ?: client.post("search", body { put("query", q) }).also { rememberChips(it) }
        val retryParams = freshChips()?.get(filter)
        if (params != null && retryParams != null && retryParams != params) {
            val result = PageParsers.parseSearch(client.post("search", body { put("query", q); put("params", retryParams) }))
            if (result.sections.isNotEmpty()) return result
        }
        return SearchResults(filterSections(PageParsers.parseSearch(resp).sections, filter), null)
    }

    private fun rememberChips(resp: JsonElement) {
        val found = PageParsers.parseSearchChips(resp)
        if (found.isNotEmpty()) chips = ChipCache(found, System.currentTimeMillis())
    }

    internal fun filterSections(sections: List<Section>, filter: SearchFilter): List<Section> {
        val keep: (BrowseItem) -> Boolean = when (filter) {
            SearchFilter.ALL -> { _ -> true }
            SearchFilter.SONGS -> { i -> i is BrowseItem.TrackItem && !i.track.isVideo }
            SearchFilter.VIDEOS -> { i -> i is BrowseItem.TrackItem && i.track.isVideo }
            SearchFilter.ALBUMS -> { i -> i is BrowseItem.AlbumItem }
            SearchFilter.ARTISTS -> { i -> i is BrowseItem.ArtistItem }
            SearchFilter.PLAYLISTS -> { i -> i is BrowseItem.PlaylistItem }
        }
        return sections.mapNotNull { s ->
            val items = s.items.filter(keep)
            if (items.isEmpty()) null else s.copy(items = items)
        }
    }

    override suspend fun searchSuggestions(query: String): List<String> {
        if (query.isBlank()) return emptyList()
        return PageParsers.parseSuggestions(client.post("music/get_search_suggestions", body { put("input", query) }))
    }

    // ───────── Страницы ─────────

    override suspend fun artist(id: String): Artist =
        PageParsers.parseArtist(id, client.post("browse", body { put("browseId", id) }))

    override suspend fun album(id: String): Album =
        PageParsers.parseAlbum(id, client.post("browse", body { put("browseId", id) })).also(::rememberClips)

    // ───────── Клипы вместо песен в альбомах ─────────

    /** Выпуски с клипами, открытые за время работы: videoId строки-клипа → выпуск. */
    private val clipRows = object : LinkedHashMap<String, Album>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Album>?) = size > MAX_CLIP_ROWS
    }

    /** Песни аудиоплейлистов выпусков: каждый спрашиваем один раз. */
    private val albumSongs = object : LinkedHashMap<String, List<Track>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Track>>?) = size > MAX_SONG_LISTS
    }
    private val albumSongsGate = Mutex()

    private fun rememberClips(album: Album) {
        if (album.playlistId == null) return
        synchronized(clipRows) { album.tracks.forEach { if (it.isVideo) clipRows[it.videoId] = album } }
    }

    private fun clipAlbum(videoId: String): Album? = synchronized(clipRows) { clipRows[videoId] }

    /** null — не получилось (сеть, отказ, пустой ответ): спросим в следующий раз. */
    private suspend fun songsOfAlbum(playlistId: String): List<Track>? = albumSongsGate.withLock {
        albumSongs[playlistId]?.let { return@withLock it }
        val songs = try {
            withTimeoutOrNull(ALBUM_SONGS_TIMEOUT_MS) { playlist(playlistId).tracks }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            InnertubeLog.warn("Песни альбома не получены: ${e.javaClass.simpleName}")
            null
        }
        songs?.takeIf { it.isNotEmpty() }?.also { albumSongs[playlistId] = it }
    }

    override suspend fun withSongs(album: Album): Album {
        val playlistId = album.playlistId ?: return album
        if (album.tracks.none { it.isVideo }) return album
        val songs = songsOfAlbum(playlistId) ?: return album
        return album.copy(tracks = songsInsteadOfClips(album.tracks, songs))
    }

    override suspend fun songFor(track: Track): Track {
        if (!track.isVideo) return track
        val album = clipAlbum(track.videoId)?.takeIf { it.id == track.album?.id } ?: return track
        val row = album.tracks.indexOfFirst { it.videoId == track.videoId }
        val song = withSongs(album).tracks.getOrNull(row) ?: return track
        return if (song.videoId == track.videoId) track else track.playingSong(song)
    }

    /**
     * Длина песни, если играющий клип другой длины: тайминги сделаны под песню и на клипе спешили бы.
     * null — трек не клип или длина та же.
     */
    private fun songLength(track: Track): Long? {
        if (!track.isVideo) return null
        val promised = CorrectedDurations.metadataOf(track.videoId)
            ?: clipAlbum(track.videoId)?.tracks?.firstOrNull { it.videoId == track.videoId }?.durationMs
        return promised?.takeIf { differentDuration(it, track.durationMs) }
    }

    override suspend fun playlist(id: String, continuation: String?): Playlist {
        // «Мне нравится» без входа выглядит пустым плейлистом: для него «гостевой» ответ — ошибка
        val personal = if (id.removePrefix("VL") == "LM") "плейлист «Мне нравится»" else null
        if (continuation != null) {
            return PageParsers.parsePlaylistContinuation(id, client.post("browse", JsonObject(emptyMap()), continuation, personal = personal))
        }
        return PageParsers.parsePlaylist(id, client.post("browse", body { put("browseId", browseIdForPlaylist(id)) }, personal = personal))
    }

    override suspend fun browse(endpoint: BrowseEndpoint): List<Section> =
        PageParsers.pageSections(client.post("browse", body {
            put("browseId", endpoint.browseId)
            putIfNotNull("params", endpoint.params)
        }))

    override suspend fun browsePage(endpoint: BrowseEndpoint, continuation: String?): Page<Section> {
        if (continuation == null) {
            val resp = client.post("browse", body {
                put("browseId", endpoint.browseId)
                putIfNotNull("params", endpoint.params)
            })
            return Page(PageParsers.pageSections(resp), ShelfParser.responseContinuation(resp))
        }
        val resp = client.post("browse", JsonObject(emptyMap()), continuation)
        return nextPage(PageParsers.pageSections(resp), resp)
    }

    /**
     * Выпуски берутся с общей страницы релизов артиста (`MPAD<канал>`) с сортировкой «По давности»: это единственный
     * порядок, который держится по всем страницам (порядок по умолчанию после первой сотни перемешан). Точной даты
     * YouTube не отдаёт, только год.
     */
    override suspend fun artistReleases(artistId: String, continuation: String?): Page<AlbumSummary> {
        if (continuation != null) {
            val resp = client.post("browse", JsonObject(emptyMap()), continuation)
            return nextPage(releasesOf(resp), resp)
        }
        val first = try {
            client.post("browse", body { put("browseId", "MPAD" + artistId.removePrefix("MPLA")) })
        } catch (e: InnertubeHttpException) {
            if (e.code == 400 || e.code == 404) return Page(emptyList()) else throw e
        }
        val byDate = PageParsers.releaseDateSortToken(first)
        if (byDate == null) {
            // сортировки нет (мало выпусков): упорядочиваем по году, внутри года как у YouTube
            val items = releasesOf(first).sortedByDescending { it.year?.toIntOrNull() ?: 0 }
            return Page(items, ShelfParser.responseContinuation(first))
        }
        val sorted = client.post("browse", JsonObject(emptyMap()), byDate)
        return nextPage(releasesOf(sorted), sorted)
    }

    private fun releasesOf(resp: JsonElement): List<AlbumSummary> =
        PageParsers.pageSections(resp).flatMap { it.items }.mapNotNull { (it as? BrowseItem.AlbumItem)?.album }

    /** Вместо продолжения YouTube может ответить «Произошла ошибка» с кодом 200: это не конец списка. */
    private fun <T> nextPage(items: List<T>, resp: JsonElement): Page<T> {
        if (items.isEmpty()) throw InnertubeOperationException("YouTube Music не отдал продолжение списка")
        return Page(items, ShelfParser.responseContinuation(resp))
    }

    // ───────── Радио / очередь / связанное ─────────

    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> {
        if (continuation != null) {
            return PageParsers.parseQueue(client.post("next", JsonObject(emptyMap()), continuation))
        }
        require(videoId != null || playlistId != null) { "Нужен videoId или playlistId" }
        val pl = playlistId ?: ("RDAMVM" + videoId)
        val resp = client.post("next", body {
            putIfNotNull("videoId", videoId)
            put("playlistId", pl)
            // wAEB — режим «радио»; для обычных плейлистов (PL…/OLAK…) играем порядок плейлиста.
            if (pl.startsWith("RD")) put("params", "wAEB")
            put("isAudioOnly", true)
            put("enablePersistentPlaylistPanel", true)
            put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        })
        return PageParsers.parseQueue(resp)
    }

    private val tabsCache = object : LinkedHashMap<String, PageParsers.WatchTabs>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PageParsers.WatchTabs>?) = size > 24
    }

    private suspend fun watchTabs(videoId: String): PageParsers.WatchTabs {
        synchronized(tabsCache) { tabsCache[videoId] }?.let { return it }
        val resp = client.post("next", body { put("videoId", videoId); put("isAudioOnly", true) })
        val tabs = PageParsers.parseWatchTabs(resp)
        synchronized(tabsCache) { tabsCache[videoId] = tabs }
        return tabs
    }

    override suspend fun related(videoId: String): List<Section> {
        val id = YoutubeLinks.videoIdOrSelf(videoId)
        val browseId = watchTabs(id).relatedBrowseId ?: return emptyList()
        return PageParsers.pageSections(client.post("browse", body { put("browseId", browseId) }))
    }

    /** Порядок: тайминги YouTube (только со входом) → тайминги LRCLIB → обычный текст YouTube. */
    override fun lyrics(track: Track): Flow<Lyrics?> = flow {
        var failure: Exception? = null
        val id = YoutubeLinks.videoIdOrSelf(track.videoId)
        val songMs = songLength(track)
        val youtube = try {
            youtubeLyrics(id)?.let { if (songMs != null) it.copy(synced = null) else it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
            null
        }
        if (youtube != null) emit(youtube) // обычный текст показываем сразу, не дожидаясь LRCLIB
        if (!youtube?.synced.isNullOrEmpty()) return@flow
        when (val found = lrcLib?.find(track, youtube?.text)) {
            is LrcResult.Found -> {
                val text = youtube?.text ?: found.lines.joinToString("\n") { it.text }
                emit(Lyrics(text, LrcLib.SOURCE, found.lines))
                return@flow
            }
            LrcResult.Failed -> throw failure ?: IOException("LRCLIB не ответил")
            LrcResult.NotFound, null -> Unit
        }
        // под клип другой длины таймингов нет: берём хотя бы текст песни, без них
        if (youtube == null && songMs != null) {
            when (val song = lrcLib?.find(track.copy(durationMs = songMs))) {
                is LrcResult.Found -> {
                    emit(Lyrics(song.lines.joinToString("\n") { it.text }, LrcLib.SOURCE))
                    return@flow
                }
                LrcResult.Failed -> throw failure ?: IOException("LRCLIB не ответил")
                LrcResult.NotFound, null -> Unit
            }
        }
        if (youtube == null) {
            failure?.let { throw it }
            emit(null)
        }
    }

    private suspend fun youtubeLyrics(id: String): Lyrics? {
        val browseId = watchTabs(id).lyricsBrowseId ?: return null
        val plain = PageParsers.parseLyrics(client.post("browse", body { put("browseId", browseId) }))
        if (auth.state.value !is AuthState.LoggedIn) return plain
        // Синхронизированный текст отдаёт только клиент ANDROID_MUSIC и только с входом. Не проверено на живом аккаунте.
        val synced = try {
            PageParsers.parseSyncedLines(client.post("browse", body { put("browseId", browseId) }, kind = InnertubeClientKind.ANDROID_MUSIC))
        } catch (e: InnertubeException) {
            InnertubeLog.debug("Синхронизированный текст недоступен: ${e.message}")
            null
        }
        if (synced.isNullOrEmpty()) return plain
        return Lyrics(plain?.text ?: synced.joinToString("\n") { it.text }, plain?.source ?: "YouTube Music", synced)
    }

    override suspend fun track(videoId: String): Track {
        val id = YoutubeLinks.videoIdOrSelf(videoId)
        val resp = client.post("next", body { put("videoId", id); put("isAudioOnly", true) })
        val tracks = PageParsers.parseQueue(resp).items
        return tracks.firstOrNull { it.videoId == id }
            ?: throw InnertubeParseException("в ответе нет трека $id")
    }

    // ───────── Обзор ─────────

    override suspend fun moodsAndGenres(): List<MoodCategory> = try {
        PageParsers.parseMoods(client.post("browse", body { put("browseId", "FEmusic_moods_and_genres") }))
    } catch (e: InnertubeHttpException) {
        // Для гостя страница отдаёт 404 (docs/research/youtube.md §1.4).
        if (e.code == 404) emptyList() else throw e
    }

    override suspend fun newReleases(): List<Section> =
        PageParsers.pageSections(client.post("browse", body { put("browseId", "FEmusic_new_releases") }))

    override suspend fun charts(): List<Section> =
        PageParsers.pageSections(client.post("browse", body { put("browseId", "FEmusic_charts") }))

    // ───────── Библиотека ─────────

    private fun requireLogin() {
        if (auth.state.value !is AuthState.LoggedIn) throw NotLoggedInException()
    }

    override suspend fun likedSongs(continuation: String?): Page<Track> {
        requireLogin()
        if (continuation != null) {
            val pass = synchronized(likedPasses) { likedPasses.remove(continuation) }
            val page = PageParsers.parseTrackPage(client.post("browse", JsonObject(emptyMap()), continuation, personal = LIKED_LOG), LikeStatus.LIKE)
            // неизвестный токен (проход начат не здесь): лайки добавляем, снятые не определяем
            return if (pass != null) trackLikedPage(page, pass) else trackLikedPage(page, null)
        }
        val pass = likes?.beginLikedPass()
        val page = PageParsers.parseTrackPage(client.post("browse", body { put("browseId", "FEmusic_liked_videos") }, personal = LIKED_LOG), LikeStatus.LIKE)
        if (page.items.isNotEmpty() || page.continuation != null) return trackLikedPage(page, pass)
        // Запасной путь: «VLLM» — тот же плейлист «Понравившиеся» в виде обычной страницы плейлиста.
        return trackLikedPage(PageParsers.parseTrackPage(client.post("browse", body { put("browseId", "VLLM") }, personal = LIKED_LOG), LikeStatus.LIKE), pass)
    }

    override suspend fun history(): List<Section> {
        requireLogin()
        return PageParsers.pageSections(client.post("browse", body { put("browseId", "FEmusic_history") }, personal = "история"))
    }

    /** Загружает все страницы списка библиотеки (с ограничением на число страниц). */
    private suspend fun libraryRoots(browseId: String): List<JsonElement> {
        requireLogin()
        val roots = ArrayList<JsonElement>()
        val what = "коллекция $browseId"
        var resp = client.post("browse", body { put("browseId", browseId) }, personal = what)
        roots += resp
        var pages = 1
        var token = shelfToken(resp)
        while (token != null && pages < MAX_LIBRARY_PAGES) {
            resp = client.post("browse", JsonObject(emptyMap()), token, personal = what)
            roots += resp
            pages++
            token = shelfToken(resp)
        }
        return roots
    }

    private fun shelfToken(resp: JsonElement): String? = ShelfParser.responseContinuation(resp)

    override suspend fun libraryPlaylists(): List<PlaylistSummary> =
        libraryRoots("FEmusic_liked_playlists").flatMap { PageParsers.libraryPlaylists(it) }.distinctBy { it.id }

    override suspend fun libraryAlbums(): List<AlbumSummary> =
        libraryRoots("FEmusic_liked_albums").flatMap { PageParsers.libraryAlbums(it) }.distinctBy { it.id }

    override suspend fun libraryArtists(): List<ArtistSummary> =
        libraryRoots("FEmusic_library_corpus_artists").flatMap { PageParsers.libraryArtists(it) }.distinctBy { it.id }

    override suspend fun rate(videoId: String, status: LikeStatus) {
        requireLogin()
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.NONE -> "like/removelike"
        }
        client.post(endpoint, body { put("target", buildJsonObject { put("videoId", videoId) }) }, personal = "оценка ($endpoint)")
    }

    override suspend fun likeStatusOf(videoId: String): LikeStatus? {
        if (auth.state.value !is AuthState.LoggedIn) return null
        val id = YoutubeLinks.videoIdOrSelf(videoId)
        val resp = client.post("next", body { put("videoId", id); put("isAudioOnly", true) }, personal = "статус оценки")
        return parseWatchLikeStatus(resp, id)
    }

    override suspend fun subscribeArtist(artistId: String, subscribe: Boolean) {
        requireLogin()
        // Артист может приходить как UC… или MPLAUC…; подписка — всегда на канал UC….
        val channelId = artistId.removePrefix("MPLA")
        client.post(if (subscribe) "subscription/subscribe" else "subscription/unsubscribe", body {
            put("channelIds", buildJsonArray { add(JsonPrimitive(channelId)) })
        }, personal = "подписка")
    }

    override suspend fun rateAlbumOrPlaylist(playlistId: String, status: LikeStatus) {
        requireLogin()
        val endpoint = when (status) {
            LikeStatus.LIKE -> "like/like"
            LikeStatus.DISLIKE -> "like/dislike"
            LikeStatus.NONE -> "like/removelike"
        }
        client.post(endpoint, body { put("target", buildJsonObject { put("playlistId", ItemParser.playlistIdOf(playlistId)) }) }, personal = "сохранение в библиотеку")
    }

    override suspend fun createPlaylist(title: String): String {
        requireLogin()
        val resp = client.post("playlist/create", body {
            put("title", title)
            put("description", "")
            put("privacyStatus", "PRIVATE")
        }, personal = "новый плейлист")
        return resp["playlistId"].str ?: throw InnertubeOperationException("YouTube Music не вернул id созданного плейлиста")
    }

    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {
        requireLogin()
        if (videoIds.isEmpty()) return
        val actions = buildJsonArray {
            videoIds.forEach { id ->
                add(buildJsonObject {
                    put("action", "ACTION_ADD_VIDEO")
                    put("addedVideoId", id)
                    put("dedupeOption", "DEDUPE_OPTION_SKIP")
                })
            }
        }
        editPlaylist(playlistId, actions)
    }

    override suspend fun removeFromPlaylist(playlistId: String, track: Track) {
        requireLogin()
        val setVideoId = track.setVideoId ?: throw InnertubeOperationException("У трека нет setVideoId — удалить из плейлиста нельзя")
        val actions = buildJsonArray {
            add(buildJsonObject {
                put("action", "ACTION_REMOVE_VIDEO")
                put("removedVideoId", track.videoId)
                put("setVideoId", setVideoId)
            })
        }
        editPlaylist(playlistId, actions)
    }

    private suspend fun editPlaylist(playlistId: String, actions: JsonArray) {
        val resp = client.post("browse/edit_playlist", body {
            put("playlistId", ItemParser.playlistIdOf(playlistId))
            put("actions", actions)
        }, personal = "правка плейлиста")
        val status = resp["status"].str
        if (status != null && status != "STATUS_SUCCEEDED") throw InnertubeOperationException("Правка плейлиста не удалась: $status")
    }

    private companion object {
        const val CHIP_TTL_MS = 30 * 60 * 1000L
        const val MAX_LIBRARY_PAGES = 30
        const val MAX_CLIP_ROWS = 5_000
        const val MAX_SONG_LISTS = 200
        const val ALBUM_SONGS_TIMEOUT_MS = 6_000L
        const val LIKED_LOG = "список «Мне нравится»"

        /** `PL…`/`OLAK…`/`RDCLAK…` → `VL…`; browseId других типов (MPSP…, UC…, FE…, VL…) не трогаем. */
        fun browseIdForPlaylist(id: String): String =
            if (id.startsWith("VL") || id.startsWith("MP") || id.startsWith("UC") || id.startsWith("FE")) id else "VL$id"
    }
}
