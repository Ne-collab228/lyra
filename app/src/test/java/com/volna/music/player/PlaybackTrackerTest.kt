package com.volna.music.player

import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTrackerTest {
    private class FakeBus : PlaybackEventBus {
        val log = ArrayList<PlaybackEvent>()
        override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow()
        override fun emit(event: PlaybackEvent) { log += event }
    }

    private class FakeReporter : PlaybackReporter {
        val log = ArrayList<String>()
        override suspend fun reportStart(videoId: String) { log += "start:$videoId" }
        override suspend fun reportProgress(videoId: String, positionMs: Long) { log += "progress:$videoId:$positionMs" }
        override suspend fun reportEnd(videoId: String, positionMs: Long) { log += "end:$videoId:$positionMs" }
    }

    private val bus = FakeBus()
    private val reporter = FakeReporter()
    private var history = true
    private val tracker = PlaybackTracker(bus, reporter, { history }, CoroutineScope(Dispatchers.Unconfined), progressIntervalMs = 30_000)
    private val a = Track("a", "A", durationMs = 200_000)
    private val b = Track("b", "B")
    private val src = QueueSource.Search

    @Test fun `Started is emitted once when audio starts`() {
        tracker.trackSelected(a, src)
        assertTrue(bus.log.isEmpty())
        tracker.playing(); tracker.playing()
        assertEquals(1, bus.log.size)
        assertTrue(bus.log[0] is PlaybackEvent.Started)
        assertEquals(a, bus.log[0].track)
        assertEquals(src, bus.log[0].source)
    }

    @Test fun `natural end emits Completed with full duration`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.ENDED, 199_000, 200_000)
        val c = bus.log.last() as PlaybackEvent.Completed
        assertEquals(200_000, c.playedMs)
    }

    @Test fun `manual switch before 90 percent is Skipped with position and duration`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 12_000, 200_000)
        val s = bus.log.last() as PlaybackEvent.Skipped
        assertEquals(12_000, s.positionMs)
        assertEquals(200_000, s.durationMs)
    }

    @Test fun `manual switch at 90 percent or later counts as Completed`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 180_000, 200_000)
        assertTrue(bus.log.last() is PlaybackEvent.Completed)
    }

    @Test fun `just under 90 percent is still Skipped`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 179_999, 200_000)
        assertTrue(bus.log.last() is PlaybackEvent.Skipped)
    }

    @Test fun `silent leave (previous, dislike) gives no negative signal but keeps Completed at 90 percent`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SILENT, 10_000, 200_000)
        assertEquals(listOf(PlaybackEvent.Started::class), bus.log.map { it::class })
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SILENT, 195_000, 200_000)
        assertTrue(bus.log.last() is PlaybackEvent.Completed)
    }

    @Test fun `track that never played produces no events`() {
        tracker.trackSelected(a, src)
        tracker.left(LeaveKind.SKIPPED, 0, 0)
        assertTrue(bus.log.isEmpty())
    }

    @Test fun `leave is idempotent`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 1000, 200_000)
        tracker.left(LeaveKind.SKIPPED, 1000, 200_000)
        assertEquals(2, bus.log.size)
    }

    @Test fun `unknown duration falls back to track duration`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 190_000, 0)
        assertTrue(bus.log.last() is PlaybackEvent.Completed)
    }

    @Test fun `repeat of the same track produces a second Started`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.ENDED, 200_000, 200_000)
        tracker.trackSelected(a, src); tracker.playing()
        assertEquals(listOf("Started", "Completed", "Started"), bus.log.map { it::class.simpleName })
    }

    @Test fun `history reporter gets start, throttled progress and end`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.progress(10_000)   // рано
        tracker.progress(31_000)
        tracker.progress(40_000)   // ещё рано после предыдущего
        tracker.progress(62_000)
        tracker.left(LeaveKind.SKIPPED, 70_000, 200_000)
        assertEquals(listOf("start:a", "progress:a:31000", "progress:a:62000", "end:a:70000"), reporter.log)
    }

    @Test fun `nothing is reported when history sending is off, events still go to the bus`() {
        history = false
        tracker.trackSelected(a, src); tracker.playing()
        tracker.left(LeaveKind.SKIPPED, 1000, 200_000)
        assertTrue(reporter.log.isEmpty())
        assertEquals(2, bus.log.size)
    }

    @Test fun `selecting next track without leave replaces current`() {
        tracker.trackSelected(a, src); tracker.playing()
        tracker.trackSelected(b, src)
        assertEquals(b, tracker.currentTrack)
    }
}
