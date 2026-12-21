package com.volna.music.player

import com.volna.music.domain.WaveEngine
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.WaveState
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveFeederTest {

    private fun t(i: Int) = Track("t$i", "T$i")

    private class FakeEngine(var startResult: List<Track>) : WaveEngine {
        var counter = 100
        val nextCalls = ArrayList<Int>()
        var startCalls = 0
        var stops = 0
        var failNext: Throwable? = null
        var emptyNextTimes = 0
        var gate: CompletableDeferred<Unit>? = null
        /** Треки, которые движок запретил (дизлайк после выдачи). */
        val blocked = HashSet<String>()
        override suspend fun filterAllowed(tracks: List<Track>): List<Track> = tracks.filter { it.videoId !in blocked }
        override val state: StateFlow<WaveState> = MutableStateFlow(WaveState())
        override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> { startCalls++; return startResult }
        override suspend fun next(count: Int): List<Track> {
            nextCalls += count
            gate?.await()
            failNext?.let { throw it }
            if (emptyNextTimes > 0) { emptyNextTimes--; return emptyList() }
            return List(count) { Track("n${counter++}", "N") }
        }
        override suspend fun shake() {}
        override suspend fun updateSettings(settings: WaveSettings) {}
        override fun stop() { stops++ }
        override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {}
        override suspend fun importFromAccount() {}
        override suspend fun resetProfile() {}
    }

    /** Очередь плеера: [current] — индекс текущего, всё после него — «впереди». */
    private class FakeQueue(initial: List<Track> = emptyList()) : WaveQueue {
        val items = ArrayList(initial)
        var current = 0
        override fun ahead() = (items.size - 1 - current).coerceAtLeast(0)
        override fun append(tracks: List<Track>) { items += tracks }
        fun advance() { current++ }
    }

    @Test fun `start returns current plus two ahead and buffers the surplus`() = runTest {
        val engine = FakeEngine(List(5) { t(it) })
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        val initial = feeder.start(WaveSeed.MyWave, WaveSettings())
        assertEquals(listOf(t(0), t(1), t(2)), initial)
        queue.append(initial)

        // трек 0 доигран: впереди 1 → нужен один; он берётся из буфера, движок не дёргается
        queue.advance()
        feeder.refill(); advanceUntilIdle()
        assertEquals(listOf(t(0), t(1), t(2), t(3)), queue.items)
        assertTrue(engine.nextCalls.isEmpty())
        // ещё шаг → снова из буфера
        queue.advance(); feeder.refill(); advanceUntilIdle()
        assertEquals(t(4), queue.items.last())
        assertTrue(engine.nextCalls.isEmpty())
        // буфер пуст: дозапрос идёт в движок
        queue.advance(); feeder.refill(); advanceUntilIdle()
        assertEquals(listOf(1), engine.nextCalls)
    }

    @Test fun `track disliked while waiting in the buffer never reaches the player`() = runTest {
        val engine = FakeEngine(List(6) { t(it) })
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        // t3 ждёт в буфере питателя — пользователь его дизлайкнул (в другом месте / статус пришёл из YouTube)
        engine.blocked += "t3"
        repeat(3) { queue.advance(); feeder.refill(); advanceUntilIdle() }
        assertFalse("дизлайкнутый из буфера попал в очередь плеера: ${queue.items.map { it.videoId }}", queue.items.any { it.videoId == "t3" })
        assertTrue(queue.items.any { it.videoId == "t4" })
    }

    @Test fun `never more than two ahead`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        repeat(20) {
            feeder.refill(); advanceUntilIdle()
            assertTrue("ahead=${queue.ahead()}", queue.ahead() <= 2)
            assertEquals(2, queue.ahead())
            queue.advance()
        }
    }

    @Test fun `refill requests only the missing number of tracks`() = runTest {
        val engine = FakeEngine(listOf(t(0), t(1), t(2)))
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); advanceUntilIdle()
        assertTrue(engine.nextCalls.isEmpty())    // уже 2 впереди
        queue.advance(); feeder.refill(); advanceUntilIdle()
        assertEquals(listOf(1), engine.nextCalls)
        queue.advance(); queue.advance(); feeder.refill(); advanceUntilIdle()
        assertEquals(listOf(1, 2), engine.nextCalls)
    }

    @Test fun `concurrent refill calls do not double request`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.gate = CompletableDeferred()
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); feeder.refill(); feeder.refill()
        advanceUntilIdle()
        assertEquals(listOf(2), engine.nextCalls)
        engine.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, queue.ahead())
    }

    @Test fun `answers that arrive after a wave restart are dropped`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.gate = CompletableDeferred()
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); advanceUntilIdle()           // запрос повис на gate
        val fresh = FakeQueue()
        engine.gate = null
        val restarted = feeder.start(WaveSeed.MyWave, WaveSettings())
        fresh.append(restarted)
        queue.items.clear()
        engine.gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        advanceUntilIdle()
        assertTrue(queue.items.isEmpty())              // старый запрос ничего не добавил
    }

    @Test fun `stop cancels pending work and stops the engine once`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.gate = CompletableDeferred()
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); advanceUntilIdle()
        feeder.stop(); feeder.stop()
        advanceUntilIdle()
        assertEquals(1, engine.stops)
        assertFalse(feeder.active)
        assertEquals(1, queue.items.size)
        feeder.refill(); advanceUntilIdle()
        assertEquals(1, engine.nextCalls.size)
    }

    @Test fun `engine errors are reported and do not crash`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.failNext = IllegalStateException("нет сети")
        val errors = ArrayList<Throwable>()
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue, onError = { errors += it })
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); advanceUntilIdle()
        assertEquals(1, errors.size)
        assertEquals(0, queue.ahead())
        // следующий refill пробует снова
        engine.failNext = null
        feeder.refill(); advanceUntilIdle()
        assertEquals(2, queue.ahead())
    }

    @Test fun `ensureNext fetches one track when nothing is ahead`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.failNext = IllegalStateException("x")
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        feeder.refill(); advanceUntilIdle()
        assertEquals(0, queue.ahead())
        engine.failNext = null
        assertTrue(feeder.ensureNext())
        assertEquals(1, queue.ahead())
        assertTrue(feeder.ensureNext())   // уже есть следующий — запроса нет
    }

    @Test fun `ensureNext is false when the engine cannot deliver`() = runTest {
        val engine = FakeEngine(listOf(t(0)))
        engine.failNext = IllegalStateException("x")
        val queue = FakeQueue()
        val feeder = WaveFeeder(engine, this, queue)
        queue.append(feeder.start(WaveSeed.MyWave, WaveSettings()))
        assertFalse(feeder.ensureNext())
    }

    @Test fun `after process restart an empty next answer restarts the engine session once`() = runTest {
        val engine = FakeEngine(listOf(t(10), t(11), t(12)))
        engine.emptyNextTimes = 1
        val queue = FakeQueue(listOf(t(0)))
        val feeder = WaveFeeder(engine, this, queue)
        feeder.resume(WaveSeed.MyWave, WaveSettings())
        feeder.refill(); advanceUntilIdle()
        assertEquals(1, engine.startCalls)
        assertEquals(2, queue.ahead())
        assertEquals(listOf(t(10), t(11)), queue.items.drop(1))
    }

    @Test fun `start with empty result fails`() = runTest {
        val feeder = WaveFeeder(FakeEngine(emptyList()), this, FakeQueue())
        try {
            feeder.start(WaveSeed.MyWave, WaveSettings())
            throw AssertionError("expected failure")
        } catch (e: IllegalArgumentException) {
            assertFalse(feeder.active)
        }
    }
}
