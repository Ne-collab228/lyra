package com.volna.music.data.stream

import com.volna.music.data.innertube.InnertubeClient
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.data.innertube.parse.get
import com.volna.music.data.innertube.parse.str
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import com.volna.music.player.source.ChunkedRangeReader
import com.volna.music.player.source.RangeSource
import com.volna.music.player.source.RangeSourceRefresher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Живая проверка клипов гостем: поиск клипа настоящим резолвером и чтение видеодорожки целиком тем же
 * [ChunkedRangeReader], которым её читают плееры. Данные нигде не накапливаются и на диск не пишутся.
 * Запуск: VOLNA_LIVE_TESTS=1 ./gradlew testDebugUnitTest --tests '*ClipLiveTest*'
 */
class ClipLiveTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private lateinit var http: OkHttpClient
    private lateinit var resolver: ClipResolverImpl
    private lateinit var music: InnertubeMusicRepository

    private class GuestAuth(private val http: OkHttpClient, private val json: Json) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.Guest)
        private val visitor: String by lazy {
            val body = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${InnertubeConfig.CLIENT_VERSION}","hl":"ru"}}}"""
            val req = Request.Builder().url(InnertubeConfig.BASE_URL + "visitor_id?prettyPrint=false")
                .post(body.toRequestBody("application/json".toMediaType())).header("Origin", InnertubeConfig.ORIGIN).build()
            http.newCall(req).execute().use {
                URLDecoder.decode(json.parseToJsonElement(it.body.string())["responseContext"]["visitorData"].str!!, "UTF-8")
            }
        }
        override suspend fun completeLogin(cookies: String) = Unit
        override suspend fun logout() = Unit
        override suspend fun availableAccounts() = emptyList<Account>()
        override suspend fun selectAccount(account: Account) = Unit
        override suspend fun authHeaders(origin: String) = emptyMap<String, String>()
        override suspend fun visitorData() = visitor
    }

    @Before fun setUp() {
        assumeTrue("Живые тесты выключены (VOLNA_LIVE_TESTS=1 чтобы включить)", System.getenv("VOLNA_LIVE_TESTS") == "1")
        http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
        val auth = GuestAuth(http, json)
        val config = InnertubeConfig(gl = "RU")
        val client = InnertubeClient(http, json, auth, config)
        music = InnertubeMusicRepository(client, auth)
        val js = NewPipeJsPlayer(http)
        resolver = ClipResolverImpl(
            catalog = InnertubeClipCatalog(client, client),
            player = PlayerApi(http, json, auth, NoPoTokenProvider, js),
            freshPlayer = null,
            newPipe = NewPipeSource(http),
            probe = RangeClipProbe(RangeProbe(http)),
            js = js,
            loggedIn = { false },
        )
    }

    /** Читает дорожку с [from] до конца; возвращает число байт. */
    private fun read(s: ClipStream, from: Long, refresh: () -> ClipStream): Pair<Long, Int> {
        val reader = ChunkedRangeReader(
            http,
            RangeSource(s.url, s.requestHeaders, s.contentLength, CHUNK, s.expiresAtMs),
            RangeSourceRefresher {
                val n = refresh()
                if (n.itag != s.itag || n.contentLength != s.contentLength) throw IOException("формат сменился")
                RangeSource(n.url, n.requestHeaders, n.contentLength, CHUNK, n.expiresAtMs)
            },
        )
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        try {
            reader.open(from)
            while (true) {
                val n = reader.read(buffer, 0, buffer.size)
                if (n < 0) break
                total += n
            }
        } finally {
            reader.close()
        }
        return total to reader.refreshCount
    }

    private fun check(label: String, track: Track): Boolean = runBlocking {
        val s = try {
            resolver.clip(track)
        } catch (e: IOException) {
            println("CLIP | $label | ошибка: ${e.message}")
            return@runBlocking false
        }
        if (s == null) {
            println("CLIP | $label | клипа нет")
            return@runBlocking false
        }
        val length = s.contentLength!!
        val refresh = { runBlocking { resolver.invalidate(track.videoId); resolver.clip(track)!! } }
        val started = System.nanoTime()
        val (bytes, refreshed) = read(s, 0, refresh)
        val seconds = (System.nanoTime() - started) / 1e9
        val (tail, _) = read(s, length / 2, refresh)
        val speed = bytes * 8 / seconds / 1000
        val bitrate = length * 8.0 / (s.durationMs!! / 1000.0) / 1000
        println(
            "CLIP | $label | ${s.clipVideoId} | itag ${s.itag} ${s.width}x${s.height} | ${length / 1024} КБ | " +
                "прочитано ${bytes / 1024} КБ за %.1f с (%.0f кбит/с при битрейте %.0f) | с середины ${tail / 1024} КБ | обновлений $refreshed".format(seconds, speed, bitrate),
        )
        assertEquals(length, bytes)
        assertEquals(length - length / 2, tail)
        assertTrue("читается медленнее, чем играет", speed > bitrate)
        true
    }

    private fun video(id: String, title: String) = Track(id, title, isVideo = true)

    @Test fun clips_read_whole_with_seek() {
        val done = listOf(
            "Rick Astley (клип)" to video("dQw4w9WgXcQ", "Never Gonna Give You Up"),
            "Blinding Lights (клип)" to video("4NRXx6U8ABQ", "Blinding Lights"),
            "Imagine Dragons Believer (клип)" to video("7wtfhZwyrcc", "Believer"),
            "bad guy (клип)" to video("DyDfgMOUjCI", "bad guy"),
            "Official Audio (статика)" to video("ZZMj3GjGTVU", "Minor (Official Audio)"),
        ).count { (label, track) -> check(label, track) }
        assertTrue("прочитано целиком только $done клипа", done >= 3)
    }

    @Test fun songs_find_clip_or_nothing(): Unit = runBlocking {
        val songs = listOf(
            "rick astley never gonna give you up", "the weeknd blinding lights", "billie eilish bad guy",
            "a-ha take on me", "luis fonsi despacito", "NXGHT SOLTA slowed",
        )
        for (q in songs) {
            val found = music.search(q, SearchFilter.ALL).sections.flatMap { it.items }
                .mapNotNull { (it as? BrowseItem.TrackItem)?.track }
                .firstOrNull { !it.isVideo }
            // гостю поиск «Песни» недоступен: если песни в выдаче нет, берём статичную обложку по известному id
            val song = found ?: KNOWN[q] ?: continue
            check("${song.artistsText} — ${song.title} (${(song.durationMs ?: 0) / 1000} с)", song)
        }
    }

    private companion object {
        const val CHUNK = 2L * 1024 * 1024
        val KNOWN = mapOf(
            "rick astley never gonna give you up" to
                Track("lYBUbBu4W08", "Never Gonna Give You Up", listOf(ArtistRef(null, "Rick Astley")), durationMs = 214_000),
            "the weeknd blinding lights" to
                Track("J7p4bzqLvCw", "Blinding Lights", listOf(ArtistRef(null, "The Weeknd")), durationMs = 200_000),
        )
    }
}
