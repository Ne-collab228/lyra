package com.volna.music.desktop.player

import com.volna.music.domain.RepeatMode
import com.volna.music.domain.model.Track
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayQueueTest {
    private fun t(id: String) = Track(videoId = id, title = id)
    private fun queue(n: Int, start: Int = 0, shuffle: Boolean = false) = PlayQueue(Random(42)).apply {
        replace((0 until n).map { t("t$it") }, start)
        setShuffleEnabled(shuffle)
    }

    @Test fun sequentialStopsAtEnd() {
        val q = queue(3)
        assertEquals("t0", q.current?.videoId)
        assertTrue(q.advance(true)); assertTrue(q.advance(true))
        assertEquals("t2", q.current?.videoId)
        assertNull(q.peekNext(true))
        assertFalse(q.advance(true))
    }

    @Test fun repeatAllWraps() {
        val q = queue(2).apply { repeat = RepeatMode.ALL }
        q.advance(true); q.advance(true)
        assertEquals("t0", q.current?.videoId)
    }

    @Test fun repeatOneOnlyOnAutoAdvance() {
        val q = queue(3).apply { repeat = RepeatMode.ONE }
        assertEquals("t0", q.peekNext(true)?.videoId)
        assertEquals("t1", q.peekNext(false)?.videoId)
    }

    @Test fun previousAtStartStays() {
        val q = queue(3)
        assertNull(q.peekPrevious())
        q.advance(false)
        assertTrue(q.stepBack())
        assertEquals("t0", q.current?.videoId)
    }

    @Test fun shuffleVisitsEveryTrackOnceStartingWithCurrent() {
        val q = queue(8, start = 3, shuffle = true)
        val seen = mutableListOf(q.current!!.videoId)
        while (q.advance(true)) seen.add(q.current!!.videoId)
        assertEquals("t3", seen.first())
        assertEquals(8, seen.size)
        assertEquals(8, seen.toSet().size)
        assertEquals((0 until 8).map { "t$it" }.toSet(), seen.toSet())
    }

    @Test fun displayOrderKeptUnderShuffle() {
        val q = queue(5, shuffle = true)
        assertEquals((0 until 5).map { "t$it" }, q.tracks.map { it.videoId })
    }

    @Test fun insertNextPlaysRightAfterCurrent() {
        val q = queue(3)
        q.insertNext(t("x"))
        assertEquals("x", q.peekNext(false)?.videoId)
        assertEquals(4, q.size)
    }

    @Test fun appendGoesToTheEnd() {
        val q = queue(2)
        q.append(listOf(t("a"), t("b")))
        assertEquals(listOf("t0", "t1", "a", "b"), q.tracks.map { it.videoId })
    }

    @Test fun removeCurrentMovesOn() {
        val q = queue(3)
        assertTrue(q.remove(0))
        assertEquals("t1", q.current?.videoId)
        assertEquals(2, q.size)
    }

    @Test fun removeOtherKeepsCurrent() {
        val q = queue(3, start = 1)
        assertFalse(q.remove(2))
        assertEquals("t1", q.current?.videoId)
    }

    @Test fun moveKeepsCurrentTrack() {
        val q = queue(4, start = 1)
        q.move(0, 3)
        assertEquals("t1", q.current?.videoId)
        assertEquals(listOf("t1", "t2", "t3", "t0"), q.tracks.map { it.videoId })
        assertEquals(0, q.currentIndex)
    }

    @Test fun moveToJumpsByIndex() {
        val q = queue(4)
        assertTrue(q.moveTo(2))
        assertEquals("t2", q.current?.videoId)
        assertFalse(q.moveTo(10))
    }

    @Test fun emptyQueueIsSafe() {
        val q = PlayQueue()
        assertNull(q.current); assertNull(q.peekNext(true)); assertFalse(q.advance(true))
    }

    @Test fun updatingATrackKeepsOrderAndPlace() {
        val q = PlayQueue(kotlin.random.Random(1))
        q.replace(listOf("a", "b", "c", "b").map { com.volna.music.domain.model.Track(it, it) }, 1)
        q.setShuffleEnabled(true)
        val order = q.upcoming(10).map { it.videoId }
        assertEquals(listOf("a", "b", "c", "b"), q.tracks.map { it.videoId })
        q.update("b") { it.copy(videoId = "B") }
        assertEquals(listOf("a", "B", "c", "B"), q.tracks.map { it.videoId })
        assertEquals("B", q.current?.videoId)
        assertEquals(order.map { if (it == "b") "B" else it }, q.upcoming(10).map { it.videoId })
    }
}
