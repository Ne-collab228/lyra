package com.volna.music.wave

import com.volna.music.data.innertube.InnertubeClient
import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeLog
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBusImpl
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.wave.core.ArtistLangIndex
import com.volna.music.wave.core.CandSource
import com.volna.music.wave.source.CandidateProvider
import com.volna.music.wave.source.Tagger
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Живая диагностика волны против настоящего music.youtube.com (гость). По умолчанию пропускается:
 *   VOLNA_LIVE_TESTS=1 ./gradlew testDebugUnitTest --tests '*WaveLiveProbeTest*' -i
 * 1) пробует каждый источник кандидатов и печатает сколько треков вернул/распарсилось;
 * 2) гоняет настоящий WaveEngineImpl с профилем «≈300 лайков по нескольким артистам» и печатает доли в первых 50 треках.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveLiveProbeTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private lateinit var repo: InnertubeMusicRepository
    private lateinit var client: InnertubeClient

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
        assumeTrue("Живые тесты выключены (VOLNA_LIVE_TESTS=1)", System.getenv("VOLNA_LIVE_TESTS") == "1")
        InnertubeLog.sink = { _, m, e -> println("ITLOG: $m ${e ?: ""}") }
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        val auth = GuestAuth(http, json)
        client = InnertubeClient(http, json, auth, InnertubeConfig(gl = "RU"))
        repo = InnertubeMusicRepository(client, auth)
    }

    private suspend fun <T> probe(name: String, block: suspend () -> T, count: (T) -> String) {
        val t0 = System.currentTimeMillis()
        try { println("PROBE %-28s %s (%d ms)".format(name, count(block()), System.currentTimeMillis() - t0)) }
        catch (e: Throwable) { println("PROBE %-28s FAIL %s: %s".format(name, e.javaClass.simpleName, e.message?.take(160))) }
    }

    private suspend fun artistIds(names: List<String>): List<Pair<String, String>> = names.mapNotNull { n ->
        repo.search(n, SearchFilter.ARTISTS).sections.flatMap { it.items }.filterIsInstance<BrowseItem.ArtistItem>().firstOrNull()?.artist?.let { it.id to it.name }
    }

    @Test fun probeSources() = runBlocking {
        val cfg = WaveConfig()
        val provider = CandidateProvider(repo, cfg, Tagger(cfg, ArtistLangIndex()) { System.currentTimeMillis() }, { System.currentTimeMillis() })
        val arts = artistIds(listOf("Imagine Dragons", "Макс Корж", "The Weeknd", "Дора"))
        println("PROBE artists found: $arts")
        for ((id, name) in arts) {
            val top = repo.artist(id)
            val tracks = top.sections.flatMap { it.items }.filterIsInstance<BrowseItem.TrackItem>().map { it.track }
            println("PROBE [$name] artist sections=${top.sections.map { it.title + ":" + it.items.size }} radioPl=${top.radioPlaylistId} topTracks=${tracks.size}")
            probe("[$name] artistTracks", { provider.artistTracks(id, CandSource.R_ART) }) { "${it.size} cands" }
            probe("[$name] similarArtists", { provider.similarArtists(id) }) { "${it.size} artists" }
            val v = tracks.firstOrNull()?.videoId ?: continue
            probe("[$name] radioByTrack", { provider.radioByTrack(v, CandSource.R_TRK, null) }) { "${it.size} cands, artists=${it.map { c -> c.meta.artistKey }.distinct().size}" }
            probe("[$name] related", { provider.related(v) }) { "${it.first.size} tracks, ${it.second.size} artists" }
        }
        probe("home", { provider.home() }) { "${it.size} cands" }
        probe("charts", { provider.charts() }) { "${it.size} cands" }
        probe("newReleases", { provider.newReleases() }) { "${it.size} cands" }
        probe("moodCategories", { provider.moodCategories() }) { "${it.size} cats" }
        val cats = runCatching { provider.moodCategories() }.getOrDefault(emptyList())
        for (c in cats.take(2)) probe("moodTracks(${c.title})", { provider.moodTracks(c) }) { "${it.size} cands" }
    }

    /** Гость-реальный репозиторий + синтетические лайки (как у залогиненного: likedSongs отдаёт ≈300 треков). */
    private class LikedRepo(val real: MusicRepository, val liked: List<Track>) : MusicRepository by real {
        override suspend fun likedSongs(continuation: String?): Page<Track> {
            val from = continuation?.toInt() ?: 0
            val to = minOf(liked.size, from + 50)
            return Page(liked.subList(from, to).map { it.copy(likeStatus = LikeStatus.LIKE) }, if (to < liked.size) to.toString() else null)
        }
        override suspend fun history() = emptyList<com.volna.music.domain.model.Section>()
        override suspend fun libraryArtists() = emptyList<com.volna.music.domain.model.ArtistSummary>()
    }

    @Test fun dumpRaw() = runBlocking {
        val dir = java.io.File(System.getenv("DUMP_DIR") ?: return@runBlocking).also { it.mkdirs() }
        fun b(vararg kv: Pair<String, String>) = kotlinx.serialization.json.buildJsonObject { kv.forEach { (k, v) -> put(k, v) } }
        val aid = artistIds(listOf("Imagine Dragons")).first().first
        java.io.File(dir, "artist.json").writeText(client.post("browse", b("browseId" to aid)).toString())
        java.io.File(dir, "charts.json").writeText(client.post("browse", b("browseId" to "FEmusic_charts")).toString())
        java.io.File(dir, "home.json").writeText(client.post("browse", b("browseId" to "FEmusic_home")).toString())
        val next = client.post("next", b("videoId" to "FGBhQbmPwH8", "isAudioOnly" to "true"))
        java.io.File(dir, "next.json").writeText(next.toString())
        val rel = Regex("\"browseId\":\"(MPTR[^\"]+)\"").find(next.toString())?.groupValues?.get(1)
        println("DUMP related browseId=$rel")
        if (rel != null) java.io.File(dir, "related.json").writeText(client.post("browse", b("browseId" to rel)).toString())
    }

    @Test fun engineShares() = runBlocking {
        val artNames = (System.getenv("PROBE_ARTISTS") ?: "Imagine Dragons,Макс Корж,The Weeknd,Дора,Coldplay,Скриптонит,Billie Eilish,Земфира").split(",")
        val react = System.getenv("PROBE_REACT") ?: "complete"   // complete | skip | mixed
        val arts = artistIds(artNames)
        val likedSet = LinkedHashMap<String, Track>()
        for ((id, _) in arts) {
            val a = repo.artist(id)
            val tr = a.sections.flatMap { it.items }.filterIsInstance<BrowseItem.TrackItem>().map { it.track }
            tr.forEach { likedSet[it.videoId] = it.copy() }
            val seed = tr.firstOrNull()?.videoId
            if (seed != null) runCatching { repo.radio(seed, a.radioPlaylistId).items.filter { t -> t.artists.firstOrNull()?.id == id }.take(40).forEach { likedSet.putIfAbsent(it.videoId, it) } }
        }
        val likes = likedSet.values.toList().take(300)
        println("SHARES likes=${likes.size} artists=${likes.map { it.artists.firstOrNull()?.id }.distinct().size} react=$react")
        val likedIds = likes.map { it.videoId }.toSet()
        val likedArtists = likes.mapNotNull { it.artists.firstOrNull()?.name }.toSet()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val engine = WaveEngineImpl(
            LikedRepo(repo, likes), FakeDownloads(), FakeNetwork(), PlaybackEventBusImpl(), InMemoryWaveStore(),
            WaveConfig(), scope, { System.currentTimeMillis() }, Random(1),
        )
        engine.importFromAccount()
        val t0 = System.currentTimeMillis()
        val out = ArrayList<Track>(engine.start(WaveSeed.MyWave, WaveSettings()))
        println("SHARES start returned ${out.size} in ${System.currentTimeMillis() - t0} ms")
        val src = QueueSource.Wave(WaveSeed.MyWave)
        var i = 0
        while (i < 50) {
            if (i >= out.size) { out += engine.next(1).firstOrNull() ?: break }
            val t = out[i]
            engine.handleEvent(PlaybackEvent.Started(t, src, System.currentTimeMillis()))
            val skip = react == "skip" || (react == "mixed" && i % 3 != 0)
            if (skip) engine.handleEvent(PlaybackEvent.Skipped(t, src, 8_000, 200_000, System.currentTimeMillis()))
            else engine.handleEvent(PlaybackEvent.Completed(t, src, 200_000, System.currentTimeMillis()))
            kotlinx.coroutines.delay(150)
            i++
        }
        val s = out.take(50)
        fun window(from: Int, to: Int): String {
            val w = s.subList(from.coerceAtMost(s.size), to.coerceAtMost(s.size)); if (w.isEmpty()) return "-"
            val l = w.count { it.videoId in likedIds }
            return "${l * 100 / w.size}%L"
        }
        val inLikes = s.count { it.videoId in likedIds }
        val knownArtist = s.count { it.videoId !in likedIds && it.artists.firstOrNull()?.name in likedArtists }
        val fresh = s.size - inLikes - knownArtist
        println("SHARES first=${s.size} likedTracks=$inLikes (${inLikes * 100 / s.size}%) knownArtistNewTrack=$knownArtist new=$fresh (${fresh * 100 / s.size}%) windows(10): " + (0 until 5).joinToString(" ") { window(it * 10, it * 10 + 10) })
        println("SHARES titles: " + s.joinToString(" | ") { (if (it.videoId in likedIds) "L:" else if (it.artists.firstOrNull()?.name in likedArtists) "A:" else "N:") + it.title.take(25) })
        val pool = engine.poolForTest()
        println("SHARES pool=${pool.size} bySource=" + pool.groupingBy { it.source }.eachCount() + " likedInPool=" + pool.count { it.videoId in likedIds })
        println("SHARES seqClasses=" + engine.sequenceForTest().groupingBy { it.cls }.eachCount() + " levels=" + engine.sequenceForTest().groupingBy { it.level }.eachCount())
        scope.cancel()
    }
}
