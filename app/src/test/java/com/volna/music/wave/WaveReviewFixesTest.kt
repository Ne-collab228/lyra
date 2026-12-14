package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import com.volna.music.wave.store.InMemoryWaveStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Правки по ревью: сброс вкуса, устойчивость загрузки, сезонные ложные срабатывания, задержки старта/next, граф артистов. */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveReviewFixesTest {
    private val sep1 = "\u0001"; private val sep2 = "\u0002"

    @Test fun sessionTasteLoadDropsNonFiniteAndClamps() {
        val t = SessionTaste()
        t.load("t${sep1}genre:rock${sep1}NaN${sep2}t${sep1}genre:jazz${sep1}Infinity${sep2}t${sep1}genre:pop${sep1}1e9${sep2}a${sep1}X${sep1}-5.0")
        assertEquals(0.0, t.tagScore(mapOf("genre:rock" to 1f)), 1e-9)
        assertEquals(0.0, t.tagScore(mapOf("genre:jazz" to 1f)), 1e-9)
        assertTrue(t.tagScore(mapOf("genre:pop" to 1f)).isFinite())
        assertTrue(t.serialize().contains("a${sep1}X"))
        assertFalse(t.serialize().contains("rock"))
    }

    @Test fun seasonalDetectionHasNoFalsePositives() {
        assertFalse(TagHeuristics.isSeasonalText("Santa Monica"))
        assertFalse(TagHeuristics.isSeasonalText("Santa Lucia"))
        assertTrue(TagHeuristics.isSeasonalText("Santa Claus Is Coming to Town"))
        assertTrue(TagHeuristics.isSeasonalText("Last Christmas"))
        assertTrue(TagHeuristics.isSeasonalText("Jingle Bells"))
    }

    @Test fun artistGraphIsFastAndConsistentOnBigPool() {
        val cfg = WaveConfig()
        val g = RadioGraph(cfg)
        val n = 400
        g.artistOf = { id -> "art" + id.removePrefix("t").toInt() / 2 }
        val r = Random(5)
        for (i in 0 until 600) g.put("t$i", (0 until 30).map { "t" + r.nextInt(n * 2) }, 0L)
        val t0 = System.nanoTime()
        var s = 0.0
        for (a in 0 until n) for (b in 0 until n step 3) s += g.artistSim2("art$a", "art$b")
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("artistSim2 на ~400 артистах: $ms мс", ms < 5_000)
        assertEquals(g.artistSim2("art1", "art7"), g.artistSim2("art1", "art7"), 0.0)
        assertTrue(s.isFinite())
    }

    private fun failingNetwork(r: Rig) { r.music.failSources = setOf("radio", "artist", "related", "home", "moods", "browse", "playlist", "new", "album", "charts") }

    @Test fun resetProfileClearsTasteCarryAndStoredTaste() = runTest {
        val store = InMemoryWaveStore()
        val rig = Rig(backgroundScope, testScheduler, Catalog(perGenre = 6, tracksPerArtist = 10), store = store)
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        repeat(6) { val t = rig.engine.next(1).first(); rig.started(t); rig.skipped(t, 3_500) }
        rig.engine.stop(); rig.settle()
        assertNotNull("вкус сохранён", store.getKv(WaveEngineImpl.KV_TASTE))
        rig.engine.resetProfile(); rig.settle()
        assertNull("после сброса вкус стёрт", store.getKv(WaveEngineImpl.KV_TASTE))
        rig.engine.start(WaveSeed.MyWave, WaveSettings()); rig.settle()
        rig.engine.stop(); rig.settle()
        assertNull("пустой вкус не пишется заново", store.getKv(WaveEngineImpl.KV_TASTE))
    }

    @Test fun startWithSlowProviderRespectsOverallCeiling() = runTest {
        val cat = Catalog(perGenre = 6, tracksPerArtist = 10)
        val inner = FakeMusicRepository(cat, likedIds = cat.tracks.take(40).map { it.track.videoId })
        val slow = object : MusicRepository by inner {
            override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> { delay(60_000); return inner.radio(videoId, playlistId, continuation) }
            override suspend fun artist(id: String): Artist { delay(60_000); return inner.artist(id) }
            override suspend fun related(videoId: String): List<Section> { delay(60_000); return inner.related(videoId) }
            override suspend fun charts(): List<Section> { delay(60_000); return inner.charts() }
            override suspend fun newReleases(): List<Section> { delay(60_000); return inner.newReleases() }
            override suspend fun moodsAndGenres(): List<MoodCategory> { delay(60_000); return inner.moodsAndGenres() }
            override suspend fun browse(endpoint: BrowseEndpoint): List<Section> { delay(60_000); return inner.browse(endpoint) }
            override suspend fun home(continuation: String?): Page<Section> { delay(60_000); return inner.home(continuation) }
        }
        val cfg = debugConfig()
        val engine = WaveEngineImpl(slow, FakeDownloads(), FakeNetwork(true), PlaybackEventBusImpl(), InMemoryWaveStore(), cfg, backgroundScope, { 1_800_000_000_000L + testScheduler.currentTime }, Random(1), cpuContext = kotlin.coroutines.EmptyCoroutineContext)
        engine.importFromAccount(); testScheduler.runCurrent()
        val t0 = testScheduler.currentTime
        val out = engine.start(WaveSeed.MyWave, WaveSettings())
        val el = testScheduler.currentTime - t0
        assertTrue("волна стартовала с тем, что есть (включая лайкнутые)", out.isNotEmpty())
        assertTrue("старт уложился в потолок: $el мс", el <= cfg.startMaxWaitMs + 1_000)
    }

    @Test fun manyLikesAndDeadNetworkDoNotBlockNext() = runTest {
        val cat = Catalog(perGenre = 8, tracksPerArtist = 15)
        val liked = cat.tracks.take(250).map { it.track.videoId }
        val rig = Rig(backgroundScope, testScheduler, cat, likedIds = liked)
        rig.engine.importFromAccount(); rig.settle()
        failingNetwork(rig)
        val first = rig.engine.start(WaveSeed.MyWave, WaveSettings()); rig.settle()
        assertTrue(first.isNotEmpty())
        val t0 = testScheduler.currentTime
        var got = 0
        repeat(12) { if (rig.engine.next(1).isNotEmpty()) got++ }
        assertTrue("next отдаёт треки: $got", got >= 10)
        assertEquals("next не ждёт сеть (виртуальное время не идёт)", 0L, testScheduler.currentTime - t0)
    }
}
