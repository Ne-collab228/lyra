package com.volna.music.wave

import com.volna.music.domain.model.*
import com.volna.music.domain.*
import com.volna.music.wave.core.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test

/** «Мой ли это стиль» по согласию радио между собой ([StyleIndex]) и список последних треков в диагностике. */
@OptIn(ExperimentalCoroutinesApi::class)
class StyleIndexTest {
    private fun m(id: String, artist: String) = TrackMeta(Track(id, id, listOf(ArtistRef(artist, artist))), artist, artist, null, id, null, emptyList(), isRemix = false, isLive = false, fetchedAt = 0)
    private fun likes(vararg l: Pair<String, String>) = l.associate { it.first to setOf(it.second) }

    /** Вкус A: лайки a0..a5 (артисты A0..A5), радио каждого — остальные лайки + общие треки + чужое; лайк z — из другого мира. */
    private fun index(): StyleIndex {
        val ix = StyleIndex(RadioConfig())
        for (i in 0..3) {
            val own = (0..5).filter { it != i }.map { m("a$it", "A$it") } + (0..7).map { m("common$it", "C$it") } + (0..4).map { m("odd$i-$it", "ODD$i-$it") }
            ix.put("lik:a$i", m("a$i", "A$i"), own)
        }
        ix.put("lik:z", m("z", "Z"), (0..17).map { m("far$it", "F$it") } + m("common0", "C0"))
        return ix
    }
    private val taste = likes(*(0..5).map { "a$it" to "A$it" }.toTypedArray(), "z" to "Z")

    @Test fun radioOfAStrayLikeIsNotCore() {
        val s = index().snapshot(taste)
        assertTrue(s.informative)
        assertEquals(1.0, s.core("lik:a0")!!, 0.01)
        assertEquals(0.0, s.core("lik:z")!!, 0.01)
        assertTrue("сид выбирают по core", s.likeCore("a1", setOf("A1"))!! > s.likeCore("z", setOf("Z"))!!)
    }

    @Test fun trackNeedsOtherRadiosOfTheTaste() {
        val s = index().snapshot(taste)
        fun ok(id: String, artist: String, key: String) = s.evidence(m(id, artist), key) >= s.required(key)
        assertTrue("есть в других радио вкуса", ok("common3", "C3", "lik:a0"))
        assertTrue("другой трек того же артиста", ok("new", "C3", "lik:a0"))
        assertFalse("только в этом радио", ok("odd0-1", "ODD0-1", "lik:a0"))
        assertFalse("трек из радио случайного лайка", ok("far3", "F3", "lik:z"))
    }

    @Test fun radioOfADislikedTrackIsNoEvidence() {
        val ix = index()
        val before = ix.snapshot(taste).evidence(m("common3", "C3"), "lik:a0")
        ix.forget("a1")
        assertTrue(ix.snapshot(taste).evidence(m("common3", "C3"), "lik:a0") < before)
    }

    /** Второй вкус, чьи радио узнают лишь пару лайков, — не «случайный лайк». */
    @Test fun aLooserSecondTasteIsStillATaste() {
        val ix = index()
        for (i in 0..3) ix.put("lik:b$i", m("b$i", "B$i"), (0..3).filter { it != i }.map { m("b$it", "B$it") } + (0..7).map { m("rock$it", "R$it") } + (0..9).map { m("oddb$i-$it", "OB$i-$it") })
        val s = ix.snapshot(taste + likes(*(0..3).map { "b$it" to "B$it" }.toTypedArray()))
        assertEquals(1.0, s.core("lik:b0")!!, 0.01)
        assertTrue(s.evidence(m("rock1", "R1"), "lik:b0") >= s.required("lik:b0"))
        assertTrue(s.core("lik:z")!! < 0.2)
    }

    @Test fun withoutAgreementNothingIsJudged() {
        val ix = StyleIndex(RadioConfig())
        for (i in 0..4) ix.put("lik:x$i", m("x$i", "X$i"), (0..19).map { m("t$i-$it", "T$i-$it") })
        assertFalse("лайки из разных миров — фильтровать не по чему", ix.snapshot(likes(*(0..4).map { "x$it" to "X$it" }.toTypedArray())).informative)
        assertFalse(StyleIndex(RadioConfig()).snapshot(emptyMap()).informative)
    }

