package com.volna.music.data.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChainOrderTest {
    private val defaults = listOf("A", "B", "C", "D")
    private val now = 10_000_000L

    @Test fun noStatsKeepsDefaultOrder() {
        assertEquals(defaults, ChainOrder.order(defaults, emptyMap(), now))
    }

    @Test fun successfulClientMovesUp() {
        val st = mapOf("C" to ClientStats(ok = 5))
        assertEquals(listOf("C", "A", "B", "D"), ChainOrder.order(defaults, st, now))
    }

    @Test fun failingClientMovesDown() {
        val st = mapOf("A" to ClientStats(fail = 4, consecutiveFails = 1, lastFailAtMs = now))
        assertEquals(listOf("B", "C", "D", "A"), ChainOrder.order(defaults, st, now))
    }

    @Test fun recentStreakDemotesEvenWithGoodHistory() {
        val st = mapOf("A" to ClientStats(ok = 30, fail = 3, consecutiveFails = 3, lastFailAtMs = now - 1000))
        assertEquals("A", ChainOrder.order(defaults, st, now).last())
    }

    @Test fun demotionExpires() {
        val st = mapOf("A" to ClientStats(ok = 30, fail = 3, consecutiveFails = 3, lastFailAtMs = now - ChainOrder.DEMOTE_WINDOW_MS - 1))
        assertEquals("A", ChainOrder.order(defaults, st, now).first())
    }

    @Test fun recordUpdatesAndHalvesOldData() {
        var s = ClientStats()
        repeat(3) { s = s.record(false, 5) }
        assertEquals(3, s.consecutiveFails)
        s = s.record(true, 6)
        assertEquals(0, s.consecutiveFails)
        assertEquals(1, s.ok)
        repeat(60) { s = s.record(true, 7) }
        assert(s.ok + s.fail <= 41)
    }

    @Test fun healthPersistsAndReloads() {
        var saved: String? = null
        val p = object : ClientHealth.Persistence {
            override fun load() = saved
            override fun save(text: String) { saved = text }
        }
        val h = ClientHealth(p) { 123 }
        h.record("X", true); h.record("X", false)
        val h2 = ClientHealth(p) { 999 }
        assertEquals(1, h2.snapshot().getValue("X").ok)
        assertEquals(1, h2.snapshot().getValue("X").fail)
        h2.reset()
        assertNull(ClientHealth(p).snapshot()["X"])
    }
}
