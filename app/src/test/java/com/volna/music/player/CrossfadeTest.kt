package com.volna.music.player

import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CrossfadeTest {
    private class FakeVoices : CrossfadeEngine.Voices {
        var out = 1f; var inc = 1f
        var started: Long? = null; var stopped = 0; var paused = false
        override fun startOutgoing(positionMs: Long) { started = positionMs }
        override fun setOutgoingVolume(v: Float) { out = v }
        override fun setIncomingVolume(v: Float) { inc = v }
        override fun pauseOutgoing() { paused = true }
        override fun resumeOutgoing() { paused = false }
        override fun stopOutgoing() { stopped++ }
    }

    private val v = FakeVoices()
    private val engine = CrossfadeEngine(v)

    @Test fun `curve is equal power and monotonic`() {
        assertEquals(1f, CrossfadeCurve.fadeOut(0f), 1e-6f)
        assertEquals(0f, CrossfadeCurve.fadeOut(1f), 1e-6f)
        assertEquals(0f, CrossfadeCurve.fadeIn(0f), 1e-6f)
        assertEquals(1f, CrossfadeCurve.fadeIn(1f), 1e-6f)
        var prevOut = 2f; var prevIn = -1f
        for (i in 0..100) {
            val t = i / 100f
            val o = CrossfadeCurve.fadeOut(t); val n = CrossfadeCurve.fadeIn(t)
            assertEquals(1f, o * o + n * n, 1e-5f)
            assertTrue(o <= prevOut && n >= prevIn)
            prevOut = o; prevIn = n
        }
        assertEquals(CrossfadeCurve.fadeOut(0.5f), CrossfadeCurve.fadeIn(0.5f), 1e-6f)
    }

    @Test fun `planner disables and shortens for short tracks`() {
        assertEquals(0L, CrossfadePlanner.fadeMs(0, 200_000, 200_000))
        assertEquals(6_000L, CrossfadePlanner.fadeMs(6, 200_000, 200_000))
        assertEquals(6_000L, CrossfadePlanner.fadeMs(6, 200_000, null))
        // трек короче 2×N → N укорачивается до половины
        assertEquals(5_000L, CrossfadePlanner.fadeMs(6, 10_000, 200_000))
        assertEquals(4_000L, CrossfadePlanner.fadeMs(6, 200_000, 8_000))
        assertEquals(0L, CrossfadePlanner.fadeMs(6, 800, 200_000))
        assertEquals(12_000L, CrossfadePlanner.fadeMs(99, 200_000, 200_000))
    }

    @Test fun `smart mode blocks same album only`() {
        val a1 = Track("1", "A1", album = AlbumRef("alb", "Album"))
        val a2 = Track("2", "A2", album = AlbumRef("alb", "Album"))
        val other = Track("3", "B", album = AlbumRef("x", "X"))
        val none = Track("4", "N")
        assertTrue(CrossfadePlanner.blocksSameAlbum(a1, a2, true))
        assertFalse(CrossfadePlanner.blocksSameAlbum(a1, a2, false))
        assertFalse(CrossfadePlanner.blocksSameAlbum(a1, other, true))
        assertFalse(CrossfadePlanner.blocksSameAlbum(none, none, true))
        assertFalse(CrossfadePlanner.blocksSameAlbum(a1, null, true))
    }

    @Test fun `fade runs from incoming start and ends with full incoming volume`() {
        engine.begin(4_000, 100_000, now = 0)
        assertEquals(100_000L, v.started)
        assertEquals(0f, v.inc, 0f)
        assertEquals(1f, v.out, 0f)
        assertEquals(CrossfadeEngine.Phase.WAITING, engine.phase)
        engine.tick(500) // входящий ещё не играет — громкости не меняются
        assertEquals(0f, v.inc, 0f)
        engine.onIncomingPlaying(600)
        assertTrue(engine.tick(2_600)) // половина
        assertEquals(CrossfadeCurve.fadeOut(0.5f), v.out, 1e-4f)
        assertEquals(CrossfadeCurve.fadeIn(0.5f), v.inc, 1e-4f)
        assertFalse(engine.tick(4_600))
        assertEquals(1f, v.inc, 0f)
        assertEquals(1, v.stopped)
        assertFalse(engine.isActive)
    }

    @Test fun `pause freezes the fade and resume continues it`() {
        engine.begin(4_000, 0, now = 0)
        engine.onIncomingPlaying(0)
        engine.tick(1_000)
        engine.pause(1_000)
        assertTrue(v.paused)
        engine.tick(60_000) // долгая пауза не тратит время перехода
        assertTrue(engine.isActive)
        assertEquals(CrossfadeCurve.fadeIn(0.25f), v.inc, 1e-4f)
        engine.resume(60_000)
        assertFalse(v.paused)
        engine.tick(62_000)
        assertEquals(CrossfadeCurve.fadeIn(0.75f), v.inc, 1e-4f)
    }

    @Test fun `cancel on seek stops outgoing and restores incoming volume`() {
        engine.begin(4_000, 0, now = 0)
        engine.onIncomingPlaying(0)
        engine.tick(1_000)
        engine.cancel()
        assertFalse(engine.isActive)
        assertEquals(1f, v.inc, 0f)
        assertEquals(1, v.stopped)
        engine.cancel() // идемпотентно
        assertEquals(1, v.stopped)
    }

    @Test fun `incoming that never starts is abandoned`() {
        engine.begin(4_000, 0, now = 0)
        assertFalse(engine.tick(10_000))
        assertFalse(engine.isActive)
        assertEquals(1f, v.inc, 0f)
        assertTrue(abs(v.out - 1f) < 1f)
    }

    @Test fun `waiting is not abandoned while incoming is not ready - ghost keeps sounding`() {
        engine.begin(4_000, 0, now = 0)
        assertTrue(engine.tick(3_000, incomingReady = false)) // таймаут 2,5 с прошёл, но основной ещё не READY
        assertTrue(engine.tick(10_000, incomingReady = false))
        assertEquals(1f, v.out, 0f)
        assertEquals(0, v.stopped)
        assertFalse(engine.tick(10_100, incomingReady = true)) // готов, но так и не зазвучал → отмена с причиной
        assertTrue(engine.endReason.isNotBlank())
    }

    @Test fun `hard wait limit ends the transition even if incoming never becomes ready`() {
        engine.begin(4_000, 0, now = 0)
        assertFalse(engine.tick(25_000, incomingReady = false))
        assertEquals(1, v.stopped)
    }

    @Test fun `manual hard wait limit fades the outgoing out instead of cutting it`() {
        engine.begin(2_500, 0, now = 0, hardWaitMs = 3_000, hardWaitFadeMs = 300)
        assertTrue(engine.tick(2_900, incomingReady = false))
        assertEquals(1f, v.out, 0f)
        assertTrue(engine.tick(3_000, incomingReady = false)) // предел: начинается затухание, а не обрыв
        assertEquals(0, v.stopped)
        assertTrue(engine.tick(3_150, incomingReady = false))
        assertTrue("уходящий затухает: ${v.out}", v.out in 0.01f..0.95f)
        assertFalse(engine.tick(3_300, incomingReady = false))
        assertEquals(1, v.stopped)
    }

    @Test fun `fade continues seamlessly from the handover volumes`() {
        // после мини-перехода основной на 0, призрак на 1 — begin не должен «перезапускать» громкости скачком вниз у призрака
        engine.begin(4_000, 0, now = 0)
        assertEquals(1f, v.out, 0f)
        assertEquals(0f, v.inc, 0f)
        engine.onIncomingPlaying(100)
        assertEquals(1f, v.out, 1e-3f)
        assertEquals(0f, v.inc, 1e-3f)
    }

    // ── учёт прослушивания: переход по кроссфейду — дослушано, ручной — пропуск ──

    private class FakeBus : PlaybackEventBus {
        val log = ArrayList<PlaybackEvent>()
        override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow()
        override fun emit(event: PlaybackEvent) { log += event }
    }

    private fun trackerCase(kind: LeaveKind): List<PlaybackEvent> {
        val bus = FakeBus()
        val t = PlaybackTracker(bus, null, { false }, CoroutineScope(Dispatchers.Unconfined))
        val a = Track("a", "A", durationMs = 200_000)
        t.trackSelected(a, QueueSource.Search); t.playing()
        // кроссфейд 6 с начался на 194-й секунде (97% — выше порога дослушивания, но kind решает)
        t.left(kind, 194_000, 200_000)
        return bus.log
    }

    @Test fun `crossfade transition counts as completion`() {
        val log = trackerCase(LeaveKind.ENDED)
        assertTrue(log.last() is PlaybackEvent.Completed)
        assertEquals(200_000L, (log.last() as PlaybackEvent.Completed).playedMs)
    }

    @Test fun `manual skip stays a skip`() {
        val bus = FakeBus()
        val t = PlaybackTracker(bus, null, { false }, CoroutineScope(Dispatchers.Unconfined))
        t.trackSelected(Track("a", "A", durationMs = 200_000), QueueSource.Search); t.playing()
        t.left(LeaveKind.SKIPPED, 30_000, 200_000)
        assertTrue(bus.log.last() is PlaybackEvent.Skipped)
    }
}
