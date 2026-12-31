package com.volna.music.desktop.player

import com.volna.music.data.likes.LikeStateStore
import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.desktop.platform.MediaCommand
import com.volna.music.desktop.platform.MediaControls
import com.volna.music.desktop.platform.NowPlaying
import com.volna.music.domain.AppSettings
import com.volna.music.domain.PlaybackEventBusImpl
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.Track
import com.volna.music.domain.model.LikeStatus
import com.volna.music.player.QueueSnapshot
import com.volna.music.player.QueueSnapshotStore
import com.volna.music.player.SleepTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class ControllerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = FakeEngine()
    private val resolver = FakeResolver()
    private val settings = FakeSettings()
    private val network = FakeNetwork()
    private val bus = PlaybackEventBusImpl()
    private val wave = FakeWave()
    private val likes = LikeStateStore.forTest()
    private val volumes = CopyOnWriteArrayList<Float>()
    private val logs = CopyOnWriteArrayList<String>()
    private lateinit var sleep: SleepTimer
    private var controller: DesktopPlayerController? = null

    private fun make(
        store: QueueSnapshotStore? = null, tuning: DesktopPlayerController.Tuning = fast,
        lookup: (suspend (String) -> com.volna.music.domain.model.Track)? = null,
    ): DesktopPlayerController {
        sleep = SleepTimer(scope)
        return DesktopPlayerController(
            engine = engine, resolver = resolver, settings = settings, bus = bus, waveEngine = wave, network = network,
            reporter = null, listens = null, likeResolver = null, http = OkHttpClient(), sleepTimer = sleep, snapshots = store,
            appScope = scope, log = { logs += it }, likes = likes, onVolumeChanged = { volumes += it }, tuning = tuning,
            connectivityProbe = { probe() }, lookupTrack = lookup, songs = { songs(it) },
        ).also { controller = it }
    }

    @Volatile private var probeOk: Boolean? = null
    @Volatile private var songs: suspend (Track) -> Track = { it }
    private suspend fun probe() = probeOk ?: network.online.value
    private val fast = DesktopPlayerController.Tuning(tickMs = 40, stallMs = 3_000, resolveStallMs = 500, retryDelayMs = 20, prefetchAhead = 2)
    /** Для тестов зависаний: стоянка дольше 400 мс считается зависанием. */
    private val stalling = DesktopPlayerController.Tuning(tickMs = 40, stallMs = 400, resolveStallMs = 500, retryDelayMs = 20, prefetchAhead = 2)

    @After fun tearDown() { controller?.close(); scope.cancel() }

    private fun wait(what: String, ms: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(10) }
        fail("Не дождались: $what; журнал: ${logs.takeLast(6)}; состояние=${controller?.state?.value?.let { "pos=${it.positionMs} play=${it.isPlaying} cur=${it.current?.videoId}" }} движок=${engine.state.value.let { "${it.trackId} ${it.status} ${it.positionMs}" }}")
    }

    /** Трек действительно передан движку (а не только «загружается»): иначе play() позже перезапишет позицию, выставленную тестом. */
    private fun playing(c: DesktopPlayerController, plays: Int = 1) {
        wait("движок получил play") { engine.plays.size >= plays && engine.state.value.trackId == engine.plays.last().id }
        wait("играет") { c.state.value.isPlaying }
    }

    private fun queue(vararg ids: String) = ids.map { tr(it) }

    @Test fun missingArtistIsTakenFromNextWhenTheTrackStarts() {
        val asked = CopyOnWriteArrayList<String>()
        val artist = com.volna.music.domain.model.ArtistRef("UC1", "Артист")
        val c = make(lookup = { id -> asked += id; com.volna.music.domain.model.Track(id, id, listOf(artist)) })
        c.playQueue(listOf(com.volna.music.domain.model.Track("x", "Без артиста"), tr("b")), 0, QueueSource.Other)
        wait("артист подставлен") { c.state.value.current?.artists == listOf(artist) }
        assertEquals(listOf(artist), c.state.value.queue.first().artists)
        assertEquals(listOf("x"), asked.toList())
    }

    @Test fun coldStartPlaysFirstArmsNextAndResolvesAhead() {
        engine.ticking = true
        val c = make()
        c.playQueue(queue("a", "b", "c", "d", "e"), 0, QueueSource.Other)
        wait("play a") { engine.plays.any { it.id == "a" } }
        assertEquals(0, engine.plays.first().crossfadeMs)
        wait("setNext b") { engine.nexts.contains("b") }
        wait("prefetch c,d") { resolver.prefetched.containsAll(listOf("c", "d")) }
        assertFalse("дальше трёх не заглядываем", resolver.prefetched.contains("e"))
        assertEquals("a", c.state.value.current?.videoId)
    }

    @Test fun manualSkipCrossfadesPerSettingsOnlyWhilePlaying() {
        settings.settings.let { }
        kotlinx.coroutines.runBlocking { settings.update { it.copy(crossfadeSeconds = 6) } }
        val c = make()
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        playing(c)
        engine.position("a", 30_000)
        wait("позиция") { c.state.value.positionMs == 30_000L }
        c.next()
        wait("play b") { engine.plays.any { it.id == "b" } }
        assertEquals("ручной переход: не длиннее 2.5 с", 2_500, engine.plays.first { it.id == "b" }.crossfadeMs)
        engine.position("b", 1_000)
        c.pause(); wait("пауза") { engine.pauses.get() > 0 }
        c.next()
        wait("play c") { engine.plays.any { it.id == "c" } }
        assertEquals("на паузе без кроссфейда", 0, engine.plays.first { it.id == "c" }.crossfadeMs)
    }

    @Test fun nearTheEndTheManualFadeShrinksAndBelowMinimumDisappears() {
        kotlinx.coroutines.runBlocking { settings.update { it.copy(crossfadeSeconds = 12) } }
        engine.durationMs = 100_000
        val c = make()
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        playing(c)
        engine.position("a", 98_000); wait("поз") { c.state.value.positionMs == 98_000L }
        c.next(); wait("b") { engine.plays.any { it.id == "b" } }
        assertEquals(2_000, engine.plays.first { it.id == "b" }.crossfadeMs)
        engine.position("b", 99_800); wait("поз2") { c.state.value.positionMs == 99_800L }
        c.next(); wait("c") { engine.plays.any { it.id == "c" } }
        assertEquals(0, engine.plays.first { it.id == "c" }.crossfadeMs)
    }

    @Test fun changedItagReopensTheTrackAtTheSamePosition() {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(403).build())
        server.start()
        try {
            resolver.url = { server.url("/$it").toString() }
            var gen = 0
            resolver.itag = { if (gen++ == 0) 251 else 140 } // после обновления ссылки формат другой
            // «декодер»: на play читает первый кусок; ошибка чтения — Failed, как в настоящем движке
            engine.onPlay = { track, _ ->
                if (engine.plays.size == 1) Thread {
                    try { track.open().use { it.read(0, ByteArray(100), 0, 100) } } catch (e: java.io.IOException) {
                        engine.position(track.id, 42_000, EngineStatus.BUFFERING)
                        engine.fail(track.id, e.message ?: "")
                    }
                }.start()
            }
            engine.autoStart = false
            val c = make()
            c.playQueue(queue("a", "b"), 0, QueueSource.Other)
            wait("первый play") { engine.plays.size >= 1 }
            engine.position("a", 42_000)
            wait("повторный play с той же позиции") { engine.plays.size >= 2 }
            val second = engine.plays[1]
            assertEquals("a", second.id)
            assertTrue("позиция ${second.startMs}", second.startMs in 41_000..43_000)
            assertEquals(1, logs.count { it.contains("повторное открытие") })
        } finally { server.close() }
    }

    @Test fun neverEndingBufferingEndsInRetriesThenSkipWithMessage() {
        engine.autoStart = false
        val c = make(tuning = stalling)
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        wait("a") { engine.plays.any { it.id == "a" } }
        engine.buffering("a", 12_000)
        // после стоянки — повтор с той же позиции (до двух раз), затем переход к b
        wait("повтор a", 4_000) { engine.plays.count { it.id == "a" } >= 2 }
        assertEquals(12_000L, engine.plays.last { it.id == "a" }.startMs)
        engine.buffering("a", 12_000)
        wait("второй повтор", 4_000) { engine.plays.count { it.id == "a" } >= 3 }
        engine.buffering("a", 12_000)
        wait("переход на b", 4_000) { engine.plays.any { it.id == "b" } }
        assertEquals(0L, engine.plays.first { it.id == "b" }.startMs)
        assertTrue(c.state.value.error?.contains("пропускаю") == true)
        assertEquals("b", c.state.value.current?.videoId)
    }

    @Test fun lastTrackThatNeverRecoversEndsWithErrorNotWithEternalBuffering() {
        engine.autoStart = false
        val c = make(tuning = stalling)
        c.playQueue(queue("a"), 0, QueueSource.Other)
        wait("a") { engine.plays.isNotEmpty() }
        repeat(3) { n -> engine.buffering("a", 5_000); wait("повтор $n", 4_000) { engine.plays.size >= n + 2 || c.state.value.error != null } }
        engine.buffering("a", 5_000)
        wait("ошибка вместо зависания", 4_000) { c.state.value.error != null }
        assertFalse(c.state.value.isBuffering); assertFalse(c.state.value.isPlaying)
    }

    @Test fun hungResolveEndsInRetryAndThenSkip() {
        resolver.blocked["a"] = CompletableDeferred() // получение потока a не завершится никогда
        val c = make()
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        wait("уход на b после зависшего резолва", 8_000) { engine.plays.any { it.id == "b" } }
        assertTrue(resolver.resolved.count { it == "a" } >= 3)
        assertEquals("b", c.state.value.current?.videoId)
    }

    @Test fun offlineDoesNotBurnThroughTheQueue() {
        engine.autoStart = false
        val c = make(tuning = stalling)
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        wait("a") { engine.plays.isNotEmpty() }
        network.online.value = false
        engine.buffering("a", 3_000)
        Thread.sleep(1_500)
        assertEquals(1, engine.plays.size)
        assertTrue(c.state.value.isBuffering)
    }

    @Test fun dislikeOfCurrentSkipsAtOnceAndRemovesItFromTheQueue() {
        val c = make()
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        wait("играет a") { c.state.value.isPlaying }
        likes.recordRated("a", LikeStatus.DISLIKE)
        wait("играет b") { engine.plays.any { it.id == "b" } }
        wait("a убран из очереди") { c.state.value.queue.map { it.videoId } == listOf("b", "c") }
        assertEquals("b", c.state.value.current?.videoId)
        assertTrue("мгновенно, без кроссфейда", engine.plays.first { it.id == "b" }.crossfadeMs == 0)
    }

    @Test fun dislikeOfUpcomingTrackJustRemovesIt() {
        val c = make()
        c.playQueue(queue("a", "b", "c", "d"), 0, QueueSource.Other)
        playing(c)
        likes.recordRated("b", LikeStatus.DISLIKE)
        wait("b убран") { c.state.value.queue.map { it.videoId } == listOf("a", "c", "d") }
        assertEquals("a", c.state.value.current?.videoId)
        wait("следующим подготовлен c") { engine.nexts.contains("c") }
    }

    @Test fun likeStatusFromStoreIsShownOnCurrentTrack() {
        val c = make()
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        playing(c)
        likes.recordRated("a", LikeStatus.LIKE)
        wait("лайк в состоянии") { c.state.value.current?.likeStatus == LikeStatus.LIKE }
    }

    @Test fun restoresQueueAndPositionWithoutAutoplayAndResumesFromThere() {
        val f = java.io.File(tmp.root, "queue.json")
        val store = QueueSnapshotStore(f, Json)
        store.save(QueueSnapshot.of(queue("a", "b", "c"), 1, 77_000, false, com.volna.music.domain.RepeatMode.OFF, QueueSource.Other, null))
        val c = make(store)
        wait("очередь восстановлена") { c.state.value.queue.size == 3 }
        val st = c.state.value
        assertEquals("b", st.current?.videoId); assertEquals(77_000L, st.positionMs)
        assertFalse(st.isPlaying)
        Thread.sleep(300)
        assertTrue("автовоспроизведения нет", engine.plays.isEmpty())
        c.togglePlayPause()
        wait("play с сохранённой позиции") { engine.plays.isNotEmpty() }
        assertEquals("b", engine.plays.first().id); assertEquals(77_000L, engine.plays.first().startMs)
    }

    @Test fun waveSessionIsRestoredAndTopsUpTheQueue() {
        val f = java.io.File(tmp.root, "queue.json")
        val store = QueueSnapshotStore(f, Json)
        store.save(QueueSnapshot.of(queue("a"), 0, 5_000, false, com.volna.music.domain.RepeatMode.OFF, QueueSource.Wave(WaveSeed.MyWave), null))
        val c = make(store)
        wait("волна дозаполнила очередь") { c.state.value.queue.size >= 3 }
        assertTrue(engine.plays.isEmpty())
        assertTrue(c.state.value.source is QueueSource.Wave)
    }

    @Test fun volumeChangesAreReportedForSaving() {
        val c = make()
        c.setVolume(0.4f)
        assertEquals(0.4f, engine.lastVolume, 0f)
        assertEquals(listOf(0.4f), volumes)
        assertEquals(0.4f, c.volume.value, 0f)
    }

    @Test fun sleepTimerEndOfTrackStopsAfterTheTrackAndLoadsNextPaused() {
        val c = make()
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        playing(c)
        wait("b подготовлен") { engine.nexts.contains("b") }
        sleep.startEndOfTrack()
        wait("подготовка следующего снята") { engine.nexts.lastOrNull() == null }
        engine.emit(EngineEvent.Ended("a", 200_000))
        wait("очередь продвинулась, но на паузе") { c.state.value.current?.videoId == "b" && !c.state.value.isPlaying }
        Thread.sleep(200)
        assertTrue("b не запускался", engine.plays.none { it.id == "b" })
    }

    @Test fun naturalEndWithPreparedNextAdvancesOnStarted() {
        val c = make()
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        wait("b подготовлен") { engine.nexts.contains("b") }
        engine.emit(EngineEvent.Ended("a", 200_000)); engine.startedPlaying("b", 0)
        wait("текущий b") { c.state.value.current?.videoId == "b" }
        assertEquals("новых play() для b не было (движок перешёл сам)", 1, engine.plays.size)
    }

    @Test fun mediaControlsBridgeForwardsCommandsAndPublishesState() {
        val cmds = MutableSharedFlow<MediaCommand>(extraBufferCapacity = 8)
        val updates = CopyOnWriteArrayList<NowPlaying?>()
        val mc = object : MediaControls {
            override val commands = cmds
            override fun update(now: NowPlaying?) { updates += now }
            override fun close() {}
        }
        val c = make()
        val bridge = MediaControlsBridge(mc, c, refreshMs = 60_000)
        try {
            c.playQueue(queue("a", "b"), 0, QueueSource.Other)
            wait("панель получила трек") { updates.any { it?.title == "Трек a" && it.isPlaying } }
            assertTrue(updates.last()!!.canNext)
            cmds.tryEmit(MediaCommand.PAUSE)
            wait("пауза") { engine.pauses.get() >= 1 }
            wait("панель: пауза") { updates.last()?.isPlaying == false }
            cmds.tryEmit(MediaCommand.PLAY)
            wait("продолжение") { engine.resumes.get() >= 1 }
            cmds.tryEmit(MediaCommand.NEXT)
            wait("следующий") { engine.plays.any { it.id == "b" } }
            wait("панель показала b") { updates.any { it?.title == "Трек b" } }
            val before = updates.size
            cmds.tryEmit(MediaCommand.PLAY) // уже играет: не переключает на паузу
            Thread.sleep(200)
            assertEquals(0, engine.pauses.get() - 1)
            assertEquals(before, updates.size)
        } finally { bridge.close() }
    }

    @Test fun waveStartFeedsTracksAndKeepsTopping() {
        val c = make()
        c.playWave(WaveSeed.MyWave, null)
        wait("волна играет") { engine.plays.isNotEmpty() }
        assertTrue(c.state.value.source is QueueSource.Wave)
        assertTrue(c.state.value.queue.size >= 3)
    }

    @Test fun nextTrackFailingAfterEndedAdvancesAtOnceWithoutWaitingForWatchdog() {
        val c = make()
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        wait("b подготовлен") { engine.nexts.contains("b") }
        engine.emit(EngineEvent.Ended("a", 200_000))
        engine.emit(EngineEvent.Failed("b", "403"))
        val t0 = System.currentTimeMillis()
        wait("play b по ладдеру", 2_000) { engine.plays.any { it.id == "b" } }
        assertTrue("сразу, а не через сторож", System.currentTimeMillis() - t0 < 1_500)
        assertEquals("b", c.state.value.current?.videoId)
        assertEquals("старый трек не переигрывался", 0, engine.plays.count { it.id == "a" } - 1)
    }

    @Test fun networkFailurePausesInPlaceAndResumesWithoutSkippingOrCountingErrors() {
        engine.autoStart = false
        val c = make(tuning = DesktopPlayerController.Tuning(tickMs = 40, stallMs = 3_000, resolveStallMs = 500, retryDelayMs = 20, prefetchAhead = 2, netProbeMs = 60))
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        wait("a") { engine.plays.isNotEmpty() }
        engine.startedPlaying("a", 30_000)
        playing(c)
        // монитор сети ещё считает, что сеть есть (после сна ПК), но связи нет
        probeOk = false
        repeat(5) { engine.fail("a", "Unable to resolve host"); Thread.sleep(150) }
        assertEquals("ни одного пропуска", listOf("a"), engine.plays.map { it.id }.distinct())
        assertTrue(c.state.value.error?.contains("Нет сети") == true)
        probeOk = true
        wait("продолжение с той же позиции") { engine.plays.size >= 2 }
        assertEquals("a", engine.plays.last().id)
        assertTrue("позиция ${engine.plays.last().startMs}", engine.plays.last().startMs in 29_000..31_000)
        assertNull(c.state.value.error)
    }

    @Test fun missingOutputDeviceIsShownAndIsNotTreatedAsStalledTrack() {
        engine.ticking = true
        val c = make(tuning = stalling)
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        playing(c)
        engine.set(engine.state.value.copy(status = EngineStatus.BUFFERING, outputError = "нет устройства вывода"))
        wait("сообщение в состоянии") { c.state.value.error?.contains("устройства вывода") == true }
        Thread.sleep(1_200)
        assertEquals("сторож не пересоздаёт трек", 1, engine.plays.size)
    }

    @Test fun positionIsPublishedAboutFourTimesPerSecondAndQueueIsNotCopiedEachTime() {
        val c = make()
        c.playQueue(queue("a", "b", "c"), 0, QueueSource.Other)
        playing(c)
        val seen = java.util.concurrent.atomic.AtomicInteger()
        val queues = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val job = kotlinx.coroutines.GlobalScope.launch { c.state.collect { seen.incrementAndGet(); synchronized(queues) { queues.add(it.queue) } } }
        val t0 = System.currentTimeMillis()
        var p = 1_000L
        while (System.currentTimeMillis() - t0 < 2_000) { engine.position("a", p); p += 40; Thread.sleep(40) }
        job.cancel()
        assertTrue("обновлений ${seen.get()}", seen.get() in 3..14)
        assertEquals("один и тот же список очереди", 1, synchronized(queues) { queues.size })
    }

    // ───────── клип вместо песни и настоящая длина ─────────

    private fun clip(id: String) = tr(id, 141_000).copy(isVideo = true, album = AlbumRef("al", "Альбом"))

    @Test fun clipsFromReleasesAreSwappedForSongsBeforeTheyPlay() {
        val asked = CopyOnWriteArrayList<String>()
        songs = { t -> if (t.isVideo) { asked += t.videoId; t.copy(videoId = "song-" + t.videoId, isVideo = false) } else t }
        engine.ticking = true
        val c = make()
        c.playQueue(listOf(clip("a"), clip("b"), clip("c"), clip("d"), clip("e")), 0, QueueSource.Other)
        wait("play") { engine.plays.any { it.id == "song-a" } }
        wait("следующий") { engine.nexts.contains("song-b") }
        wait("заранее") { resolver.prefetched.containsAll(listOf("song-c", "song-d")) }
        wait("очередь") { c.state.value.queue.map { it.videoId } == listOf("song-a", "song-b", "song-c", "song-d", "e") }
        assertEquals("song-a", c.state.value.current?.videoId)
        assertTrue("клипы не открывались: ${resolver.resolved}", resolver.resolved.none { it.length == 1 })
        assertEquals("каждый спрошен один раз, дальше трёх не заглядываем", listOf("a", "b", "c", "d"), asked.sorted())
        c.next()
        wait("play song-b") { engine.plays.any { it.id == "song-b" } }
    }

    @Test fun previousTrackStopsWhileTheSongOfAClipIsBeingAsked() {
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        songs = { t -> if (t.isVideo) { answer.await(); t.copy(videoId = "song-" + t.videoId, isVideo = false) } else t }
        engine.ticking = true
        val c = make()
        c.playQueue(queue("x"), 0, QueueSource.Other)
        playing(c)
        val stops = engine.stops.get()
        c.playQueue(listOf(clip("a")), 0, QueueSource.Other)
        wait("прежний трек остановлен") { engine.stops.get() > stops }
        wait("новый грузится") { c.state.value.let { it.current?.videoId == "a" && it.isBuffering && it.positionMs == 0L } }
        answer.complete(Unit)
        wait("play song-a") { engine.plays.any { it.id == "song-a" } }
        assertTrue("клип не открывался", engine.plays.none { it.id == "a" })
    }

    @Test fun longerStreamReplacesTheDurationFromMetadata() {
        resolver.length = { 329_000 }
        engine.durationMs = 329_000
        val c = make()
        c.playQueue(listOf(tr("long-a", 141_000), tr("long-b", 141_000)), 0, QueueSource.Other)
        playing(c)
        assertEquals(329_000L, engine.plays.first().track.durationMs)
        wait("длина в очереди") { c.state.value.queue.map { it.durationMs } == listOf(329_000L, 329_000L) }
        assertEquals(329_000L, c.state.value.current?.durationMs)
        assertEquals(329_000L, c.state.value.durationMs)
        assertEquals(141_000L, com.volna.music.domain.CorrectedDurations.metadataOf("long-a"))
        engine.position("long-a", 200_000)
        wait("позиция дальше прежней длины") { c.state.value.positionMs == 200_000L }
    }

    @Test fun differenceWithinThreeSecondsChangesNothing() {
        resolver.length = { 202_900 }
        engine.durationMs = 200_000
        val c = make()
        c.playQueue(queue("a", "b"), 0, QueueSource.Other)
        playing(c)
        wait("следующий") { engine.nexts.contains("b") }
        assertEquals(200_000L, engine.plays.first().track.durationMs)
        assertEquals(listOf(200_000L, 200_000L), c.state.value.queue.map { it.durationMs })
    }

    @Test fun lengthLearnedFromTheDecoderAlsoReachesTheQueue() {
        engine.durationMs = 260_000
        val c = make()
        c.playQueue(queue("decoder-a"), 0, QueueSource.Other)
        playing(c)
        wait("длина от декодера") { c.state.value.current?.durationMs == 260_000L }
    }
}
