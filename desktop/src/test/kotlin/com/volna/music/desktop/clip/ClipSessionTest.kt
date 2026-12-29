package com.volna.music.desktop.clip

import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ClipStream
import com.volna.music.player.source.RangeSource
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Синхронизация клипа с часами звука на коротком видео с пронумерованными кадрами (локальный HTTP). */
class ClipSessionTest {
    private class Shown(val number: Int, val ptsMs: Long, val clipMs: Long)

    private val client = OkHttpClient()
    private val closers = ArrayList<AutoCloseable>()

    @After fun tearDown() = closers.asReversed().forEach { it.close() }

    private inner class Rig(file: String = "frames.mp4", segments: List<ClipSegment> = emptyList(), duration: Long = 20_000, length: Boolean = true) {
        val server = RangeServer(ClipMedia.bytes(file)).also { closers += it }
        val clock = FakeClock()
        val surface = ClipSurface(post = { it.run() })
        val frames = CopyOnWriteArrayList<Shown>()
        val stream: ClipStream = server.stream("t", durationMs = duration, length = if (length) server.size else null).copy(segments = segments)
        val bytes = ClipBytes(client, RangeSource(stream.url, totalLength = stream.contentLength), null, chunkSize = 8 * 1024)
        val session = ClipSession(stream, bytes, clock::position, surface, { println(it) }) { pts, clip ->
            frames += Shown(ClipMedia.number(surface.image!!), pts, clip)
        }.also { s -> closers += AutoCloseable { s.close(); check(s.join(2_000)) { "поток клипа не остановился" } } }

        fun start() = apply { session.start(); waitFor(what = "первый кадр") { frames.isNotEmpty() || session.failed.isCompleted }; check(!session.failed.isCompleted) }

        fun assertSynced(from: Int, toleranceMs: Long = 150) {
            val late = frames.drop(from).filter { abs(it.number * 40L - it.clipMs) > toleranceMs }
            assertTrue("расхождение: ${late.map { "${it.number * 40}/${it.clipMs}" }}", late.isEmpty())
        }
    }

    @Test fun framesFollowTheClock() {
        val rig = Rig().start()
        Thread.sleep(3_000)
        rig.assertSynced(1)
        val numbers = rig.frames.map { it.number }
        assertEquals(numbers, numbers.sorted().distinct())
        assertTrue("кадров за 3 с: ${numbers.size}", numbers.size in 55..90)
        // номер на картинке и время кадра совпадают: переход в BGRA и столбцы читаются
        assertTrue(rig.frames.all { abs(it.number * 40L - it.ptsMs) <= 1 })
        assertTrue(rig.surface.visible)
    }

    @Test fun vp9WebmAlsoPlays() {
        val rig = Rig("frames.webm", duration = 8_000).start()
        Thread.sleep(1_500)
        rig.assertSynced(1)
        assertTrue(rig.frames.size > 20)
    }

    @Test fun pauseFreezesAndSeekWhilePausedShowsTheNewPlace() {
        val rig = Rig().start()
        Thread.sleep(800)
        rig.clock.pause()
        Thread.sleep(200)
        val paused = rig.frames.size
        Thread.sleep(500)
        assertEquals("на паузе кадры не идут", paused, rig.frames.size)

        rig.clock.seek(10_000)
        waitFor(what = "кадр после перемотки на паузе") { rig.frames.size > paused && abs(rig.frames.last().number - 250) <= 2 }
        Thread.sleep(300)
        assertTrue(abs(rig.frames.last().number - 250) <= 2)

        rig.clock.seek(2_000)
        rig.clock.resume()
        waitFor(what = "кадр после перемотки назад") { rig.frames.last().number in 45..80 }
        val from = rig.frames.size
        Thread.sleep(1_000)
        rig.assertSynced(from)
        assertTrue(rig.frames.size - from > 15)
    }

    @Test fun forwardSeekAndRepeatFromStart() {
        val rig = Rig().start()
        Thread.sleep(500)
        rig.clock.seek(15_000)
        waitFor(what = "прыжок вперёд") { rig.frames.last().number >= 372 }
        var from = rig.frames.size
        Thread.sleep(700)
        rig.assertSynced(from)
        // повтор трека: позиция снова у нуля
        rig.clock.seek(0)
        waitFor(what = "повтор") { rig.frames.last().number < 30 }
        from = rig.frames.size
        Thread.sleep(700)
        rig.assertSynced(from)
    }

    @Test fun lateFramesAreSkippedNotPlayedInSlowMotion() {
        val rig = Rig().start()
        Thread.sleep(300)
        // позиция убежала на 2 с (переход по файлу для этого не нужен): отставшие кадры не показываются
        rig.clock.seek(rig.clock.position() + 2_000)
        val from = rig.frames.size
        waitFor(what = "догнали") { rig.frames.size > from + 5 }
        rig.assertSynced(from)
    }

