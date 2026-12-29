package com.volna.music.player.clip

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaPeriod
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeSampleStream
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.test.core.app.ApplicationProvider
import com.volna.music.domain.ClipMode
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ClipStream
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/** Клип на настоящем ExoPlayer с FakeClock: поддельные только видеодорожка, звук и поиск клипа. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipControllerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = FakeClock(/* isAutoAdvancing = */ true)

    /** Звук: позиция идёт по часам, пока «играет». */
    private inner class FakeAudio : ClipAudio {
        private var base = 0L
        private var since = 0L
        private var playing = false

        override val audioAdvancing: Boolean get() = playing
        override val audioPositionMs: Long get() = if (playing) base + clock.elapsedRealtime() - since else base

        fun play() { if (!playing) { since = clock.elapsedRealtime(); playing = true } }
        fun pause() { base = audioPositionMs; playing = false }
        fun seek(ms: Long) { base = ms; since = clock.elapsedRealtime() }
    }

    private class FakeResolver : ClipResolver {
        val asked = ArrayList<String>()
        val invalidated = ArrayList<String>()
        var answer: (Track) -> ClipStream? = { stream(it.videoId) }
        override suspend fun clip(track: Track): ClipStream? { asked += track.videoId; return answer(track) }
        override fun invalidate(trackId: String) { invalidated += trackId }
    }

    private val audio = FakeAudio()
    private val resolver = FakeResolver()
    private val players = ArrayList<ExoPlayer>()
    private var videoDurationMs = 200_000L
    private var sourcesMade = 0
    private val surface = Surface(SurfaceTexture(1))

    private val engine = object : ClipEngine {
        override fun createPlayer(audioStarved: () -> Boolean): ExoPlayer =
            TestExoPlayerBuilder(context).setClock(clock).build().also { players += it }

        override fun mediaSource(stream: ClipStream): MediaSource {
            sourcesMade++
            val window = FakeTimeline.TimelineWindowDefinition.Builder()
                .setSeekable(true).setDurationUs(videoDurationMs * 1000).setWindowPositionInFirstPeriodUs(0).build()
            val frames = FakeMediaPeriod.TrackDataFactory { _, _ ->
                (0 until videoDurationMs / 100).map { FakeSampleStream.FakeSampleStreamItem.oneByteSample(it * 100_000, C.BUFFER_FLAG_KEY_FRAME) } +
                    FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM
            }
            val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1280).setHeight(720).build()
            return FakeMediaSource(FakeTimeline(window), DrmSessionManager.DRM_UNSUPPORTED, frames, format)
        }
    }

    private val controller = ClipController(
        resolver, audio, engine, CoroutineScope(Dispatchers.Unconfined), clock, Looper.getMainLooper(), wallClockMs = { 1_000_000 },
    ).also {
        it.attach(object : ClipOutput {
            override fun bind(player: Player) = player.setVideoSurface(surface)
            override fun unbind(player: Player) = player.clearVideoSurface(surface)
        })
    }

    @After fun tearDown() {
        controller.release()
        surface.release()
    }

    private val a = Track("a", "A")
    private val b = Track("b", "B")

    private fun allow(mode: ClipMode = ClipMode.WIFI_ONLY) = controller.setConditions {
        ClipConditions(mode, online = true, wifi = true, foreground = true, surfaceVisible = true)
    }

    /** FakeClock идёт только по запланированным сообщениям: без плеера их нет, поэтому пока ждём, тикаем сами. */
    private fun runUntil(timeoutMs: Long = 60_000, what: () -> Boolean) {
        val handler = clock.createHandler(Looper.getMainLooper(), null)
        val beat = object : Runnable {
            override fun run() { handler.postDelayed(this, 50) }
        }
        handler.post(beat)
        try {
            RobolectricUtil.runMainLooperUntil({ what() }, timeoutMs, clock)
        } finally {
            handler.removeCallbacks(beat)
        }
    }

    private fun runFor(ms: Long) {
        val until = clock.elapsedRealtime() + ms
        runUntil(ms * 2 + 60_000) { clock.elapsedRealtime() >= until }
    }

    private fun drift(): Long = controller.player!!.currentPosition - audio.audioPositionMs

    private fun startPlaying(track: Track = a) {
        allow()
        audio.play()
        controller.onAudio(track, false)
        runUntil { controller.visible.value }
    }

    @Test fun `clip appears after the sound started and follows it`() {
        startPlaying()
        assertEquals(listOf("a"), resolver.asked)
        assertEquals(1, players.size)
        assertTrue(controller.active.value)
        assertEquals(ClipVideoSize(1280, 720), controller.videoSize.value)
        runFor(10_000)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 300)
        assertTrue(controller.player!!.isPlaying)
    }

    @Test fun `nothing is requested while the setting is off`() {
        allow(ClipMode.OFF)
        audio.play()
        controller.onAudio(a, false)
        runFor(5_000)
        assertTrue(resolver.asked.isEmpty())
        assertNull(controller.player)
    }

    @Test fun `restored paused queue does not download video`() {
        allow()
        controller.onAudio(a, false)
        runFor(5_000)
        assertNull(controller.player)
        assertFalse(controller.visible.value)
        assertTrue("и не ищем", resolver.asked.isEmpty())
        audio.play()
        controller.onAudio(a, true)
        controller.onAudio(a, false)
        runUntil { controller.visible.value }
    }

    @Test fun `seek of the sound moves the video`() {
        startPlaying()
        audio.seek(90_000)
        controller.onAudio(a, false)
        runFor(6_000)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 300)
        assertTrue(controller.visible.value)
    }

    @Test fun `small drift is caught up by speed without a seek`() {
        startPlaying()
        runFor(8_000)
        var seeks = 0
        controller.player!!.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) seeks++
            }
        })
        audio.seek(audio.audioPositionMs + 500)
        runUntil { controller.player!!.playbackParameters.speed > 1f }
        runFor(15_000)
        assertEquals(0, seeks)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 200)
        assertEquals(1f, controller.player!!.playbackParameters.speed)
    }

    @Test fun `pause stops the video on the same place`() {
        startPlaying()
        runFor(5_000)
        audio.pause()
        controller.onAudio(a, false)
        runFor(3_000)
        val p = controller.player!!
        assertFalse(p.isPlaying)
        val frozen = p.currentPosition
        runFor(3_000)
        assertEquals(frozen, p.currentPosition)
        assertTrue(abs(drift()) <= 300)
        assertTrue("кадр остаётся на экране", controller.visible.value)
        // перемотка на паузе тоже двигает кадр
        audio.seek(120_000)
        controller.onAudio(a, false)
        runUntil { abs(p.currentPosition - 120_000) <= 100 }
        audio.play()
        controller.onAudio(a, false)
        runUntil { p.isPlaying }
    }

    @Test fun `repeat of the track starts the clip over`() {
        videoDurationMs = 20_000
        startPlaying()
        runUntil { controller.player!!.playbackState == Player.STATE_ENDED || audio.audioPositionMs > 22_000 }
        runFor(2_000)
        assertFalse("клип кончился раньше песни — градиент", controller.visible.value)
        audio.seek(0)
        controller.onAudio(a, false)
        runUntil { controller.visible.value }
        runFor(5_000)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 300)
    }

    @Test fun `gap in the clip brings the gradient back`() {
        resolver.answer = {
            stream(it.videoId, listOf(ClipSegment(0, 0, 10_000), ClipSegment(20_000, 10_000, 100_000)))
        }
        startPlaying()
        runUntil { audio.audioPositionMs > 12_000 }
        runFor(500)
        assertFalse(controller.visible.value)
        assertFalse(controller.player!!.isPlaying)
        runUntil { audio.audioPositionMs > 21_000 && controller.visible.value }
        runFor(5_000)
        val expected = audio.audioPositionMs - 10_000
        assertTrue("время клипа сдвинуто на вставку: ${controller.player!!.currentPosition} vs $expected", abs(controller.player!!.currentPosition - expected) <= 300)
    }

    @Test fun `next track gets its own clip, a track without clip shows the gradient`() {
        startPlaying()
        val first = players.single()
        audio.seek(0)
        controller.onAudio(b, false)
        assertFalse(controller.visible.value)
        assertTrue("старый плеер освобождён сразу", first.isReleased)
        runUntil { controller.visible.value }
        assertNotSame(first, controller.player)
        assertEquals(listOf("a", "b"), resolver.asked)

        resolver.answer = { null }
        controller.onAudio(Track("c", "C"), false)
        runFor(5_000)
        assertEquals("c", resolver.asked.last())
        assertNull(controller.player)
        assertFalse(controller.active.value)
    }

    @Test fun `skipped tracks are not searched`() {
        allow()
        audio.play()
        controller.onAudio(a, false)
        runFor(100)
        controller.onAudio(b, false)
        runUntil { controller.visible.value }
        assertEquals(listOf("b"), resolver.asked)
    }

    @Test fun `leaving the screen releases the player and coming back restores it`() {
        startPlaying()
        val first = controller.player!!
        controller.setConditions { it.copy(foreground = false) }
        assertTrue(first.isReleased)
        assertNull(controller.player)
        assertFalse(controller.visible.value)
        runFor(5_000)
        assertEquals("в фоне плеер не создаётся", 1, players.size)
        controller.setConditions { it.copy(foreground = true) }
        runUntil { controller.visible.value }
        runFor(5_000)
        assertTrue(abs(drift()) <= 300)
        assertEquals("клип второй раз не ищем", listOf("a"), resolver.asked)
    }

    @Test fun `screen off stops video and network at once, screen on picks the clip up where the song is`() {
        startPlaying()
        runFor(5_000)
        val first = controller.player!!
        val sources = sourcesMade

        controller.setConditions { it.copy(screenOn = false) }
        // сразу, без ожиданий: декодер и загрузка остановлены вместе с плеером
        assertTrue(first.isReleased)
        assertNull(controller.player)
        assertFalse(controller.visible.value)
        assertFalse(controller.active.value)
        // музыка идёт дальше, а клип ничего не ищет и не качает, даже когда песня сменилась
        val atOff = audio.audioPositionMs
        runFor(30_000)
        controller.onAudio(a, true)
        controller.onAudio(a, false)
        controller.onAudio(b, false)
        audio.seek(0)
        runFor(30_000)
        assertEquals(1, players.size)
        assertEquals(sources, sourcesMade)
        assertEquals(listOf("a"), resolver.asked)
        assertTrue(audio.audioAdvancing && atOff > 0)

        controller.setConditions { it.copy(screenOn = true) }
        runUntil { controller.visible.value }
        runFor(5_000)
        assertTrue("клип с того места, где песня: ${drift()}", abs(drift()) <= 300)
        assertEquals(listOf("a", "b"), resolver.asked)
    }

    @Test fun `after screen on the clip continues from the current place of the same song`() {
        startPlaying()
        controller.setConditions { it.copy(screenOn = false) }
        runFor(60_000)
        controller.setConditions { it.copy(screenOn = true) }
        assertTrue("плеер открывается сразу на текущем месте", controller.player!!.currentPosition >= 60_000)
        runUntil { controller.visible.value }
        runFor(5_000)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 300)

        // погасили на паузе — после включения кадр того же места
        audio.pause()
        controller.onAudio(a, false)
        controller.setConditions { it.copy(screenOn = false) }
        controller.setConditions { it.copy(screenOn = true) }
        runUntil { controller.visible.value }
        runFor(3_000)
        assertFalse(controller.player!!.isPlaying)
        assertTrue("расхождение ${drift()}", abs(drift()) <= 300)
        assertEquals("клип второй раз не ищем", listOf("a"), resolver.asked)
    }

    @Test fun `power saving, mobile network, offline and hidden surface release the player`() {
        startPlaying()
        val changes = listOf<(ClipConditions) -> ClipConditions>(
            { it.copy(powerSave = true) },
            { it.copy(wifi = false) },
            { it.copy(online = false, wifi = false) },
            { it.copy(surfaceVisible = false) },
            { it.copy(mode = ClipMode.OFF) },
        )
        for (change in changes) {
            controller.setConditions(change)
            assertNull(controller.player)
            assertTrue(players.last().isReleased)
            allow()
            runUntil { controller.visible.value }
        }
        controller.setConditions { it.copy(mode = ClipMode.ALWAYS, wifi = false) }
        assertNotNull(controller.player)
    }

    private fun httpError(code: Int) = androidx.media3.exoplayer.ExoPlaybackException.createForSource(
        HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), DataSpec(android.net.Uri.EMPTY), ByteArray(0)),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )

    /** Ошибку плеера подменяем: слушатель контроллера получает её так же, как настоящую. */
    private fun fail(error: PlaybackException) {
        val p = controller.player!!
        val field = ClipController::class.java.getDeclaredField("listener").apply { isAccessible = true }
        (field.get(controller) as Player.Listener).onPlayerError(error)
        runUntil { p.isReleased }
    }

    @Test fun `expired link is refreshed once`() {
        startPlaying()
        fail(httpError(403))
        assertEquals(listOf("a"), resolver.invalidated)
        runUntil { controller.visible.value }
        assertEquals(listOf("a", "a"), resolver.asked)
        fail(httpError(403))
        runFor(5_000)
        assertNull("вторая подряд — сдаёмся", controller.player)
        assertEquals(2, resolver.asked.size)
    }

    @Test fun `link about to expire is taken again before opening`() {
        var links = 0
        resolver.answer = { stream(it.videoId).copy(expiresAtMs = if (links++ == 0) 1_030_000 else 10_000_000) }
        startPlaying()
        assertEquals(listOf("a"), resolver.invalidated)
        assertEquals(2, resolver.asked.size)
        assertEquals(1, players.size)
    }

    @Test fun `a link that always looks expired does not loop`() {
        resolver.answer = { stream(it.videoId).copy(expiresAtMs = 1_000) }
        startPlaying()
        runFor(10_000)
        assertEquals(2, resolver.asked.size)
        assertEquals(listOf("a"), resolver.invalidated)
        assertEquals(1, players.size)
    }

    @Test fun `decoder failure turns the clip off for this track only`() {
        startPlaying()
        fail(androidx.media3.exoplayer.ExoPlaybackException.createForUnexpected(RuntimeException(), PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        runFor(3_000)
        assertNull(controller.player)
        controller.onAudio(b, false)
        runUntil { controller.visible.value }
        controller.onAudio(a, false)
        runFor(3_000)
        assertNull("этот клип больше не пробуем", controller.player)
    }

    @Test fun `dropped frames turn the clip off`() {
        startPlaying()
        runFor(5_000)
        controller.onDroppedFrames(200)
        runFor(1_000)
        assertNull(controller.player)
        assertFalse(controller.visible.value)
    }

    @Test fun `search error is silent and not repeated until the track is played again`() {
        resolver.answer = { throw java.io.IOException("сеть") }
        allow()
        audio.play()
        controller.onAudio(a, false)
        runFor(5_000)
        assertNull(controller.player)
        assertEquals(1, resolver.asked.size)
        resolver.answer = { stream(it.videoId) }
        controller.setConditions { it.copy(wifi = false) }
        allow()
        controller.setConditions { it.copy(screenOn = false) }
        allow()
        runFor(5_000)
        assertEquals("по кругу не повторяем", 1, resolver.asked.size)
        controller.onAudio(b, false)
        runUntil { controller.visible.value }
        controller.onAudio(a, false)
        runUntil { controller.visible.value && resolver.asked == listOf("a", "b", "a") }
    }

    private companion object {
        fun stream(id: String, segments: List<ClipSegment> = emptyList()) = ClipStream(
            trackId = id, clipVideoId = "v$id", url = "https://example.invalid/$id", itag = 136, mimeType = "video/mp4",
            width = 1280, height = 720, contentLength = null, durationMs = null, expiresAtMs = 10_000_000, segments = segments,
        )
    }
}
