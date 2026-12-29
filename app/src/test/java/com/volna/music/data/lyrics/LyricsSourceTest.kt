package com.volna.music.data.lyrics

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.catch
import com.volna.music.domain.model.Lyrics
import com.volna.music.data.innertube.InnertubeClient
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeLog
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.ui.FakeAuth
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

/** Порядок источников текста: YouTube со входом → LRCLIB → обычный текст. */
class LyricsSourceTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val track = Track("vid", "Song (Official Video)", listOf(ArtistRef(null, "Artist"), ArtistRef(null, "Second")), durationMs = 200_000)

    private val lrclibRequests = mutableListOf<HttpUrl>()
    private val youtubeClients = mutableListOf<String>()
    private var youtubeSynced = false
    private var youtubeTab = true
    private var youtubeFails = false
    private var lrclib: () -> Pair<Int, String> = { 200 to FOUND }

    @Before fun setUp() {
        InnertubeLog.sink = { _, _, _ -> }
    }

    private fun http() = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val (code, text) = if (req.url.host == "lrclib.net") {
            lrclibRequests += req.url
            lrclib()
        } else {
            if (youtubeFails) throw IOException("yt")
            val client = req.header("X-YouTube-Client-Name").orEmpty()
            youtubeClients += client
            200 to when {
                req.url.encodedPath.endsWith("/next") -> if (youtubeTab) NEXT else "{}"
                client != "67" -> if (youtubeSynced) SYNCED else "{}"
                else -> PLAIN
            }
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("m")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun repo(logged: Boolean, http: OkHttpClient = http()): InnertubeMusicRepository {
        val auth = FakeAuth(if (logged) AuthState.LoggedIn(Account("T")) else AuthState.Guest)
        val client = InnertubeClient(http, json, auth, InnertubeConfig(gl = "RU", retryBaseDelayMs = 1))
        return InnertubeMusicRepository(client, auth, null, LrcLib(http, json))
    }

    @Test fun youtube_timings_win_and_lrclib_is_not_asked() = runBlocking {
        youtubeSynced = true
        val l = repo(logged = true).lyrics(track).last()!!
        assertEquals(1_200L, l.synced!!.first().startMs)
        assertTrue(lrclibRequests.isEmpty())
    }

    @Test fun no_youtube_timings_uses_lrclib_and_keeps_youtube_text() = runBlocking {
        val l = repo(logged = true).lyrics(track).last()!!
        assertEquals(listOf(10_000L, 20_000L), l.synced!!.map { it.startMs })
        assertEquals("LRCLIB", l.source)
        assertEquals("plain text", l.text)
        val url = lrclibRequests.single()
        assertEquals(setOf("track_name", "artist_name"), url.queryParameterNames)
        assertEquals("Song", url.queryParameter("track_name"))
        assertEquals("Artist", url.queryParameter("artist_name"))
    }

    @Test fun guest_and_track_without_lyrics_tab_still_get_timings() = runBlocking {
        youtubeTab = false
        assertEquals("LRCLIB", repo(logged = false).lyrics(track).last()!!.source)
    }

    @Test fun youtube_error_falls_back_to_lrclib_or_is_rethrown() = runBlocking {
        youtubeFails = true
        assertEquals("LRCLIB", repo(logged = false).lyrics(track).last()!!.source)
        lrclib = { 200 to "[]" }
        assertTrue(runCatching { repo(logged = false).lyrics(track).toList() }.isFailure)
    }

    /** Значения потока и признак, что в конце был сбой. */
    private suspend fun collect(logged: Boolean = false): Pair<List<Lyrics?>, Boolean> {
        val values = mutableListOf<Lyrics?>()
        var failed = false
        repo(logged).lyrics(track).catch { failed = true }.collect { values += it }
        return values to failed
    }

    @Test fun lrclib_failure_or_mismatch_gives_plain_text_and_only_failure_is_retryable() = runBlocking {
        val failures = listOf<() -> Pair<Int, String>>(
            { throw IOException("down") }, { 500 to "oops" }, { 429 to "slow down" }, { 200 to "не json {" },
        )
        val misses = listOf<() -> Pair<Int, String>>(
            { 404 to "{}" }, { 200 to "[]" }, { 200 to FOUND.replace("200.0", "230.0") },
        )
        for ((answers, transient) in listOf(failures to true, misses to false)) {
            for (answer in answers) {
                lrclib = answer
                val (values, failed) = collect()
                assertEquals("plain text", values.single()!!.text)
                assertNull(values.single()!!.synced)
                assertEquals(transient, failed)
            }
        }
    }

    @Test fun plain_text_is_emitted_before_lrclib_answers() = runBlocking {
        val first = repo(logged = false).lyrics(track).first()!!
        assertEquals("plain text", first.text)
        assertNull(first.synced)
        assertTrue(lrclibRequests.isEmpty())
    }

    @Test fun transliteration_is_not_shown_instead_of_youtube_text() = runBlocking {
        lrclib = { 200 to FOUND.replace("one", "один").replace("two", "два") }
        val (values, failed) = collect()
        assertNull(values.single()!!.synced)
        assertFalse(failed)
    }

    @Test fun yo_is_retried_as_e_once_when_nothing_matched() = runBlocking {
        val yo = track.copy(title = "Ещё")
        lrclib = { 200 to if ('ё' in lrclibRequests.last().queryParameter("track_name")!!) "[]" else FOUND.replace("\"Song\"", "\"Еще\"") }
        assertEquals(2, LrcLib(http(), json).synced(yo)!!.size)
        assertEquals(listOf("Ещё", "Еще"), lrclibRequests.map { it.queryParameter("track_name") })
    }

    @Test fun cancellation_is_not_swallowed() = runBlocking {
        lrclib = { Thread.sleep(1_000); 200 to FOUND }
        var finished = false
        var cancelled = false
        val lib = LrcLib(http(), json)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            try {
                lib.synced(track)
                finished = true
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(200)
        job.cancel()
        job.join()
        assertFalse(finished)
        assertTrue(cancelled)
    }

    // ───────── приватность: что реально уходит по сети ─────────

    private var server: HttpServer? = null

    @After fun tearDown() {
        server?.stop(0)
    }

    @Test fun lrclib_request_has_no_cookies_or_auth() = runBlocking {
        val received = mutableMapOf<String, String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = s
        s.createContext("/") { ex ->
            ex.requestHeaders.forEach { (k, v) -> received[k.lowercase()] = v.joinToString() }
            val bytes = FOUND.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        // У общего клиента есть cookie — клиент LRCLIB не должен их брать.
        val shared = OkHttpClient.Builder()
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
                override fun loadForRequest(url: HttpUrl) =
                    listOf(Cookie.Builder().name("SAPISID").value("secret").domain(url.host).build())
            })
            .addInterceptor(Interceptor { chain ->
                val local = "http://127.0.0.1:${s.address.port}".toHttpUrl()
                val url = chain.request().url.newBuilder().scheme("http").host(local.host).port(local.port).build()
                chain.proceed(chain.request().newBuilder().url(url).build())
            })
            .build()
        assertEquals(2, LrcLib(shared, json).synced(track)!!.size)
        assertEquals("MusicPlayer/1.0", received["user-agent"])
        for (header in listOf("cookie", "authorization", "x-goog-visitor-id", "origin", "referer")) {
            assertFalse(header, header in received)
        }
    }

    private companion object {
        const val NEXT = """{"tabs":[{"tabRenderer":{"endpoint":{"browseEndpoint":{"browseId":"MPLYt_x"}}}}]}"""
        const val PLAIN = """{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"plain text"}]}}}"""
        const val SYNCED = """{"timedLyricsData":[{"lyricLine":"yt","cueRange":{"startTimeMilliseconds":"1200"}}]}"""
        const val FOUND = """[{"trackName":"Song","artistName":"Artist","albumName":"A","duration":200.0,"syncedLyrics":"[00:10.00] one\n[00:20.00] two"}]"""
    }
}