    @Test fun segmentsShiftTimeAndHideOutside() {
        val rig = Rig(segments = listOf(ClipSegment(trackStartMs = 1_000, clipStartMs = 8_000, durationMs = 1_500)))
        rig.session.start()
        Thread.sleep(600)
        assertTrue("до начала участка показывать нечего", rig.frames.isEmpty())
        assertFalse(rig.surface.visible)
        waitFor(what = "участок клипа") { rig.frames.size > 10 }
        rig.assertSynced(1)
        assertTrue(rig.frames.first().number >= 198)
        waitFor(what = "конец участка") { !rig.surface.visible }
        assertTrue(rig.frames.last().number <= 8_000 / 40 + 38)
    }

    @Test fun videoEndHidesAndSeekBackBringsItBack() {
        val rig = Rig().start()
        rig.clock.seek(19_500)
        waitFor(what = "конец клипа") { !rig.surface.visible }
        rig.clock.seek(3_000)
        waitFor(what = "снова виден") { rig.surface.visible && rig.frames.last().number in 75..90 }
    }

    @Test fun cutResponsesAreRetried() {
        val rig = Rig()
        rig.server.cuts.set(2)
        rig.start()
        Thread.sleep(2_500)
        rig.assertSynced(1)
        assertTrue(rig.frames.size > 40)
        assertFalse(rig.session.failed.isCompleted)
    }

    @Test fun unknownLengthIsTakenFromTheServer() {
        val rig = Rig(length = false).start()
        rig.clock.seek(12_000)
        waitFor(what = "переход без известной длины") { rig.frames.last().number >= 300 }
    }

    @Test fun bufferStaysBoundedAndBytesMatch() {
        val data = ByteArray(200_000) { (it * 31 + it / 251).toByte() }
        val server = RangeServer(data).also { closers += it }
        val bytes = ClipBytes(client, RangeSource(server.url(), totalLength = null), null, chunkSize = 4096, ahead = 3).also { closers += it }
        assertEquals(data.size.toLong(), bytes.length)
        val out = ByteArray(data.size)
        var pos = 0
        val piece = ByteArray(1500)
        var peak = 0
        while (true) {
            val n = bytes.read(pos.toLong(), piece, 0, piece.size)
            if (n < 0) break
            System.arraycopy(piece, 0, out, pos, n)
            pos += n
            peak = maxOf(peak, bytes.bufferedBytes)
        }
        assertArrayEquals(data, out)
        assertTrue("в памяти $peak байт", peak <= 6 * 4096)
        // дальше вперёд на своё окно не качает
        val requests = server.requests.size
        Thread.sleep(300)
        assertEquals(requests, server.requests.size)
        // переход далеко назад и обратно
        assertEquals(data[50_000], piece.also { bytes.read(50_000, it, 0, 1) }[0])
        assertEquals(data[150_000], piece.also { bytes.read(150_000, it, 0, 1) }[0])
    }

    @Test fun errorOnTheNetworkThreadFailsTheReadInsteadOfHanging() {
        val broken = object : okhttp3.Call.Factory {
            override fun newCall(request: okhttp3.Request): okhttp3.Call = throw OutOfMemoryError("нет памяти")
        }
        val bytes = ClipBytes(broken, RangeSource("http://127.0.0.1:1/x", totalLength = 10_000), null).also { closers += it }
        assertTrue(runCatching { bytes.read(0, ByteArray(10), 0, 10) }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun releaseDoesNotDropTheFrameThatWaitsToBeShown() {
        val posted = ArrayList<Runnable>()
        val surface = ClipSurface(post = { posted += it })
        val image = org.jetbrains.skia.Image.makeRaster(org.jetbrains.skia.ImageInfo.makeN32Premul(2, 2), ByteArray(16), 8)
        surface.begin(this)
        surface.release() // освобождение поставлено раньше, чем пришёл кадр паузы
        surface.publish(this, image, 0.3f)
        posted.forEach { it.run() }
        assertTrue(surface.visible)
        assertEquals(0.3f, surface.brightness, 0f)
        assertFalse(image.isClosed)
    }

    @Test fun closeUnblocksAStalledRead() {
        val server = RangeServer(ByteArray(10_000)).also { closers += it }
        server.delayMs = 10_000
        val bytes = ClipBytes(client, RangeSource(server.url(), totalLength = 10_000), null)
        var error: Throwable? = null
        val reader = Thread { try { bytes.read(0, ByteArray(10), 0, 10) } catch (e: Throwable) { error = e } }.apply { start() }
        Thread.sleep(200)
        bytes.close()
        reader.join(2_000)
        assertFalse(reader.isAlive)
        assertTrue(error is java.io.IOException)
    }
}
