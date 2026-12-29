package com.volna.music.desktop.remote

import com.volna.music.data.likes.LikeStateStore
import com.volna.music.desktop.data.NoDownloads
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.player.DesktopPlayerController
import com.volna.music.desktop.player.FakeEngine
import com.volna.music.desktop.player.FakeNetwork
import com.volna.music.desktop.player.FakeResolver
import com.volna.music.desktop.player.FakeSettings
import com.volna.music.desktop.player.FakeWave
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBusImpl
import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.SearchResults
import com.volna.music.player.SleepTimer
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO

private const val SECRET_URL = "https://lh3.example.invalid/SECRET-thumbnail"
private const val EMAIL = "secret@example.invalid"

private class Auth : AuthRepository {
    override val state = MutableStateFlow<AuthState>(AuthState.LoggedIn(Account("Имя", EMAIL)))
    fun guest() { state.value = AuthState.Guest }
    override val sessionExpired: StateFlow<Boolean> = MutableStateFlow(false)
    override suspend fun completeLogin(cookies: String) {}
    override suspend fun logout() = guest()
    override suspend fun availableAccounts(): List<Account> = emptyList()
    override suspend fun selectAccount(account: Account) {}
    override suspend fun authHeaders(origin: String): Map<String, String> = mapOf("Cookie" to "SECRET-cookie")
    override suspend fun visitorData() = "SECRET-visitor"
}

/** Выдуманный каталог режима демо с записью вызовов и управляемыми сбоями. */
private class Music(private val inner: DemoMusic = DemoMusic()) : MusicRepository by inner {
    val rated = CopyOnWriteArrayList<Pair<String, LikeStatus>>()
    val searched = CopyOnWriteArrayList<Pair<String, SearchFilter>>()
    @Volatile var fail: Exception? = null
    @Volatile var noLyrics: String? = null
    @Volatile var hold: CompletableDeferred<Unit>? = null
    override suspend fun search(query: String, filter: SearchFilter, continuation: String?): SearchResults {
        searched += query to filter
        hold?.await()
        fail?.let { throw it }
        val r = inner.search(query, filter)
        return r.copy(sections = r.sections.map { s ->
            s.copy(items = s.items.map { item ->
                if (item is com.volna.music.domain.model.BrowseItem.TrackItem) item.copy(track = item.track.copy(thumbnailUrl = "$SECRET_URL/${item.track.videoId}")) else item
            })
        })
    }
    override suspend fun rate(videoId: String, status: LikeStatus) { rated += videoId to status }
    override fun lyrics(track: Track): Flow<Lyrics?> = lyricsFlow ?: if (track.videoId == noLyrics) flowOf(null) else inner.lyrics(track)
    /** Подменный ответ: сначала обычный текст, потом тайминги или сбой. */
    @Volatile var lyricsFlow: Flow<Lyrics?>? = null
    override suspend fun libraryPlaylists(): List<PlaylistSummary> = inner.libraryPlaylists()
}

class RemoteControlTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = FakeEngine()
    private val settings = FakeSettings()
    private val network = FakeNetwork()
    private val bus = PlaybackEventBusImpl()
    private val likes = LikeStateStore.forTest()
    private val auth = Auth()
    private val music = Music()
    private val logs = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<PlaybackEvent>()
    private val shown = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var noImages = false
    private lateinit var player: DesktopPlayerController
    private lateinit var control: RemoteControl
    private lateinit var server: RemoteServer
    private lateinit var client: TestClient
    private val tracks get() = DemoMusic().allTracks

    @Before fun setUp() {
        player = DesktopPlayerController(
            engine = engine, resolver = FakeResolver(), settings = settings, bus = bus, waveEngine = FakeWave(), network = network,
            reporter = null, listens = null, likeResolver = null, http = OkHttpClient(), sleepTimer = SleepTimer(scope), snapshots = null,
            appScope = scope, log = { logs += it }, likes = likes,
        )
        val coordinator = UiCoordinator(music, NoDownloads(), settings, player, bus, scope, likes)
        // UNDISPATCHED: подписка на шину есть ещё до первой команды
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { bus.events.collect { events += it } }
        val deps = RemoteDeps(
            player, music, settings, auth, network, likes.statuses, coordinator::rate,
            show = { shown.incrementAndGet(); true }, appVersion = "9.9.9", log = { logs += it },
            images = { _, size -> if (noImages) null else Pixels(size, size / 2, IntArray(size * (size / 2)) { 0xFF336699.toInt() }) },
        )
        control = RemoteControl(deps, timing = EventTiming(minGapMs = 30, heartbeatMs = 600))
        server = RemoteServer(tmp.root.toPath(), control, { logs += it }).also { it.start() }
        client = connect()
    }

    private fun connect() = TestClient(tmp.root.toPath()).also { c ->
        val hello = c.read()!!
        assertEquals("9.9.9", hello.string("app"))
    }

    @After fun tearDown() {
        client.close(); server.close(); control.close(); player.close(); scope.cancel()
    }

    private fun JsonObject.obj(name: String) = getValue(name).jsonObject
    private fun JsonObject.items(name: String = "items") = getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonObject.trackId() = (get("track") as? JsonObject)?.string("id")
    private fun ok(reply: JsonObject) { assertEquals(reply.toString(), true, reply.boolean("ok")) }
    private fun error(code: String, reply: JsonObject) { assertEquals(reply.toString(), code, reply.string("error")); assertNotNull(reply.string("message")) }
    private fun wait(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError(what); Thread.sleep(10) }
    }

    /** Поиск песен и запуск с [index]; возвращает id треков списка. */
    private fun startPlaying(index: Int = 0): List<String> {
        val found = client.call("search", "\"query\":\"gl\",\"filter\":\"SONGS\"").also(::ok)
        val ids = found.items().map { it.string("ref")!! }
        ok(client.call("playFrom", "\"list\":${found.long("list")},\"index\":$index"))
        wait("играет") { player.state.value.current?.videoId == ids[index] && engine.plays.isNotEmpty() }
        client.event("state") { it.trackId() == ids[index] && it.boolean("playing") == true && it.boolean("buffering") == false }
        return ids
    }

    @Test fun greetingIsFollowedByStateAndQueue() {
        TestClient(tmp.root.toPath()).use { c ->
            assertEquals(listOf("search", "library", "lyrics", "wave", "volume", "like"), c.read()!!.getValue("features").jsonArray.map { it.jsonPrimitive.content })
            val state = c.read()!!
            val queue = c.read()!!
            assertEquals("state", state.string("event"))
            assertEquals(JsonNull, state["track"])
            assertEquals(true, state.boolean("canLike"))
            assertEquals("OFF", state.string("repeat"))
            assertEquals(true, state.boolean("canShuffle"))
            assertEquals(wave(null, null, "DEFAULT", null), state.obj("wave"))
            assertEquals(0, queue.int("total"))
            assertEquals("queue", queue.string("event"))
            assertEquals(-1, queue.int("index"))
            assertTrue(queue.items().isEmpty())
        }
    }

    @Test fun transportVolumeRepeatShuffle() {
        error("not_found", client.call("toggle"))
        error("not_found", client.call("next"))
        ok(client.call("pause"))
        val ids = startPlaying()
        val state = client.run { ok(call("pause")); event("state") { it.boolean("playing") == false } }
        assertEquals("SEARCH", state.obj("source").string("kind"))
        assertTrue(state.obj("colors").string("accent")!!.matches(Regex("#[0-9A-F]{6}")))
        ok(client.call("play")); client.event("state") { it.boolean("playing") == true }
        ok(client.call("toggle")); client.event("state") { it.boolean("playing") == false }
        ok(client.call("toggle")); client.event("state") { it.boolean("playing") == true }
        ok(client.call("next")); client.event("state") { it.trackId() == ids[1] }
        client.event("queue") { it.int("index") == 1 }
        ok(client.call("previous")); client.event("state") { it.trackId() == ids[0] }
        ok(client.call("seek", "\"positionMs\":42000"))
        client.event("state") { it.long("positionMs")!! >= 42_000 }
        error("bad_request", client.call("seek"))
        ok(client.call("volume", "\"value\":0.5"))
        client.event("state") { it.number("volume") == 0.5 }
        ok(client.call("mute", "\"value\":true"))
        client.event("state") { it.boolean("muted") == true && it.number("volume") == 0.0 }
        ok(client.call("mute", "\"value\":false"))
        client.event("state") { it.boolean("muted") == false && it.number("volume") == 0.5 }
        ok(client.call("volume", "\"value\":7"))
        assertEquals(1f, player.volume.value)
        error("bad_request", client.call("volume", "\"value\":\"0.5\""))
        ok(client.call("repeat", "\"value\":\"ONE\"")); client.event("state") { it.string("repeat") == "ONE" }
        error("bad_request", client.call("repeat", "\"value\":\"SOMETIMES\""))
        ok(client.call("shuffle", "\"value\":true")); client.event("state") { it.boolean("shuffle") == true }
        ok(client.call("show"))
        assertEquals(1, shown.get())
        error("unknown", client.call("dance"))
        client.send("""{"event":"hello","extra":1}""")
        ok(client.call("pause", "\"unknownField\":[1,2]"))
    }

    @Test fun positionTicksAreSilentSeeksAndHeartbeatAreNot() {
        startPlaying()
        client.drain(300)
        // позиция идёт сама: за полсекунды не больше одного события (пульс раз в 600 мс)
        engine.ticking = true
        val quiet = client.drain(500).filter { it.string("event") == "state" }
        assertTrue(quiet.toString(), quiet.size <= 1)
        val beats = client.drain(2_000).count { it.string("event") == "state" }
        assertTrue("пульс: $beats", beats in 2..5)
        ok(client.call("seek", "\"positionMs\":100000"))
        client.event("state") { it.long("positionMs")!! >= 100_000 }
        engine.ticking = false
        ok(client.call("pause"))
        client.drain(400)
        assertTrue("на паузе тихо", client.drain(1_500).isEmpty())
        ok(client.call("seek", "\"positionMs\":3000"))
        client.event("state") { it.long("positionMs") == 3_000L }
    }

    @Test fun stateEventsAreNotFasterThanTheGap() {
        startPlaying()
        client.drain(200)
        val at = System.currentTimeMillis()
        repeat(100) { player.setVolume(it / 200f); Thread.sleep(3) }
        val got = client.drain(300).count { it.string("event") == "state" }
        val took = System.currentTimeMillis() - at
        assertTrue("$got за $took мс", got <= took / 30 + 1)
    }

    @Test fun queueCommandsCheckTheTrackAtTheIndex() {
        val ids = startPlaying()
        fun queueIds() = player.state.value.queue.map { it.videoId }
        ok(client.call("queue.skip", "\"index\":2,\"track\":\"${ids[2]}\""))
        assertEquals(2, player.state.value.currentIndex)
        error("not_found", client.call("queue.remove", "\"index\":1,\"track\":\"${ids[3]}\""))
        error("not_found", client.call("queue.remove", "\"index\":999"))
        error("bad_request", client.call("queue.remove"))
        ok(client.call("queue.remove", "\"index\":0,\"track\":\"${ids[0]}\""))
        assertEquals(ids.drop(1), queueIds())
        ok(client.call("queue.move", "\"from\":0,\"to\":2,\"track\":\"${ids[1]}\""))
        assertEquals(ids[1], queueIds()[2])
        // и назад: `to` — место трека после перемещения в обе стороны
        ok(client.call("queue.move", "\"from\":2,\"to\":1,\"track\":\"${ids[1]}\""))
        assertEquals(ids[1], queueIds()[1])
        error("not_found", client.call("queue.move", "\"from\":0,\"to\":500"))
        ok(client.call("queue.add", "\"track\":\"${ids[0]}\""))
        assertEquals(ids[0], queueIds().last())
        ok(client.call("queue.next", "\"track\":\"${ids[0]}\""))
        assertEquals(ids[0], queueIds()[player.state.value.currentIndex + 1])
        error("not_found", client.call("queue.add", "\"track\":\"никогда-не-видели\""))
        val queue = client.event("queue") { it.items().size == ids.size + 1 }
        assertEquals(0, queue.int("offset"))
        assertEquals(ids.size + 1, queue.int("total"))
    }

    @Test fun longQueueIsSentAsAWindowAroundTheCurrentTrack() {
        val many = (0 until 500).map { Track("q%03d".format(it), "T$it") }
        player.playQueue(many, 300)
        val queue = client.event("queue") { it.int("index") == 300 }
        assertEquals(200, queue.int("offset"))
        assertEquals(500, queue.int("total"))
        assertEquals(200, queue.items().size)
        assertEquals("q200", queue.items().first().string("id"))
        assertEquals(0, RemoteViews.queueOffset(500, 5))
        assertEquals(300, RemoteViews.queueOffset(500, 499))
        assertEquals(0, RemoteViews.queueOffset(10, 9))
    }

    @Test fun likesGoThroughTheSamePathAsInTheApp() {
        val ids = startPlaying()
        ok(client.call("like", "\"value\":\"LIKE\""))
        wait("отправлено") { music.rated.contains(ids[0] to LikeStatus.LIKE) }
        wait("событие волны") { events.any { it is PlaybackEvent.Liked && it.track.videoId == ids[0] } }
        client.event("state") { (it["track"] as? JsonObject)?.string("like") == "LIKE" }
        ok(client.call("like", "\"value\":\"DISLIKE\",\"track\":\"${ids[0]}\""))
        client.event("state") { it.trackId() == ids[1] }
        wait("убран из очереди") { player.state.value.queue.none { it.videoId == ids[0] } }
        error("bad_request", client.call("like", "\"value\":\"LOVE\""))
        error("not_found", client.call("like", "\"value\":\"LIKE\",\"track\":\"никогда\""))
        auth.guest()
        client.event("state") { it.boolean("canLike") == false }
        error("login", client.call("like", "\"value\":\"LIKE\""))
        error("login", client.call("library"))
    }

    @Test fun libraryOpenAndPlayFrom() {
        val library = client.call("library").also(::ok)
        val items = library.items()
        assertEquals("LIKED", items[0].string("kind"))
        assertEquals("Мне нравится", items[0].string("title"))
        assertEquals("PLAYLIST", items[1].string("kind"))
        error("bad_request", client.call("playFrom", "\"list\":${library.long("list")},\"index\":0"))
        val liked = client.call("open", "\"kind\":\"LIKED\",\"ref\":\"${items[0].string("ref")}\"").also(::ok)
        ok(client.call("playFrom", "\"list\":${liked.long("list")},\"index\":1"))
        val first = liked.items()[1].string("ref")
        val state = client.event("state") { it.trackId() == first }
        assertEquals("LIKED", state.obj("source").string("kind"))
        assertEquals("LIKE", state.obj("track").string("like"))
        val playlist = client.call("open", "\"kind\":\"PLAYLIST\",\"ref\":\"${items[1].string("ref")}\"").also(::ok)
        assertEquals("Для работы", playlist.string("title"))
        assertTrue(playlist.items().all { it.string("kind") == "TRACK" })
        // открыть можно только выданное Lyra
        error("not_found", client.call("open", "\"kind\":\"ALBUM\",\"ref\":\"DEMO_AL1\""))
        error("not_found", client.call("playFrom", "\"list\":999,\"index\":0"))
        val albums = client.call("search", "\"query\":\"a\",\"filter\":\"ALBUMS\"").also(::ok).items()
        val album = client.call("open", "\"kind\":\"ALBUM\",\"ref\":\"${albums[0].string("ref")}\"").also(::ok)
        ok(client.call("playFrom", "\"list\":${album.long("list")},\"index\":0"))
        client.event("state") { it.obj("source").string("kind") == "ALBUM" }
        val artists = client.call("search", "\"query\":\"a\",\"filter\":\"ARTISTS\"").also(::ok).items()
        val artist = client.call("open", "\"kind\":\"ARTIST\",\"ref\":\"${artists[0].string("ref")}\"").also(::ok)
        assertTrue(artist.items().any { it.string("kind") == "ALBUM" })
    }

    @Test fun onlyTheLastTwentyListsAreKept() {
        val first = client.call("search", "\"query\":\"a\"").long("list")
        repeat(20) { ok(client.call("search", "\"query\":\"a\"")) }
        error("not_found", client.call("playFrom", "\"list\":$first,\"index\":0"))
        ok(client.call("playFrom", "\"list\":${first!! + 1},\"index\":0"))
    }

    @Test fun lyricsAndCovers() {
        startPlaying()
        val lyrics = client.call("lyrics").also(::ok)
        assertEquals(8_000L, lyrics.items("synced")[0].long("ms"))
        error("not_found", client.call("lyrics", "\"track\":\"никогда\""))
        music.noLyrics = player.state.value.current!!.videoId
        error("not_found", client.call("lyrics"))
        // обычный текст, затем тайминги: в ответ идут тайминги
        val plain = Lyrics("обычный", null)
        music.lyricsFlow = flowOf(plain, Lyrics("обычный", "LRCLIB", listOf(LyricLine(1_000L, "строка"))))
        assertEquals(1_000L, client.call("lyrics").also(::ok).items("synced")[0].long("ms"))
        // тайминги узнать не удалось: остаётся обычный текст
        music.lyricsFlow = flow { emit(plain); throw java.io.IOException("LRCLIB не ответил") }
        val text = client.call("lyrics").also(::ok)
        assertEquals("обычный", text.getValue("text").jsonPrimitive.content)
        music.lyricsFlow = flow { throw java.io.IOException("нет сети") }
        error("offline", client.call("lyrics"))
        val cover = client.call("search", "\"query\":\"gl\",\"filter\":\"SONGS\"").items()[0].string("cover")!!
        val png = client.call("cover", "\"key\":\"$cover\",\"size\":128").also(::ok).string("png")!!
        val image = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(png)))
        assertEquals(128, image.width); assertEquals(128, image.height)
        assertEquals(0x336699, image.getRGB(64, 64) and 0xFFFFFF)
        error("not_found", client.call("cover", "\"key\":\"$SECRET_URL\",\"size\":128"))
        error("bad_request", client.call("cover", "\"key\":\"$cover\""))
        // без картинки Lyra рисует свою
        val playlist = client.call("library").items()[1].string("cover")!!
        val own = client.call("cover", "\"key\":\"$playlist\",\"size\":10000").also(::ok).string("png")!!
        assertEquals(512, ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(own))).width)
    }

    @Test fun waveWithAndWithoutSettings() {
        ok(client.call("wave"))
        val state = client.event("state") { it.obj("source").string("kind") == "WAVE" && it.trackId() != null }
        assertEquals(false, state.boolean("canShuffle"))
        error("failed", client.call("shuffle", "\"value\":true"))
        ok(client.call("wave", "\"activity\":\"ROAD\",\"character\":\"DISCOVER\""))
        assertEquals(WaveActivity.ROAD, settings.settings.value.wave.activity)
        assertEquals(WaveCharacter.DISCOVER, settings.settings.value.wave.character)
        ok(client.call("wave", "\"activity\":null"))
        assertEquals(null, settings.settings.value.wave.activity)
        assertEquals(WaveCharacter.DISCOVER, settings.settings.value.wave.character)
        error("bad_request", client.call("wave", "\"mood\":\"ANGRY\""))
        error("not_found", client.call("wave", "\"track\":\"никогда\""))
        client.drain(200)
        ok(client.call("wave", "\"track\":\"${state.trackId()}\""))
    }

    @Test fun waveSettingsAreInTheStateEvenWithoutAWave() {
        // изменили в самом приложении, волна не играет
        kotlinx.coroutines.runBlocking {
            settings.update { it.copy(wave = it.wave.copy(mood = WaveMood.CALM, language = WaveLanguage.INSTRUMENTAL)) }
        }
        client.event("state") { it.obj("wave") == wave(null, "CALM", "DEFAULT", "INSTRUMENTAL") }
        // через управление: волна запускается с новыми настройками
        ok(client.call("wave", "\"activity\":\"WORK\",\"mood\":null"))
        client.event("state") { it.obj("wave") == wave("WORK", null, "DEFAULT", "INSTRUMENTAL") }
        // обычная очередь вместо волны: настройки на месте, перемешивание снова действует
        startPlaying()
        client.drain(200)
        ok(client.call("shuffle", "\"value\":true"))
        val state = client.event("state") { it.boolean("shuffle") == true }
        assertEquals(true, state.boolean("canShuffle"))
        assertEquals(wave("WORK", null, "DEFAULT", "INSTRUMENTAL"), state.obj("wave"))
    }

    private fun wave(activity: String?, mood: String?, character: String?, language: String?) = buildJsonObject {
        put("activity", activity); put("mood", mood); put("character", character); put("language", language)
    }

    @Test fun errorsOfTheNetworkAndBusy() {
        music.fail = java.io.IOException("SECRET-query $SECRET_URL")
        error("offline", client.call("search", "\"query\":\"моя тайна\""))
        music.fail = IllegalStateException("SECRET-boom")
        error("failed", client.call("search", "\"query\":\"моя тайна\""))
        music.fail = null
        music.hold = CompletableDeferred()
        for (i in 100..111) client.send("""{"id":$i,"do":"search","query":"моя тайна"}""")
        for (i in 108..111) error("busy", client.reply(i))
        // долгие запросы не задерживают управление
        ok(client.call("pause"))
        music.hold!!.complete(Unit)
        ok(client.reply(100))
        assertFalse(logs.joinToString("\n"), logs.any { "тайна" in it || "SECRET" in it })
    }

    @Test fun nothingSecretLeavesAndNothingSecretIsLogged() {
        startPlaying()
        client.call("search", "\"query\":\"моя тайна\"")
        client.call("library")
        client.drain(300)
        val all = client.received.joinToString("\n")
        val token = java.nio.file.Files.readAllLines(tmp.root.toPath().resolve("remote.port"))[1]
        for (secret in listOf("SECRET", "http://", "https://", EMAIL, "thumbnail", token)) assertFalse(secret, secret in all)
        val log = logs.joinToString("\n")
        for (secret in listOf(token, "тайна", "SECRET")) assertFalse(secret, secret in log)
    }

    @Test fun theSettingStartsAndStopsTheServerAtOnce() {
        val dir = tmp.newFolder("switch").toPath()
        val file = dir.resolve("remote.port")
        val deps = RemoteDeps(player, music, settings, auth, network, likes.statuses, { _, _ -> }, { true }, "1", { logs += it })
        MinecraftRemote(dir, { deps }, { logs += it }).use { remote ->
            remote.setEnabled(true)
            wait("включено") { java.nio.file.Files.exists(file) }
            val c = TestClient(dir)
            assertEquals(1, c.read()!!.int("hello"))
            remote.setEnabled(false)
            wait("выключено") { !java.nio.file.Files.exists(file) }
            while (c.read() != null) Unit
            c.close()
            remote.setEnabled(true)
            wait("снова") { java.nio.file.Files.exists(file) }
        }
        assertFalse(java.nio.file.Files.exists(file))
    }

    @Test fun twoClientsBothSeeChanges() {
        connect().use { second ->
            val ids = startPlaying()
            second.event("state") { it.trackId() == ids[0] }
            ok(second.call("pause"))
            client.event("state") { it.boolean("playing") == false }
        }
        ok(client.call("play"))
    }

    @Test fun clientThatFloodsAndDoesNotReadDoesNotTakeTheSharedThreads() {
        val cover = client.call("library").items()[1].string("cover")!!
        ok(client.call("cover", "\"key\":\"$cover\",\"size\":512")) // готовая обложка отдаётся сразу
        TestClient(tmp.root.toPath()).use { deaf ->
            val flood = Thread {
                // не залпом, иначе почти всё получит короткий ответ busy
                try { repeat(3_000) { deaf.send("""{"id":$it,"do":"cover","key":"$cover","size":512}"""); if (it % 4 == 3) Thread.sleep(2) } } catch (_: java.io.IOException) {}
            }.apply { isDaemon = true; start() }
            Thread.sleep(3_000)
            // Dispatchers.IO нужен плееру для получения следующего трека
            val at = System.currentTimeMillis()
            val free = kotlinx.coroutines.runBlocking {
                val probe = scope.launch(Dispatchers.IO) {}
                kotlinx.coroutines.withTimeoutOrNull(2_000) { probe.join() } != null
            }
            assertTrue("Dispatchers.IO занят ${System.currentTimeMillis() - at} мс", free)
            ok(client.call("pause"))
            ok(client.call("cover", "\"key\":\"$cover\",\"size\":64"))
            deaf.close()
            flood.join(5_000)
        }
    }

    @Test fun queueEditsNeverHitAnotherTrackWhileTheQueueShifts() {
        val many = (0 until 60).map { Track("r%02d".format(it), "T$it") }
        player.playQueue(many, 0)
        wait("очередь") { player.state.value.queue.size == 60 }
        client.event("queue") { it.items().size == 60 }
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        // интерфейс (и подрезка истории волны) двигает номера в это же время
        val ui = Thread { while (running.get()) kotlinx.coroutines.runBlocking { player.moveInQueue(1, 59); player.settle() } }.apply { isDaemon = true; start() }
        val wrong = ArrayList<String>()
        var removed = 0
        try {
            for (attempt in 0 until 600) {
                val before = player.state.value.queue
                if (before.size < 20) break
                val target = before[10].videoId
                val reply = client.call("queue.remove", "\"index\":10,\"track\":\"$target\"")
                if (reply.boolean("ok") == true) {
                    removed++
                    kotlinx.coroutines.runBlocking { player.settle() }
                    if (player.state.value.queue.any { it.videoId == target }) wrong += target
                }
                client.forget()
            }
        } finally {
            running.set(false); ui.join()
        }
        assertTrue("ни одного удаления", removed > 0)
        assertTrue("удалён не тот трек: ${wrong.size} из $removed", wrong.isEmpty())
    }

    @Test fun seekIsKeptInsideTheTrack() {
        startPlaying()
        val duration = player.state.value.durationMs
        assertTrue(duration > 0)
        ok(client.call("seek", "\"positionMs\":99000000000"))
        wait("в пределах трека: ${player.state.value.positionMs} из $duration") { player.state.value.positionMs in 1..duration }
    }

    @Test fun coverWithoutNetworkSaysOffline() {
        val cover = client.call("search", "\"query\":\"gl\",\"filter\":\"SONGS\"").items()[0].string("cover")!!
        noImages = true
        network.online.value = false
        error("offline", client.call("cover", "\"key\":\"$cover\",\"size\":128"))
    }

    @Test fun coverColorsAreTriedAgainAfterAFailedLoad() {
        var fail = true
        val covers = RemoteCovers { _, size -> if (fail) null else Pixels(size, size, IntArray(size * size) { 0xFF336699.toInt() }) }
        val url = "https://example.invalid/a"
        kotlinx.coroutines.runBlocking { covers.loadColors(url, "x") }
        fail = false
        val real = kotlinx.coroutines.runBlocking { covers.loadColors(url, "x") }
        assertFalse(real == covers.placeholderColors("x"))
    }

}
