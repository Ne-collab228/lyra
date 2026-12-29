package com.volna.music.data.innertube

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** Репозиторий целиком: поддельный HTTP отдаёт фикстуры, проверяем запросы и результат. */
class RepositoryTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    class Recorded(val url: okhttp3.HttpUrl, val headers: okhttp3.Headers, val body: JsonObject) {
        val path: String get() = url.encodedPath.removePrefix("/youtubei/v1/")
    }

    private class FakeAuth(logged: Boolean) : AuthRepository {
        override val state: StateFlow<AuthState> =
            MutableStateFlow(if (logged) AuthState.LoggedIn(Account("Test")) else AuthState.Guest)
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = mapOf(
            "X-Goog-Visitor-Id" to "VISITOR%3D%3D", "Origin" to origin, "Authorization" to "SAPISIDHASH test",
        )
        override suspend fun visitorData() = "VISITOR%3D%3D"
    }

    private val requests = ArrayList<Recorded>()

    /** handler получает запрос и возвращает (код, тело) либо бросает IOException. */
    private var handler: (Recorded) -> Pair<Int, String> = { 200 to "{}" }

    private fun repo(logged: Boolean = false, cfg: InnertubeConfig = InnertubeConfig(gl = "RU", retryBaseDelayMs = 1), likes: com.volna.music.data.likes.LikeStateStore? = null): InnertubeMusicRepository {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req: Request = chain.request()
            val buf = Buffer()
            req.body!!.writeTo(buf)
            val rec = Recorded(req.url, req.headers, json.parseToJsonElement(buf.readUtf8()).jsonObject)
            requests += rec
            val (code, text) = handler(rec)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
        val auth = FakeAuth(logged)
        return InnertubeMusicRepository(InnertubeClient(http, json, auth, cfg), auth, likes)
    }

    @Before fun setUp() {
        InnertubeLog.sink = { _, _, _ -> }
        requests.clear()
        handler = { 200 to "{}" }
    }

    private fun fx(name: String) = Fixtures.text(name)

    // ───────── запросы ─────────

    /** Страница выпусков: берётся сортировка «По давности», дальше сетка догружается по токенам. */
    @Test fun artistReleases_sorted_by_date_and_paged() = runBlocking {
        fun card(id: String) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$id"}]},"subtitle":{"runs":[{"text":"Сингл"},{"text":" • "},{"text":"2025"}]},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}"""
        fun option(key: String, token: String) = """{"musicMultiSelectMenuItemRenderer":{"formItemEntityKey":"$key",
            "selectedCommand":{"commandExecutorCommand":{"commands":[{"browseSectionListReloadEndpoint":{"continuation":{"reloadContinuationData":{"continuation":"$token"}}}}]}}}}"""
        fun next(token: String) = """"continuations":[{"nextContinuationData":{"continuation":"$token"}}]"""
        handler = { r ->
            200 to when (r.url.queryParameter("continuation")) {
                null -> """{"contents":{"sectionListRenderer":{"header":{"options":[${option("EhxNUEFEVUMxLVNPUlRfVFlQRV9SRUxFQVNFX1RJVExFX1NPUlRfT1JERVJfQVNDRU5ESU5H", "BYNAME")},${option("EhxNUEFEVUMxLVNPUlRfVFlQRV9PUklHSU5BTF9SRUxFQVNFX0RBVEVfU09SVF9PUkRFUl9ERVNDRU5ESU5H", "BYDATE")}]},
                    "contents":[{"gridRenderer":{"items":[${card("MPREb_default")}]}}]}}}"""
                "BYDATE" -> """{"continuationContents":{"sectionListContinuation":{"contents":[{"gridRenderer":{"items":[${card("MPREb_new")}],${next("P2")}}}]}}}"""
                "P2" -> """{"continuationContents":{"gridContinuation":{"items":[${card("MPREb_old")}],${next("P3")}}}}"""
                else -> """{"continuationContents":{"sectionListContinuation":{"contents":[{"itemSectionRenderer":{"contents":[{"messageRenderer":{}}]}}]}}}"""
            }
        }
        val repo = repo()
        val first = repo.artistReleases("UC1")
        assertEquals("MPADUC1", requests.first().body["browseId"]!!.jsonPrimitive.content)
        assertEquals(listOf("MPREb_new"), first.items.map { it.id })
        assertEquals("2025", first.items.single().year)
        val second = repo.artistReleases("UC1", first.continuation)
        assertEquals(listOf("MPREb_old"), second.items.map { it.id })
        try {
            repo.artistReleases("UC1", second.continuation)
            fail("сообщение об ошибке вместо продолжения не должно считаться концом списка")
        } catch (e: InnertubeOperationException) {
            assertNotNull(e.message)
        }
    }

    @Test fun request_has_context_headers_and_auth() = runBlocking {
        handler = { 200 to fx("suggestions.json") }
        val r = repo(cfg = InnertubeConfig(gl = "KZ", retryBaseDelayMs = 1))
        val s = r.searchSuggestions("daft p")
        assertEquals("daft punk", s.first())
        val q = requests.single()
        assertEquals("music/get_search_suggestions", q.path)
        assertEquals("false", q.url.queryParameter("prettyPrint"))
        assertEquals("daft p", q.body["input"]!!.jsonPrimitive.content)
        val c = q.body["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("WEB_REMIX", c["clientName"]!!.jsonPrimitive.content)
        assertEquals(InnertubeConfig.CLIENT_VERSION, c["clientVersion"]!!.jsonPrimitive.content)
        assertEquals("ru", c["hl"]!!.jsonPrimitive.content)
        assertEquals("KZ", c["gl"]!!.jsonPrimitive.content)
        // visitorData в теле — декодированный
        assertEquals("VISITOR==", c["visitorData"]!!.jsonPrimitive.content)
        assertEquals("VISITOR%3D%3D", q.headers["X-Goog-Visitor-Id"])
        assertEquals("SAPISIDHASH test", q.headers["Authorization"])
        assertEquals("https://music.youtube.com", q.headers["Origin"])
        assertEquals("67", q.headers["X-YouTube-Client-Name"])
        assertEquals(InnertubeConfig.CLIENT_VERSION, q.headers["X-YouTube-Client-Version"])
    }

    @Test fun blank_hl_gl_are_omitted() = runBlocking {
        handler = { 200 to "{}" }
        repo(cfg = InnertubeConfig(hl = "", gl = "", retryBaseDelayMs = 1)).newReleases()
        val c = requests.single().body["context"]!!.jsonObject["client"]!!.jsonObject
        assertFalse("hl" in c)
        assertFalse("gl" in c)
    }

    // ───────── поиск ─────────

    @Test fun search_all_then_filter_uses_chip_params_from_response_and_caches_them() = runBlocking {
        handler = { rec ->
            val p = rec.body["params"]?.jsonPrimitive?.content
            200 to when (p) {
                null -> fx("search_all.json")
                "EgWKAQIQAWoIEAQQBRAVEBE%3D" -> fx("search_videos.json")
                "EgWKAQIgAWoIEAQQBRAVEBE%3D" -> fx("search_artists.json")
                else -> "{}"
            }
        }
        val r = repo()
        val all = r.search("daft punk")
        assertTrue(all.sections.isNotEmpty())
        // фильтр: params берутся из чипов предыдущего ответа, второго неотфильтрованного запроса нет
        val vids = r.search("daft punk", SearchFilter.VIDEOS)
        assertEquals(2, requests.size)
        assertEquals("EgWKAQIQAWoIEAQQBRAVEBE%3D", requests[1].body["params"]!!.jsonPrimitive.content)
        assertTrue(vids.sections.flatMap { it.items }.all { it is BrowseItem.TrackItem && it.track.isVideo })
        assertNotNull(vids.continuation)
        val artists = r.search("another query", SearchFilter.ARTISTS)
        assertEquals(3, requests.size)
        assertTrue(artists.sections.flatMap { it.items }.all { it is BrowseItem.ArtistItem })
    }

    @Test fun search_filter_without_chip_falls_back_to_filtering_full_results() = runBlocking {
        handler = { 200 to fx("search_all.json") }
        val r = repo()
        // у гостя нет чипа «Песни» — полная выдача фильтруется локально (песен там нет — но и не падаем)
        val songs = r.search("daft punk", SearchFilter.SONGS)
        assertTrue(songs.sections.isEmpty())
        assertEquals(1, requests.size)
        assertTrue("params не отправлялся", requests.none { "params" in it.body })
        // для видео из полной выдачи
        val vids = r.search("daft punk", SearchFilter.VIDEOS)
        // чип «Видео» найден в ответе → второй запрос уже с params (которые вернут ту же фикстуру)
        assertTrue(vids.sections.isNotEmpty() || requests.last().body.containsKey("params"))
    }

    @Test fun search_continuation_uses_ctoken_query() = runBlocking {
        handler = { 200 to fx("search_videos.json") }
        val res = repo().search("x", SearchFilter.ALL, continuation = "TOK/+=")
        assertEquals("search", requests.single().path)
        assertEquals("TOK/+=", requests.single().url.queryParameter("ctoken"))
        assertEquals("TOK/+=", requests.single().url.queryParameter("continuation"))
        assertTrue(res.sections.isNotEmpty())
    }

    @Test fun blank_query_makes_no_request() = runBlocking {
        assertTrue(repo().search("  ").sections.isEmpty())
        assertTrue(repo().searchSuggestions("").isEmpty())
        assertTrue(requests.isEmpty())
    }

    // ───────── радио, трек, текст ─────────

    @Test fun radio_from_videoId_builds_RDAMVM_and_params() = runBlocking {
        handler = { 200 to fx("next_radio.json") }
        val page = repo().radio(videoId = "FGBhQbmPwH8")
        val b = requests.single().body
        assertEquals("next", requests.single().path)
        assertEquals("RDAMVMFGBhQbmPwH8", b["playlistId"]!!.jsonPrimitive.content)
        assertEquals("FGBhQbmPwH8", b["videoId"]!!.jsonPrimitive.content)
        assertEquals("wAEB", b["params"]!!.jsonPrimitive.content)
        assertEquals("true", b["isAudioOnly"]!!.jsonPrimitive.content)
        assertTrue(page.items.size > 3)
        assertNotNull(page.continuation)
    }

    @Test fun radio_continuation_sends_token_in_query_only() = runBlocking {
        handler = { 200 to fx("next_radio_continuation.json") }
        val page = repo().radio(continuation = "CTOK")
        assertEquals("CTOK", requests.single().url.queryParameter("ctoken"))
        assertFalse("videoId" in requests.single().body)
        assertTrue(page.items.isNotEmpty())
    }

    @Test fun radio_from_plain_playlist_has_no_radio_params() = runBlocking {
        handler = { 200 to fx("next_radio.json") }
        repo().radio(playlistId = "PLabc")
        assertFalse("params" in requests.single().body)
        repo().radio(playlistId = "RDEMabc")
        assertEquals("wAEB", requests.last().body["params"]!!.jsonPrimitive.content)
    }

    @Test fun radio_requires_an_id() {
        try {
            runBlocking { repo().radio() }
            fail("ожидали IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun track_accepts_links_and_picks_matching_video() = runBlocking {
        handler = { 200 to fx("next_track.json") }
        val t = repo().track("https://music.youtube.com/watch?v=FGBhQbmPwH8&si=x")
        assertEquals("FGBhQbmPwH8", requests.single().body["videoId"]!!.jsonPrimitive.content)
        assertEquals("One More Time", t.title)
    }

    @Test fun track_missing_in_response_throws_parse_exception() {
        handler = { 200 to "{}" }
        try {
            runBlocking { repo().track("abcdefghijk") }
            fail()
        } catch (_: InnertubeParseException) {
        }
    }

    @Test fun lyrics_goes_through_next_tab_then_browse_and_caches_tabs() = runBlocking {
        handler = { rec ->
            200 to if (rec.path == "next") fx("next_radio.json") else fx("lyrics.json")
        }
        val r = repo()
        val l = r.lyrics(Track("FGBhQbmPwH8", "One More Time")).last()!!
        assertTrue(l.text.startsWith("One more time"))
        assertEquals(listOf("next", "browse"), requests.map { it.path })
        assertEquals("MPLYt_FY0XZwCKdnl", requests[1].body["browseId"]!!.jsonPrimitive.content)
        // related использует ту же вкладку из кэша: без второго next
        handler = { 200 to fx("related.json") }
        assertTrue(r.related("FGBhQbmPwH8").isEmpty())
        assertEquals(listOf("next", "browse", "browse"), requests.map { it.path })
        assertEquals("MPTRt_FY0XZwCKdnl", requests[2].body["browseId"]!!.jsonPrimitive.content)
    }

    @Test fun lyrics_null_when_no_lyrics_tab() = runBlocking {
        handler = { 200 to fx("next_track.json") }
        assertEquals(null, repo().lyrics(Track("FGBhQbmPwH8", "One More Time")).last())
    }

    // ───────── страницы ─────────

    @Test fun playlist_browse_id_gets_VL_prefix_and_continuation_is_token_only() = runBlocking {
        handler = { 200 to fx("playlist.json") }
        val r = repo()
        r.playlist("PL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m")
        assertEquals("VLPL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m", requests.last().body["browseId"]!!.jsonPrimitive.content)
        r.playlist("VLPLxyz")
        assertEquals("VLPLxyz", requests.last().body["browseId"]!!.jsonPrimitive.content)
        r.playlist("MPSPPLabc")
        assertEquals("MPSPPLabc", requests.last().body["browseId"]!!.jsonPrimitive.content)
        handler = { 200 to fx("synthetic_liked_continuation.json") }
        val more = r.playlist("PLx", continuation = "T")
        assertEquals("T", requests.last().url.queryParameter("ctoken"))
        assertFalse("browseId" in requests.last().body)
        assertEquals(listOf("lk3"), more.tracks.map { it.videoId })
    }

    @Test fun browse_sends_params() = runBlocking {
        handler = { 200 to fx("new_releases.json") }
        val s = repo().browse(BrowseEndpoint("FEmusic_new_releases_videos", "PARAMS"))
        assertEquals("PARAMS", requests.single().body["params"]!!.jsonPrimitive.content)
        assertTrue(s.isNotEmpty())
    }

    @Test fun home_and_home_continuation() = runBlocking {
        handler = { 200 to fx("home.json") }
        val r = repo()
        val p = r.home()
        assertEquals("FEmusic_home", requests.single().body["browseId"]!!.jsonPrimitive.content)
        assertEquals(1, p.items.size)
        r.home("HOME_TOKEN")
        assertEquals("HOME_TOKEN", requests.last().url.queryParameter("continuation"))
    }

    @Test fun moods_404_for_guest_gives_empty_list() = runBlocking {
        handler = { 404 to """{"error":{"code":404}}""" }
        assertTrue(repo().moodsAndGenres().isEmpty())
    }

    @Test fun moods_other_errors_propagate() {
        handler = { 500 to "x" }
        try {
            runBlocking { repo(cfg = InnertubeConfig(maxAttempts = 1)).moodsAndGenres() }
            fail()
        } catch (e: InnertubeHttpException) {
            assertEquals(500, e.code)
        }
    }

    @Test fun charts_and_new_releases() = runBlocking {
        handler = { rec -> 200 to if (rec.body["browseId"]!!.jsonPrimitive.content == "FEmusic_charts") fx("charts.json") else fx("new_releases.json") }
        val r = repo()
        assertTrue(r.charts().any { it.title == "Топ исполнителей" })
        assertTrue(r.newReleases().any { it.title == "Видеоклипы" })
    }

    // ───────── ошибки и ретраи ─────────

    @Test fun retries_on_5xx_then_succeeds() = runBlocking {
        var n = 0
        handler = { if (++n < 3) 503 to "busy" else 200 to fx("suggestions.json") }
        assertTrue(repo().searchSuggestions("a").isNotEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun retries_on_io_error_then_succeeds() = runBlocking {
        var n = 0
        handler = { if (++n < 2) throw IOException("reset") else 200 to fx("suggestions.json") }
        assertTrue(repo().searchSuggestions("a").isNotEmpty())
        assertEquals(2, requests.size)
    }

    @Test fun io_error_after_all_attempts_is_network_exception() {
        handler = { throw IOException("offline") }
        try {
            runBlocking { repo().searchSuggestions("a") }
            fail()
        } catch (e: InnertubeNetworkException) {
            assertEquals(3, requests.size)
            assertTrue(e.message!!.contains("offline"))
        }
    }

    @Test fun http_403_is_not_retried() {
        handler = { 403 to "<html>Sorry...</html>" }
        try {
            runBlocking { repo().searchSuggestions("a") }
            fail()
        } catch (e: InnertubeHttpException) {
            assertEquals(403, e.code)
            assertEquals(1, requests.size)
        }
    }

    @Test fun non_json_body_is_parse_exception() {
        handler = { 200 to "<html>not json</html>" }
        try {
            runBlocking { repo().searchSuggestions("a") }
            fail()
        } catch (_: InnertubeParseException) {
        }
    }

    // ───────── библиотека ─────────

    @Test fun guest_gets_NotLoggedInException_for_library_methods() {
        val r = repo(logged = false)
        val t = Track("abcdefghijk", "t", setVideoId = "s")
        val calls: List<suspend () -> Unit> = listOf(
            { r.likedSongs() }, { r.history() }, { r.libraryPlaylists() }, { r.libraryAlbums() }, { r.libraryArtists() },
            { r.rate("abcdefghijk", LikeStatus.LIKE) }, { r.createPlaylist("x") },
            { r.addToPlaylist("PLx", listOf("abcdefghijk")) }, { r.removeFromPlaylist("PLx", t) },
        )
        for ((i, c) in calls.withIndex()) {
            try {
                runBlocking { c() }
                fail("вызов #$i не бросил исключение")
            } catch (_: NotLoggedInException) {
            }
        }
        assertTrue("сеть не трогали", requests.isEmpty())
    }

    @Test fun rate_maps_to_endpoints() = runBlocking {
        val r = repo(logged = true)
        r.rate("abcdefghijk", LikeStatus.LIKE)
        r.rate("abcdefghijk", LikeStatus.DISLIKE)
        r.rate("abcdefghijk", LikeStatus.NONE)
        assertEquals(listOf("like/like", "like/dislike", "like/removelike"), requests.map { it.path })
        assertEquals("abcdefghijk", requests[0].body["target"]!!.jsonObject["videoId"]!!.jsonPrimitive.content)
    }

    @Test fun subscribe_artist_maps_to_endpoints() = runBlocking {
        val r = repo(logged = true)
        r.subscribeArtist("UCabc", true)
        r.subscribeArtist("MPLAUCabc", false)
        assertEquals(listOf("subscription/subscribe", "subscription/unsubscribe"), requests.map { it.path })
        assertEquals("UCabc", requests[0].body["channelIds"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("UCabc", requests[1].body["channelIds"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test fun rate_album_or_playlist_uses_playlistId_target() = runBlocking {
        val r = repo(logged = true)
        r.rateAlbumOrPlaylist("VLPLxyz", LikeStatus.LIKE)
        r.rateAlbumOrPlaylist("OLAK5uy_abc", LikeStatus.NONE)
        assertEquals(listOf("like/like", "like/removelike"), requests.map { it.path })
        assertEquals("PLxyz", requests[0].body["target"]!!.jsonObject["playlistId"]!!.jsonPrimitive.content)
        assertEquals("OLAK5uy_abc", requests[1].body["target"]!!.jsonObject["playlistId"]!!.jsonPrimitive.content)
    }

    @Test fun guest_cannot_subscribe_or_rate_playlist() {
        val r = repo(logged = false)
        for (c in listOf<suspend () -> Unit>({ r.subscribeArtist("UCabc", true) }, { r.rateAlbumOrPlaylist("PLx", LikeStatus.LIKE) })) {
            try { runBlocking { c() }; fail("нет исключения") } catch (_: NotLoggedInException) {}
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun liked_songs_first_page_and_continuation() = runBlocking {
        handler = { rec -> 200 to if (rec.url.queryParameter("ctoken") != null) fx("synthetic_liked_continuation.json") else fx("synthetic_liked.json") }
        val r = repo(logged = true)
        val p1 = r.likedSongs()
        assertEquals("FEmusic_liked_videos", requests[0].body["browseId"]!!.jsonPrimitive.content)
        assertEquals("LIKED_TOKEN_1", p1.continuation)
        assertEquals(LikeStatus.LIKE, p1.items[0].likeStatus)
        val p2 = r.likedSongs(p1.continuation)
        assertEquals("LIKED_TOKEN_1", requests[1].url.queryParameter("ctoken"))
        assertEquals(listOf("lk3"), p2.items.map { it.videoId })
    }

    // ───────── единое хранилище лайков ─────────

    private fun liked(rec: Recorded) = 200 to
        if (rec.url.queryParameter("ctoken") != null) fx("synthetic_liked_continuation.json") else fx("synthetic_liked.json")

    @Test fun wave_track_without_likeStatus_is_LIKE_when_in_youtube_liked_list() = runBlocking {
        val store = com.volna.music.data.likes.LikeStateStore.forTest()
        handler = ::liked
        val r = repo(logged = true, likes = store)
        val waveTrack = Track("lk2", "From wave") // как из радио/волны: likeStatus не пришёл
        assertEquals(LikeStatus.NONE, store.resolve(waveTrack))
        r.likedSongs()
        assertEquals(LikeStatus.LIKE, store.resolve(waveTrack))
    }

    @Test fun like_removed_in_youtube_becomes_NONE_after_full_sync_only() = runBlocking {
        val store = com.volna.music.data.likes.LikeStateStore.forTest(ratedGraceMs = 0)
        handler = ::liked
        val r = repo(logged = true, likes = store)
        store.recordParsed("gone", LikeStatus.LIKE) // знали как лайк, в списке YouTube его уже нет
        Thread.sleep(5)
        // неполный проход (только первая страница) ничего не снимает
        val p1 = r.likedSongs()
        assertEquals(LikeStatus.LIKE, store.get("gone"))
        // полный: первая страница + продолжение до конца
        val p2 = r.likedSongs(p1.continuation)
        assertEquals(null, p2.continuation)
        assertEquals(LikeStatus.NONE, store.get("gone"))
        assertEquals(LikeStatus.LIKE, store.get("lk1")); assertEquals(LikeStatus.LIKE, store.get("lk3"))
    }

    @Test fun continuation_with_unknown_token_does_not_remove_likes() = runBlocking {
        val store = com.volna.music.data.likes.LikeStateStore.forTest()
        handler = ::liked
        val r = repo(logged = true, likes = store)
        store.recordParsed("gone", LikeStatus.LIKE)
        Thread.sleep(5)
        r.likedSongs("LIKED_TOKEN_1")
        assertEquals(LikeStatus.LIKE, store.get("gone"))
        assertEquals(LikeStatus.LIKE, store.get("lk3"))
    }

    @Test fun likeStatusOf_reads_next_overlay_actions_likeButtonRenderer() = runBlocking {
        handler = { 200 to fx("next_track.json").replace("\"likeStatus\":\"INDIFFERENT\"", "\"likeStatus\":\"LIKE\"") }
        assertEquals(LikeStatus.LIKE, repo(logged = true).likeStatusOf("FGBhQbmPwH8"))
        val q = requests.single()
        assertEquals("next", q.path)
        assertEquals("FGBhQbmPwH8", q.body["videoId"]!!.jsonPrimitive.content)
        handler = { 200 to fx("next_track.json") }
        assertEquals(LikeStatus.NONE, repo(logged = true).likeStatusOf("FGBhQbmPwH8"))
        // чужой videoId в рендерере — не наш статус
        assertEquals(null, repo(logged = true).likeStatusOf("other_video"))
    }

    @Test fun likeStatusOf_guest_makes_no_request() = runBlocking {
        assertEquals(null, repo(logged = false).likeStatusOf("FGBhQbmPwH8"))
        assertTrue(requests.isEmpty())
    }

    @Test fun parsed_menu_likeStatus_goes_to_store_for_logged_in_user() = runBlocking {
        val store = com.volna.music.data.likes.LikeStateStore.forTest()
        val body = fx("next_track.json").replace(
            "\"menu\":{\"menuRenderer\":{\"items\":[",
            "\"menu\":{\"menuRenderer\":{\"items\":[{\"toggleMenuServiceItemRenderer\":{\"defaultServiceEndpoint\":{\"likeEndpoint\":{\"status\":\"LIKE\"}}}},{\"likeButtonRenderer\":{\"likeStatus\":\"LIKE\",\"target\":{\"videoId\":\"FGBhQbmPwH8\"}}},",
        )
        handler = { 200 to body }
        repo(logged = true, likes = store).radio(videoId = "FGBhQbmPwH8")
        assertEquals(LikeStatus.LIKE, store.get("FGBhQbmPwH8"))
    }

    @Test fun liked_songs_falls_back_to_VLLM_when_empty() = runBlocking {
        handler = { rec -> 200 to if (rec.body["browseId"]?.jsonPrimitive?.content == "VLLM") fx("synthetic_liked.json") else "{}" }
        val p = repo(logged = true).likedSongs()
        assertEquals(listOf("FEmusic_liked_videos", "VLLM"), requests.map { it.body["browseId"]!!.jsonPrimitive.content })
        assertEquals(2, p.items.size)
    }

    @Test fun history_sections() = runBlocking {
        handler = { 200 to fx("synthetic_history.json") }
        val s = repo(logged = true).history()
        assertEquals("FEmusic_history", requests.single().body["browseId"]!!.jsonPrimitive.content)
        assertEquals(listOf("Сегодня", "Вчера"), s.map { it.title })
    }

    @Test fun library_playlists_follow_continuations() = runBlocking {
        handler = { rec -> 200 to if (rec.url.queryParameter("ctoken") != null) fx("synthetic_library_playlists_continuation.json") else fx("synthetic_library_playlists.json") }
        val pls = repo(logged = true).libraryPlaylists()
        assertEquals(3, pls.size)
        assertEquals("FEmusic_liked_playlists", requests[0].body["browseId"]!!.jsonPrimitive.content)
        assertEquals(2, requests.size)
    }

    @Test fun library_albums_and_artists_browse_ids() = runBlocking {
        handler = { rec -> 200 to if (rec.body["browseId"]!!.jsonPrimitive.content == "FEmusic_liked_albums") fx("synthetic_library_albums.json") else fx("synthetic_library_artists.json") }
        val r = repo(logged = true)
        assertEquals(2, r.libraryAlbums().size)
        assertEquals(2, r.libraryArtists().size)
        assertEquals("FEmusic_library_corpus_artists", requests.last().body["browseId"]!!.jsonPrimitive.content)
    }

    @Test fun create_playlist_returns_id() = runBlocking {
        handler = { 200 to fx("synthetic_create_playlist.json") }
        val id = repo(logged = true).createPlaylist("Мой")
        assertEquals("PLnewplaylist00000000001", id)
        val b = requests.single().body
        assertEquals("playlist/create", requests.single().path)
        assertEquals("Мой", b["title"]!!.jsonPrimitive.content)
        assertEquals("PRIVATE", b["privacyStatus"]!!.jsonPrimitive.content)
    }

    @Test fun add_and_remove_from_playlist_bodies() = runBlocking {
        handler = { 200 to fx("synthetic_edit_ok.json") }
        val r = repo(logged = true)
        r.addToPlaylist("VLPLx", listOf("aaaaaaaaaaa", "bbbbbbbbbbb"))
        var b = requests.last().body
        assertEquals("browse/edit_playlist", requests.last().path)
        assertEquals("PLx", b["playlistId"]!!.jsonPrimitive.content)
        val actions = b["actions"]!!.jsonArray
        assertEquals(2, actions.size)
        assertEquals("ACTION_ADD_VIDEO", actions[0].jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals("bbbbbbbbbbb", actions[1].jsonObject["addedVideoId"]!!.jsonPrimitive.content)
        r.removeFromPlaylist("PLx", Track("aaaaaaaaaaa", "t", setVideoId = "SV7"))
        b = requests.last().body
        val a = b["actions"]!!.jsonArray[0].jsonObject
        assertEquals("ACTION_REMOVE_VIDEO", a["action"]!!.jsonPrimitive.content)
        assertEquals("SV7", a["setVideoId"]!!.jsonPrimitive.content)
        assertEquals("aaaaaaaaaaa", a["removedVideoId"]!!.jsonPrimitive.content)
    }

    @Test fun remove_without_setVideoId_and_failed_status_throw() {
        val r = repo(logged = true)
        try {
            runBlocking { r.removeFromPlaylist("PLx", Track("aaaaaaaaaaa", "t")) }
            fail()
        } catch (_: InnertubeOperationException) {
        }
        handler = { 200 to fx("synthetic_edit_fail.json") }
        try {
            runBlocking { r.addToPlaylist("PLx", listOf("aaaaaaaaaaa")) }
            fail()
        } catch (e: InnertubeOperationException) {
            assertTrue(e.message!!.contains("STATUS_FAILED"))
        }
    }
}
