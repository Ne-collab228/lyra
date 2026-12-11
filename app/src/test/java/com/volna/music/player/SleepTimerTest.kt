package com.volna.music.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerTest {
    @Test fun `countdown ticks, then fires once and turns off`() = runTest {
        val timer = SleepTimer(this, nowMs = { currentTime })
        var fired = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { timer.fired.collect { fired++ } }
        timer.start(durationMs = 10_000)
        assertEquals(SleepTimerState.Countdown(10_000, 10_000), timer.state.value)
        advanceTimeBy(4_000)
        assertTrue((timer.state.value as SleepTimerState.Countdown).remainingMs in 5_000L..7_000L)
        testScheduler.advanceUntilIdle()
        assertEquals(1, fired)
        assertEquals(SleepTimerState.Off, timer.state.value)
    }

    @Test fun `cancel stops the timer without firing`() = runTest {
        val timer = SleepTimer(this, nowMs = { currentTime })
        var fired = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { timer.fired.collect { fired++ } }
        timer.start(minutes = 5)
        advanceTimeBy(1_000)
        timer.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals(0, fired)
        assertEquals(SleepTimerState.Off, timer.state.value)
    }

    @Test fun `extend adds time to an active countdown`() = runTest {
        val timer = SleepTimer(this, nowMs = { currentTime })
        var fired = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { timer.fired.collect { fired++ } }
        timer.start(durationMs = 60_000)
        advanceTimeBy(30_000)
        timer.extend(minutes = 1)
        advanceTimeBy(60_000)
        assertEquals(0, fired) // 30 с + 60 с < 120 с
        testScheduler.advanceUntilIdle()
        assertEquals(1, fired)
        assertEquals(120_000L, currentTime)
    }

    @Test fun `restarting replaces the previous countdown`() = runTest {
        val timer = SleepTimer(this, nowMs = { currentTime })
        var fired = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { timer.fired.collect { fired++ } }
        timer.start(durationMs = 10_000)
        timer.start(durationMs = 50_000)
        advanceTimeBy(20_000)
        assertEquals(0, fired)
        testScheduler.advanceUntilIdle()
        assertEquals(1, fired)
    }

    @Test fun `end of track mode triggers only through onTrackEnded`() = runTest {
        val timer = SleepTimer(this, nowMs = { currentTime })
        assertFalse(timer.onTrackEnded())
        timer.startEndOfTrack()
        assertEquals(SleepTimerState.EndOfTrack, timer.state.value)
        assertTrue(timer.onTrackEnded())
        assertEquals(SleepTimerState.Off, timer.state.value)
        assertFalse(timer.onTrackEnded())
    }
}