    @Test fun fullIndexEvictsTheOldestFinishedRadioBeforeAnyLike() {
        val rc = RadioConfig(styleMaxLists = 5)
        val ix = StyleIndex(rc)
        // порядок вставки = от старых к новым: сначала лайки, потом дослушанное
        for (i in 0..2) ix.put("lik:l$i", m("l$i", "L$i"), (0..9).map { m("x$i-$it", "X$i-$it") })
        for (i in 0..4) ix.put("rec:r$i", m("r$i", "R$i"), (0..9).map { m("y$i-$it", "Y$i-$it") })
        val s = ix.snapshot(emptyMap())
        for (i in 0..2) assertNotNull("радио лайка l$i на месте", s.radiosWith(m("x$i-0", "X$i-0")).takeIf { it.first > 0 })
        assertEquals("старейшие радио дослушанного ушли", 0, s.radiosWith(m("y0-0", "Y0-0")).first)
        assertEquals(0, s.radiosWith(m("y2-0", "Y2-0")).first)
        assertEquals("новые остались", 1, s.radiosWith(m("y4-0", "Y4-0")).first)
    }

    @Test fun victimIsTheOldestRecentElseTheOldest() {
        assertEquals("rec:b", StyleIndex.evictionVictim(listOf("lik:a", "rec:b", "lik:c", "rec:d")))
        assertEquals("lik:a", StyleIndex.evictionVictim(listOf("lik:a", "lmx", "lik:c")))
    }

    @Test fun skipAtSixtyPercentIsLoggedAsSkipped() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(40)
        val t = rig.engine.next(1).first(); rig.started(t)
        rig.skipped(t, (t.durationMs ?: 200_000) * 6 / 10)
        assertEquals(WaveServedOutcome.SKIPPED, rig.diag.snapshot.value.served.last().outcome)
    }


    @Test fun storedRadiosLoadOldestFirstAndTruncated() = kotlinx.coroutines.test.runTest {
        val st = com.volna.music.wave.store.InMemoryWaveStore()
        st.saveRadioEdges(mapOf("lik:b" to (0..99).map { "t$it" }), 200)
        st.saveRadioEdges(mapOf("rec:a" to listOf("u1", "u2")), 100)
        st.saveRadioEdges(mapOf("lik:c" to listOf("v1")), 50)
        val got = st.loadRadioLists(60, 60)
        assertEquals(listOf("rec:a", "lik:b"), got.map { it.first })
        assertEquals(60, got[1].second.size)
    }

    @Test fun frequentlyCompletedIsOrderedByCompletionsThenRecency() {
        val cfg = WaveConfig()
        fun profile(order: List<String>) = WaveProfile(cfg).also { p ->
            val data = mapOf("b" to (2 to 100L), "a" to (2 to 100L), "many" to (5 to 1L), "recent" to (2 to 900L), "once" to (1 to 999L))
            for (id in order) data.getValue(id).let { (c, at) -> p.updateTrack(id, id) { it.copy(plays = c, completions = c, lastPlayedAt = at) } }
        }
        val expected = listOf("many", "recent", "a", "b")
        assertEquals(expected, profile(listOf("a", "b", "many", "recent", "once")).frequentlyCompleted(2))
        assertEquals(expected, profile(listOf("recent", "once", "b", "many", "a")).frequentlyCompleted(2))
    }

    @Test fun lastTracksAreShownWithTheSeedTitleAndTheOutcome() = rigTest(likedIds = { likesIn(it, "rock", "jazz") }) { rig ->
        rig.engine.importFromAccount()
        rig.engine.start(WaveSeed.MyWave, WaveSettings())
        rig.play(40)
        val a = rig.engine.next(1).first(); rig.started(a)
        fun last() = rig.diag.snapshot.value.served.last()
        assertEquals(WaveServedOutcome.PLAYING, last().outcome)
        rig.liked(a); rig.completed(a)
        assertEquals("лайк не перетирается дослушиванием", WaveServedOutcome.LIKED, last().outcome)
        val b = rig.engine.next(1).first(); rig.started(b); rig.skipped(b, 2_000)
        assertEquals(WaveServedOutcome.SKIPPED, last().outcome)
        assertEquals(b.title, last().title)

        val served = rig.diag.snapshot.value.served
        assertEquals(WaveDiagnostics.MAX_SERVED, served.size)
        val titles = rig.catalog.tracks.map { it.track.title }.toSet()
        val fromSeed = served.filter { it.from.startsWith("лайк:") || it.from.startsWith("дослуш.:") }
        assertTrue(fromSeed.isNotEmpty())
        assertTrue("вместо id — название сида: ${fromSeed.map { it.from }}", fromSeed.all { it.from.substringAfter(": ").trim() in titles })
        assertTrue(served.filter { !it.liked }.any { it.radios > 0 })
        assertTrue(b.title in rig.diag.snapshot.value.reportText())
    }
}
