package com.volna.music.data.innertube

import com.volna.music.domain.model.Track
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Живые тесты: бьют в настоящий music.youtube.com от имени гостя.
 * По умолчанию пропускаются; запуск:
 *   VOLNA_LIVE_TESTS=1 ./gradlew testDebugUnitTest --tests '*InnertubeLiveTest*'
 * Google иногда отвечает 403 «Sorry…» (ограничение по IP) — тогда повторите позже.
 */
class InnertubeLiveTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private lateinit var repo: InnertubeMusicRepository

    /** Гостевой AuthRepository: visitorData берёт из /visitor_id. */
    private class GuestAuth(private val http: OkHttpClient, private val json: Json) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.Guest)
        private val visitor: String by lazy {
            val body = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${InnertubeConfig.CLIENT_VERSION}","hl":"ru","gl":"RU"}}}"""
            val req = Request.Builder().url("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .post(body.toRequestBody("application/json".toMediaType())).header("Origin", "https://music.youtube.com").build()
            http.newCall(req).execute().use {
                json.parseToJsonElement(it.body.string()).jsonObject["responseContext"]!!.jsonObject["visitorData"]!!.jsonPrimitive.content
            }
        }
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = mapOf("X-Goog-Visitor-Id" to visitor, "Origin" to origin)
        override suspend fun visitorData() = visitor
    }

    @Before fun setUp() {
        assumeTrue("Живые тесты выключены (VOLNA_LIVE_TESTS=1 чтобы включить)", System.getenv("VOLNA_LIVE_TESTS") == "1")
        InnertubeLog.sink = { _, m, e -> println("LOG: $m ${e ?: ""}") }
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        val auth = GuestAuth(http, json)
        repo = InnertubeMusicRepository(InnertubeClient(http, json, auth, InnertubeConfig(gl = "RU")), auth)
    }

    @Test fun search_suggestions() = runBlocking {
        val s = repo.searchSuggestions("daft p")
        println("suggestions: $s")
        assertTrue(s.isNotEmpty())
    }

    @Test fun search_all_filters_and_continuation() = runBlocking {
        val all = repo.search("daft punk one more time")
        println("ALL: " + all.sections.map { it.title to it.items.size })
        assertTrue(all.sections.isNotEmpty())
        val vids = repo.search("daft punk", SearchFilter.VIDEOS)
        println("VIDEOS: " + vids.sections.map { it.title to it.items.size } + " cont=" + (vids.continuation != null))
        assertTrue(vids.sections.isNotEmpty())
        vids.continuation?.let {
            val more = repo.search("daft punk", SearchFilter.VIDEOS, it)
            println("VIDEOS page2: " + more.sections.map { s -> s.title to s.items.size })
            assertTrue(more.sections.isNotEmpty())
        }
        val artists = repo.search("daft punk", SearchFilter.ARTISTS)
        assertTrue(artists.sections.flatMap { it.items }.any { it is BrowseItem.ArtistItem })
    }

    @Test fun radio_with_continuation_track_lyrics_related() = runBlocking {
        val id = "FGBhQbmPwH8"
        val page = repo.radio(videoId = id)
        println("radio: ${page.items.size} tracks, cont=${page.continuation != null}")
        assertTrue(page.items.size >= 10)
        page.continuation?.let {
            val p2 = repo.radio(continuation = it)
            println("radio page2: ${p2.items.size}")
            assertTrue(p2.items.isNotEmpty())
        }
        val t = repo.track("https://music.youtube.com/watch?v=$id")
        assertEquals(id, t.videoId)
        println("track: $t")
        val l = repo.lyrics(Track(id, "One More Time")).last()
        println("lyrics: ${l?.text?.take(60)} / ${l?.source}")
        println("related: " + repo.related(id).map { it.title })
    }

    @Test fun home_charts_new_releases_moods() = runBlocking {
        println("home: " + repo.home().items.map { it.title })
        val charts = repo.charts()
        println("charts: " + charts.map { it.title })
        assertTrue(charts.isNotEmpty())
        println("new: " + repo.newReleases().map { it.title })
        println("moods: " + repo.moodsAndGenres().size)
    }

    @Test fun artist_releases_by_date_and_all_tracks() = runBlocking {
        val macan = "UCV0KDpkCCF44lcF7mg9hltw"
        val state = kotlinx.coroutines.flow.MutableStateFlow(com.volna.music.domain.ArtistCatalog())
        com.volna.music.domain.ArtistCatalogLoader(repo).load(macan, state)
        val c = state.value
        val years = c.releases.map { it.year?.toIntOrNull() ?: 0 }
        val tracks = com.volna.music.domain.sortTracks(c.datedTracks(), com.volna.music.domain.TrackSort.NEWEST)
        println("releases=${c.releases.size} types=${c.releases.groupingBy { it.type }.eachCount()} failed=${c.failed.size} songs=${c.songs?.size} foreign=${c.foreignYears.size} tracks=${tracks.size}")
        println("first: " + tracks.take(5).map { "${it.title} (${it.album?.title})" })
        println("last: " + tracks.takeLast(5).map { "${it.title} (${it.album?.title})" })
        assertTrue(c.releases.size > 20)
        assertEquals(years.sortedDescending(), years)
        assertTrue(c.failed.isEmpty() && !c.listFailed && !c.songsFailed)
        assertTrue(tracks.size >= c.releases.size / 2)
    }

    @Test fun artist_and_playlist_pages() = runBlocking {
        val artists = repo.search("daft punk", SearchFilter.ARTISTS).sections.flatMap { it.items }.filterIsInstance<BrowseItem.ArtistItem>()
        val a = repo.artist(artists.first().artist.id)
        println("artist: ${a.name} sections=${a.sections.map { it.title }} radio=${a.radioPlaylistId}")
        assertTrue(a.name.isNotBlank())
        val c = repo.charts().flatMap { it.items }.filterIsInstance<BrowseItem.PlaylistItem>().first { it.playlist.id.startsWith("PL") }
        val p = repo.playlist(c.playlist.id)
        println("playlist: ${p.title} ${p.tracks.size} tracks cont=${p.continuation != null}")
        assertTrue(p.tracks.isNotEmpty())
        p.continuation?.let { println("playlist page2: " + repo.playlist(c.playlist.id, it).tracks.size) }
        Unit
    }
}
