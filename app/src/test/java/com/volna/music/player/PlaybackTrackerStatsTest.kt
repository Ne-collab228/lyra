package com.volna.music.player

import com.volna.music.data.stats.ListenOutcome
import com.volna.music.data.stats.ListenSink
import com.volna.music.data.stats.ListenSnapshot
import com.volna.music.data.stats.PlayTimeMeter
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Учёт реально проигранного времени: пауза, буферизация, перемотка, кроссфейд. */
class PlaybackTrackerStatsTest {
    private class Sink : ListenSink {
        val checkpoints = ArrayList<ListenSnapshot>()
        val finals = ArrayList<Pair<ListenSnapshot, ListenOutcome>>()
        override fun checkpoint(s: ListenSnapshot) { checkpoints += s }
        override fun finish(s: ListenSnapshot, outcome: ListenOutcome) { finals += s to outcome }
    }

    private class Bus : PlaybackEventBus {
        override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow()
        override fun emit(event: PlaybackEvent) {}
    }

    private var now = 0L
    private var offline = false
    private val sink = Sink()
    private val tracker = PlaybackTracker(
        Bus(), null, { false }, CoroutineScope(Dispatchers.Unconfined),
        listens = sink, clock = { now }, wallClock = { 1_700_000_000_000L + now }, offline = { offline },
    )
    private val a = Track("a", "A", listOf(ArtistRef("x", "X")), durationMs = 200_000)
    private val b = Track("b", "B", listOf(ArtistRef("y", "Y")), durationMs = 180_000)
    private val wave = QueueSource.Wave(WaveSeed.MyWave)

    private fun advance(ms: Long) { now += ms }

