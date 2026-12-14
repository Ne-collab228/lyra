package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.random.Random

/** Сессионная модель вкуса по стилю, доля лайкнутых и старт «Моей волны» при большом профиле лайков. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTasteUnitTest {
    @Test fun skipsLowerStyleAndLikesRaiseIt() {
        val t = SessionTaste()
        val rock = mapOf("genre:rock" to 1f, "mood:energetic" to 0.5f)
        val jazz = mapOf("genre:jazz" to 1f)
        t.learn(rock, "A", -1.0, 0.93); t.learn(rock, "B", -1.0, 0.93)
        assertTrue("рок после двух пропусков в минусе", t.tagScore(rock) < -1.5)
        assertEquals("джаз не затронут", 0.0, t.tagScore(jazz), 1e-9)
        t.learn(jazz, "C", 1.0, 0.93); t.learn(jazz, "C", 1.0, 0.93)
        assertTrue(t.tagScore(jazz) > 1.5)
    }

    @Test fun weightsAreCappedSoFewSkipsTurnTheSign() {
        val t = SessionTaste()
        val rock = mapOf("genre:rock" to 1f)
        repeat(40) { t.learn(rock, "A$it", 1.0, 0.99) }                // долгая череда дослушиваний
        assertTrue(t.tagScore(rock) <= 2.0 + 1e-9)
        repeat(3) { t.learn(rock, "B$it", -1.25, 0.93) }
        assertTrue("после 3 ранних пропусков стиль в минусе: ${t.tagScore(rock)}", t.tagScore(rock) < 0.0)
    }

    @Test fun inheritDecaysAndSerializationRoundTrips() {
        val a = SessionTaste()
        a.learn(mapOf("genre:rock" to 1f), "A", -2.0, 0.93)
        val b = SessionTaste(); b.inherit(a, 0.25)
        assertEquals(a.tagScore(mapOf("genre:rock" to 1f)) * 0.25, b.tagScore(mapOf("genre:rock" to 1f)), 1e-6)
        val c = SessionTaste(); c.load(a.serialize())
        assertEquals(a.tagScore(mapOf("genre:rock" to 1f)), c.tagScore(mapOf("genre:rock" to 1f)), 1e-2)
        assertEquals(a.artistWeights().keys, c.artistWeights().keys)
    }

    @Test fun artistSimComesFromSharedRadios() {
        val cfg = WaveConfig()
        val g = RadioGraph(cfg)
        val art = mapOf("s1" to "A", "x1" to "B", "x2" to "B", "x3" to "C", "y1" to "D", "s2" to "D", "y2" to "E")
        g.artistOf = { art[it] }
        g.put("s1", listOf("x1", "x2", "x3"), 0)    // A рядом с B и C
        g.put("s2", listOf("y1", "y2"), 0)          // D рядом с E
        assertTrue(g.artistSim("A", "B") > 0.5)
        assertEquals(0.0, g.artistSim("A", "E"), 1e-9)
        g.put("s1", listOf("y2"), 0)                // список обновлён: старые вклады вычтены
        assertEquals(0.0, g.artistSim("A", "B"), 1e-3)
    }
}
