package com.volna.music.player

import com.volna.music.domain.RepeatMode
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import com.volna.music.player.source.QualityPins
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersistAndPinsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }

    private fun snap(id: String) = QueueSnapshot.of(listOf(Track(id, id)), 0, 0, false, RepeatMode.OFF, null, null)

    @Test fun `stale persist version never overwrites newer one`() = runTest {
        val store = QueueSnapshotStore(tmp.root.resolve("q.json"), json)
        store.saveOrdered(2, snap("new"))
        store.saveOrdered(1, snap("old"))
        assertEquals("new", store.load()!!.toTracks().single().videoId)
    }

    @Test fun `pinned quality survives network change within a track`() {
        var now = 0L
        var wifi = true
        val pins = QualityPins(maxSize = 2, ttlMs = 1000, clock = { now })
        val pick = { if (wifi) AudioQuality.HIGH else AudioQuality.LOW }
        assertEquals(AudioQuality.HIGH, pins.get("a", pick))
        wifi = false
        assertEquals(AudioQuality.HIGH, pins.get("a", pick))
        assertEquals(AudioQuality.LOW, pins.get("b", pick))
        pins.get("c", pick) // вытесняет самый старый (a)
        assertEquals(AudioQuality.LOW, pins.get("a", pick))
        pins.release("b"); wifi = true
        assertEquals(AudioQuality.HIGH, pins.get("b", pick))
        now += 2000 // TTL
        wifi = false
        assertEquals(AudioQuality.LOW, pins.get("b", pick))
    }
}