    @Test fun `pause does not add time`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(100_000)
        tracker.paused(); advance(500_000)            // пауза на 8 минут
        tracker.playing(); advance(20_000)
        tracker.left(LeaveKind.SKIPPED, 120_000, 200_000)
        assertEquals(120_000, sink.finals.single().first.playedMs)
        assertEquals(ListenOutcome.SKIPPED, sink.finals.single().second)
    }

    @Test fun `buffering stalls are not counted`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(10_000)
        tracker.paused(); advance(7_000)               // isPlaying=false при буферизации
        tracker.playing(); advance(5_000)
        tracker.left(LeaveKind.SKIPPED, 15_000, 200_000)
        assertEquals(15_000, sink.finals.single().first.playedMs)
    }

    @Test fun `seeking does not inflate time - only real elapsed time counts`() {
        tracker.trackSelected(a, null); tracker.playing()
        advance(5_000)
        // перемотка на 3:00 — позиция прыгнула, звучащее время нет; плеер на миг не играет
        tracker.paused(); advance(300); tracker.playing()
        advance(5_000)
        tracker.left(LeaveKind.SKIPPED, 185_000, 200_000) // позиция 3:05, но звучало 10,3 с
        val s = sink.finals.single().first
        assertEquals(10_000, s.playedMs)
    }

    @Test fun `natural end of a full listen counts the real time and is completed`() {
        tracker.trackSelected(a, null); tracker.playing()
        advance(200_000)
        tracker.left(LeaveKind.ENDED, 199_900, 200_000)
        val (s, o) = sink.finals.single()
        assertEquals(200_000, s.playedMs)               // хвост 100 мс — не ложный кроссфейд
        assertEquals(ListenOutcome.COMPLETED, o)
    }

    @Test fun `crossfade counts each track by its own sounding time without double counting`() {
        // A играет 194 с, затем кроссфейд 6 с: на втором плеере доигрывает хвост A, а основной уже играет B
        tracker.trackSelected(a, wave); tracker.playing()
        advance(194_000)
        tracker.left(LeaveKind.ENDED, 194_000, 200_000) // переход «как дослушан»: позиция = длительность − fade
        tracker.trackSelected(b, wave); tracker.playing()
        advance(6_000)                                   // оба звучат
        tracker.addTail(6_000)                           // призрак реально доиграл 6 с хвоста A
        advance(174_000)
        tracker.left(LeaveKind.ENDED, 180_000, 180_000)
        val (sa, oa) = sink.finals[1]
        val (sb, _) = sink.finals[2]
        assertEquals(200_000, sa.playedMs)               // 194 с + хвост 6 с, не больше длины трека
        assertEquals(ListenOutcome.COMPLETED, oa)
        assertEquals(180_000, sb.playedMs)               // B: ровно своё звучание (6 + 174 с)
        assertNotEquals(sa.id, sb.id)
    }

    @Test fun `skip before the end is skipped with only played time`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(4_000)
        tracker.left(LeaveKind.SKIPPED, 4_000, 200_000)
        val (s, o) = sink.finals.single()
        assertEquals(4_000, s.playedMs)
        assertEquals(ListenOutcome.SKIPPED, o)
    }

    @Test fun `track that never started produces no listen`() {
        tracker.trackSelected(a, wave)
        advance(10_000)
        tracker.left(LeaveKind.SKIPPED, 0, 200_000)
        assertTrue(sink.finals.isEmpty())
    }

    @Test fun `leave is idempotent`() {
        tracker.trackSelected(a, wave); tracker.playing(); advance(40_000)
        tracker.left(LeaveKind.SKIPPED, 40_000, 200_000)
        tracker.left(LeaveKind.SKIPPED, 40_000, 200_000)
        assertEquals(1, sink.finals.size)
    }

    @Test fun `checkpoints every twenty seconds of played time share the id with the final record`() {
        tracker.trackSelected(a, wave); tracker.playing()
        repeat(7) { advance(10_000); tracker.progress(it * 10_000L) }   // 70 с
        assertEquals(listOf(20_000L, 40_000L, 60_000L), sink.checkpoints.map { it.playedMs })
        tracker.left(LeaveKind.SKIPPED, 70_000, 200_000)
        assertTrue(sink.checkpoints.all { it.id == sink.finals.single().first.id })
        assertEquals(70_000, sink.finals.single().first.playedMs)
    }

    @Test fun `snapshot carries source offline flag and start time`() {
        offline = true
        advance(1_000)
        tracker.trackSelected(a, QueueSource.Downloads); tracker.playing(); advance(35_000)
        tracker.left(LeaveKind.SKIPPED, 35_000, 200_000)
        val s = sink.finals.single().first
        assertEquals(QueueSource.Downloads, s.source)
        assertTrue(s.offline)
        assertEquals(1_700_000_001_000L, s.startedAt)
        assertEquals("a", s.track.videoId)
    }

    @Test fun `meter is robust to double resume and pause without resume`() {
        var t = 0L
        val m = PlayTimeMeter { t }
        m.pause(); m.resume(); t += 1_000; m.resume(); t += 1_000; m.pause(); m.pause(); t += 5_000
        assertEquals(2_000, m.totalMs())
        m.add(500); m.add(-10)
        assertEquals(2_500, m.totalMs())
        m.reset()
        assertEquals(0, m.totalMs())
    }

    @Test fun `cancelled crossfade credits only the tail the ghost actually played`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(194_000)
        tracker.left(LeaveKind.ENDED, 194_000, 200_000)
        tracker.addTail(900)                             // переход отменили через 0,9 с
        assertEquals(194_900, sink.finals.last().first.playedMs)
        assertEquals(ListenOutcome.COMPLETED, sink.finals.last().second)
    }

    @Test fun `pause writes a checkpoint so up to twenty seconds are not lost`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(12_000)
        tracker.paused()
        assertEquals(12_000, sink.checkpoints.last().playedMs)
        assertTrue(sink.finals.isEmpty())
    }

    @Test fun `service destroyed finishes the listen as interrupted, not skipped`() {
        tracker.trackSelected(a, wave); tracker.playing()
        advance(30_000)
        tracker.interrupted(30_000, 200_000)
        val (s, o) = sink.finals.single()
        assertEquals(30_000, s.playedMs)
        assertEquals(ListenOutcome.INTERRUPTED, o)
        tracker.interrupted(30_000, 200_000)             // идемпотентно
        assertEquals(1, sink.finals.size)
    }
}
