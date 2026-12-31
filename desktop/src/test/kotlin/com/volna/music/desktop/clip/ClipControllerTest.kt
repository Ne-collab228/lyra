package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.EngineState
import com.volna.music.desktop.audio.EngineStatus
import com.volna.music.domain.ClipCheck
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ClipStream
import com.volna.music.domain.PlayerState
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Жизненный цикл клипа: смена трека, окно, настройка, обновление ссылки и отказ. */
class ClipControllerTest {
    private val server = RangeServer(ClipMedia.bytes("frames.mp4"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = FakeClock()
    private val playback = MutableStateFlow(PlayerState())
    @Volatile private var audible: String? = null
    private val surface = ClipSurface(post = { it.run() })
    private val frames = CopyOnWriteArrayList<Int>()

    private val resolved = CopyOnWriteArrayList<String>()
    private val invalidated = CopyOnWriteArrayList<String>()
    @Volatile private var clip: (Track) -> ClipStream? = { server.stream(it.videoId) }
    private val resolver = object : ClipResolver {
        override suspend fun clip(track: Track): ClipStream? {
            resolved += track.videoId
            return this@ClipControllerTest.clip(track)
        }
        override fun invalidate(trackId: String) { invalidated += trackId }
        override suspend fun align(track: Track, stream: ClipStream): ClipCheck {
            compared += track.videoId
            return try {
                this@ClipControllerTest.align(stream)
            } catch (e: CancellationException) {
                dropped += track.videoId
                throw e
            }
        }
    }
    private val compared = CopyOnWriteArrayList<String>()
    private val dropped = CopyOnWriteArrayList<String>()
    @Volatile private var align: suspend (ClipStream) -> ClipCheck = { ClipCheck.Show(it) }

    private val lines = CopyOnWriteArrayList<String>()
    @Volatile private var outside: String? = null

    private val controller = ClipController(
        scope, { resolver }, OkHttpClient(), playback,
        audio = { EngineState(trackId = audible, status = if (clock.playing) EngineStatus.PLAYING else EngineStatus.PAUSED, positionMs = clock.position()) },
        log = { println(it); lines += it }, surface = surface, startDelayMs = 20, chunkSize = 8 * 1024,
        outside = { outside }, outsidePollMs = 30, watchdogMs = 600, blockedReportMs = 100,
        alignWaitMs = 400, onFrame = { _, _ -> frames += ClipMedia.number(surface.image!!) },
    ).apply { setShown(true) }

    @After fun tearDown() {
        controller.close()
        scope.cancel()
        server.close()
    }

    private fun play(id: String) {
        audible = id
        clock.seek(0)
        playback.value = PlayerState(current = Track(videoId = id, title = id), isPlaying = true)
    }

    /** Ни кадров, ни запросов к сети. */
    private fun assertIdle() {
        Thread.sleep(400)
        val count = frames.size
        val requests = server.requests.size
        Thread.sleep(500)
        assertEquals("кадры идут", count, frames.size)
        assertEquals("сеть занята", requests, server.requests.size)
        assertFalse(surface.visible)
    }

    private fun assertPlaying() {
        val count = frames.size
        waitFor(what = "кадры") { surface.visible && frames.size > count + 10 }
    }

    /** «Клип ещё ищется» для развёрнутого плеера: держится при смене трека и снимается кадром или отказом. */
    @Test fun searchingUntilFrameOrNoClip() {
        play("a")
        assertPlaying()
        assertFalse(surface.searching)
        server.delayMs = 500
        play("b")
        waitFor(what = "поиск") { surface.searching }
        server.delayMs = 0
        assertPlaying()
        waitFor { !surface.searching }
        clip = { null }
        play("c")
        waitFor(what = "отказ") { "c" in resolved && !surface.searching && !surface.visible }
    }

    /** Из-за самого окна клип убирается с пометкой «вернётся», из-за настройки — без неё. */
    @Test fun windowReasonsAreRemembered() {
        play("a")
        assertPlaying()
        controller.setWindowActive(false)
        waitFor(what = "свёрнуто") { surface.away && !surface.visible }
        controller.setWindowActive(true)
        assertPlaying()
        assertFalse(surface.away)
        for (reason in WINDOW_REASONS) {
            outside = reason
            waitFor(what = reason) { surface.away && !surface.visible }
            outside = null
            assertPlaying()
        }
        outside = "лимитное подключение"
        waitFor(what = "лимитная сеть") { !surface.visible }
        assertFalse(surface.away)
        outside = null
        assertPlaying()
        controller.setEnabled(false)
        waitFor(what = "выключен") { !surface.visible }
        assertFalse(surface.away)
        assertFalse(surface.searching)
    }

    /** Клип кончился раньше песни: кадров нет, но они ещё могут быть (повтор, перемотка). */
    @Test fun gapInClipCountsAsSearching() {
        clip = { server.stream(it.videoId) }
        play("a")
        assertPlaying()
        clock.seek(60_000)
        waitFor(what = "пауза в клипе") { !surface.visible }
        assertTrue(surface.searching)
        assertFalse(surface.away)
    }

    @Test fun windowAndSettingStopEverything() {
        play("a")
        assertPlaying()
        controller.setWindowActive(false)
        assertIdle()
        waitFor { surface.image == null } // кадр освобождён после затухания
        controller.setWindowActive(true)
        assertPlaying()
        controller.setEnabled(false)
        assertIdle()
        controller.setEnabled(true)
        assertPlaying()
        controller.setShown(false)
        assertIdle()
        controller.setShown(true)
        assertPlaying()
    }

    @Test fun nextTrackReplacesTheClipAndNoClipFallsBack() {
        clip = { if (it.videoId == "none") null else server.stream(it.videoId) }
        play("a")
        assertPlaying()
        play("b")
        waitFor { "b" in resolved }
        assertPlaying()
        play("none")
        assertIdle()
        assertEquals(listOf("a", "b", "none"), resolved.toList())
        play("a")
        assertPlaying()
    }

    @Test fun quickSkippingSearchesOnlyForTheLastTrack() {
        controller.setShown(true)
        for (i in 1..20) play("t$i")
        assertPlaying()
        assertTrue("поисков: $resolved", resolved.size <= 3 && resolved.last() == "t20")
    }

    @Test fun pausedQueueThatIsNotLoadedDoesNotSearch() {
        audible = null
        playback.value = PlayerState(current = Track(videoId = "a", title = "a"), isPlaying = false)
        assertIdle()
        assertTrue(resolved.isEmpty())
    }

    @Test fun expiredLinkIsRefreshedInTheMiddleOfTheFile() {
        // как у настоящего поиска: после invalidate выдаётся новая ссылка; старая дальше 16 КБ отвечает 403
        clip = { server.stream(it.videoId, 1 + invalidated.size) }
        server.forbidFrom = 16 * 1024
        play("a")
        waitFor(10_000, "новая ссылка") { server.requests.any { it.first == "v2" && it.second >= 16 * 1024 } }
        val from = frames.size
        waitFor(10_000, "кадры дальше места отказа") { frames.size > from + 25 && frames.last() > 60 }
        assertEquals(listOf("a"), invalidated.toList())
        // сеанс не открывался заново: ссылку обновили на ходу
        assertEquals(2, resolved.size)
        assertEquals(frames.toList(), frames.sorted())
    }

    @Test fun otherFileByTheNewLinkIsOpenedAgainFromTheSamePlace() {
        clip = { server.stream(it.videoId, 1 + invalidated.size).copy(itag = 136 + invalidated.size) }
        server.forbidFrom = 16 * 1024
        play("a")
        waitFor(10_000, "кадры из нового файла") { frames.isNotEmpty() && frames.last() > 80 }
        assertPlaying()
        // поиск: первый, обновление ссылки и повторное открытие
        assertEquals(3, resolved.size)
        assertEquals(1, invalidated.size)
    }

    @Test fun brokenServerFallsBackToTheGradientWithoutRetrying() {
        server.broken = true
        play("a")
        waitFor(10_000, "отказ") { invalidated.size == 1 }
        Thread.sleep(600)
        assertEquals(1, resolved.size)
        assertIdle()
        // следующий трек получает клип как обычно
        server.broken = false
        play("b")
        assertPlaying()
    }

    @Test fun searchErrorIsNotRepeatedUntilTheTrackIsStartedAgain() {
        var fail = true
        clip = { if (fail) throw java.io.IOException("нет сети") else server.stream(it.videoId) }
        play("a")
        waitFor { resolved.size == 1 }
        assertIdle()
        assertEquals(1, resolved.size)
        fail = false
        play("b")
        assertPlaying()
        play("a")
        waitFor { resolved.size == 3 }
        assertPlaying()
    }

    private fun line(part: String) = waitFor(8_000, "строка «$part», есть: $lines") { lines.any { part in it } }

    @Test fun everyTrackGetsOneLineWithTheOutcome() {
        clip = { if (it.videoId == "none") null else server.stream(it.videoId) }
        play("a")
        assertPlaying()
        play("none")
        line("клип none: клипа нет")
        play("b")
        assertPlaying()
        line("клип b: показан (320×180 h264, точный)")
        Thread.sleep(800) // дольше сторожа: лишней строки после «показан» нет
        assertEquals(listOf("клип a: показан (320×180 h264, точный)", "клип none: клипа нет", "клип b: показан (320×180 h264, точный)"), lines.toList())
        assertTrue("адрес в журнале", lines.none { "127.0.0.1" in it })
    }

    @Test fun searchErrorIsNamedWithoutTheAddress() {
        clip = { throw java.io.IOException("отказ https://rr1---sn-abc.googlevideo.com/videoplayback?sig=1 конец") }
        play("a")
        line("клип a: поиск не удался: IOException (отказ … конец)")
    }

    @Test fun nowhereToShowIsWrittenOnceTheTrackPlays() {
        controller.setShown(false, "открыт вход")
        play("a")
        line("клип a: не показывается: открыт вход")
        assertIdle()
        assertEquals(1, lines.size)
        controller.setShown(true)
        assertPlaying()
    }

    @Test fun silenceIsExplainedByTheWatchdog() {
        play("a")
        audible = "another" // звук этого трека так и не пошёл
        line("клип a: пока не показан: ждём звук этого трека")
        audible = "a"
        line("клип a: показан")
    }

    @Test fun cancelBeforeTheFirstFrameSaysWhy() {
        server.delayMs = 10_000
        play("a")
        waitFor { server.requests.isNotEmpty() }
        controller.setWindowActive(false)
        line("клип a: не успел показаться: окно свёрнуто или в трее")
        server.delayMs = 0
    }

    @Test fun whateverIsOutsideStopsAndItsEndResumes() {
        play("a")
        assertPlaying()
        for (reason in listOf("компьютер заблокирован", "монитор выключен", "окно закрыто другим окном", "лимитное подключение")) {
            outside = reason
            assertIdle()
            outside = null
            assertPlaying()
        }
    }

    @Test fun errorFromTheSearchDoesNotStopClipsForGood() {
        clip = { if (it.videoId == "a") throw NoClassDefFoundError("нет класса") else server.stream(it.videoId) }
        play("a")
        line("клип a: ошибка: NoClassDefFoundError")
        play("b")
        assertPlaying()
    }

    private fun loose() {
        clip = { server.stream(it.videoId).copy(loose = true) }
    }

    /** Клип на 5 секунд впереди песни. */
    private fun shifted(s: ClipStream) =
        ClipCheck.Show(s.copy(loose = false, audioSync = true, needsCheck = false, segments = listOf(ClipSegment(0, 5_000, 20_000))))

    @Test fun quickComparisonIsAppliedBeforeTheFirstFrame() {
        loose()
        align = { shifted(it) }
        play("a")
        line("клип a: показан (320×180 h264, сдвиг 5000 мс по звуку)")
        // номер кадра × 40 мс: картинка сразу с пятой секунды
        assertTrue("первый кадр ${frames.first()}", frames.first() >= 120)
    }

    @Test fun slowComparisonShiftsTheShownClipWithoutHidingIt() {
        loose()
        val ready = CompletableDeferred<Unit>()
        align = { ready.await(); shifted(it) }
        play("a")
        line("клип a: показан (320×180 h264, без синхронизации)")
        assertPlaying()
        assertTrue(frames.last() < 120)
        ready.complete(Unit)
        waitFor(what = "сдвиг") { assertTrue("клип гас", surface.visible); frames.last() > 130 }
        line("клип a: синхронизирован (сдвиг 5000 мс по звуку)")
        assertEquals("клип не открывался заново", 1, resolved.size)
    }

    @Test fun changingTheTrackDropsTheComparison() {
        loose()
        align = { awaitCancellation() }
        play("a")
        assertPlaying()
        play("b")
        waitFor(what = "отмена") { "a" in dropped }
        assertPlaying()
        controller.setWindowActive(false)
        waitFor(what = "отмена при сворачивании") { "b" in dropped }
    }

    @Test fun clipThatNeedsTheCheckIsNotShownBeforeTheAnswer() {
        clip = { server.stream(it.videoId).copy(loose = true, needsCheck = true) }
        val ready = CompletableDeferred<Unit>()
        align = { ready.await(); shifted(it) }
        play("a")
        Thread.sleep(900) // дольше обычного ожидания
        assertTrue(frames.isEmpty())
        assertFalse(surface.visible)
        assertTrue(surface.searching)
        ready.complete(Unit)
        line("клип a: показан (320×180 h264, сдвиг 5000 мс по звуку)")
    }

    @Test fun clipRejectedBySoundIsNotShown() {
        clip = { server.stream(it.videoId).copy(loose = true, needsCheck = true) }
        align = { ClipCheck.Hide("другой звук") }
        play("a")
        line("клип a: не показывается: другой звук")
        assertIdle()
        assertFalse(surface.searching)
        assertTrue(server.requests.isEmpty())
    }

    @Test fun unmatchedSoundIsNamedInTheLog() {
        loose()
        align = { ClipCheck.Show(it, "другой звук") }
        play("a")
        line("клип a: показан (320×180 h264, без синхронизации: другой звук)")
    }

    @Test fun exactClipIsNotCompared() {
        play("a")
        assertPlaying()
        assertTrue(compared.isEmpty())
    }

    @Test fun failingComparisonLeavesTheClipPlaying() {
        loose()
        align = { throw java.io.IOException("нет сети") }
        play("a")
        assertPlaying()
        line("клип a: показан (320×180 h264, без синхронизации)")
    }

    @Test fun closeStopsDecoderThreads() {
        play("a")
        assertPlaying()
        controller.close()
        waitFor(what = "потоки клипа") { Thread.getAllStackTraces().keys.none { it.name.startsWith("lyra-clip") && it.isAlive } }
    }
}
