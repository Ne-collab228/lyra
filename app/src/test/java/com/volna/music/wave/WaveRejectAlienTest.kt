package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.random.Random

/**
 * Жалоба с телефона: «кучу дизлайков ставлю, а волна всё дальше от Montagem (бразильский фонк)», однажды — Last Christmas.
 * Пользователь слушает один стиль X; в чарты/«Главную» подложены популярные чужие хиты; всё чужое, что волна предложит,
 * он дизлайкает (или рано пропускает). Правильная реакция: отказ от ЧУЖОГО — «не туда», а не «вкус сменился»:
 * доля X высокая и не падает, разведка («профиль не работает») не включается, профиль X не забывается.
 * (Идея теста — заготовка Opus из ветки wip/wave-reject-alien.)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveRejectAlienTest {
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)

    class Run(val genres: List<String>, val rejections: Int, val explores: Int, val xAffinity: Double, val xAffinityBefore: Double, val trace: String)

    private fun run(seed: Int, genre: String, n: Int, likes: Int, mode: String, bySeed: Boolean): Run {
        var result: Run? = null
        runTest {
            val liked = catalog.tracks.filter { it.artist.genre == genre }.shuffled(Random(seed)).take(likes).map { it.track.videoId }
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed, likedIds = liked)
            rig.music.extraChartTracks = catalog.tracks.filter { it.artist.genre != genre }.sortedByDescending { it.pop }.take(12).map { it.track }
            if (likes > 0) { rig.engine.importFromAccount(); rig.settle() }
            val xArtist = catalog.byId.getValue(liked.firstOrNull() ?: catalog.tracks.first { it.artist.genre == genre }.track.videoId).artist.id
            val xAffBefore = rig.engine.profile.artistAffinity(xArtist, 0, rig.clockMs[0])
            val seedTrack = catalog.tracks.filter { it.artist.genre == genre && it.track.videoId !in liked }.shuffled(Random(seed + 5)).first().track
            val out = ArrayList<Track>(rig.engine.start(if (bySeed) WaveSeed.ByTrack(seedTrack) else WaveSeed.MyWave, WaveSettings()))
            val rnd = Random(seed + 4242)
            var rejections = 0
            val trace = StringBuilder()
            var i = 0
            while (i < n) {
                val t = if (i < out.size) out[i] else rig.engine.next(1).firstOrNull() ?: break
                if (i >= out.size) out += t
                val g = catalog.byId.getValue(t.videoId).artist.genre
                val key = rig.engine.sequenceForTest().lastOrNull { it.videoId == t.videoId }?.seedKey
                rig.started(t)
                if (g == genre) {
                    rig.completed(t)
                    if (rnd.nextDouble() < 0.2) rig.liked(t)
                } else {
                    rejections++
                    if (mode == "dislike") rig.disliked(t) else rig.skipped(t, 2_500L + rnd.nextInt(2_500))
                }
                trace.append(if (g == genre) "X" else "-").append('[').append(key?.substringBefore(':')).append("] ")
                i++
            }
            val s = rig.engine.sessionForTest!!
            result = Run(out.take(n).map { catalog.byId.getValue(it.videoId).artist.genre }, rejections, s.exploreCount,
                rig.engine.profile.artistAffinity(xArtist, 0, rig.clockMs[0]), xAffBefore, trace.toString())
        }
        return result!!
    }

    private fun share(r: Run, genre: String, from: Int, to: Int): Double {
        val w = r.genres.subList(minOf(from, r.genres.size), minOf(to, r.genres.size))
        return if (w.isEmpty()) 0.0 else w.count { it == genre } / w.size.toDouble()
    }

    private fun f(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)

    private fun scenario(name: String, likes: Int, mode: String, bySeed: Boolean): List<Pair<Run, String>> {
        val cases = listOf(1 to "electronic", 2 to "hiphop", 3 to "rock", 4 to "jazz", 5 to "metal", 6 to "pop")
        val runs = cases.map { (seed, g) -> run(seed, g, 60, likes, mode, bySeed) to g }
        val sb = StringBuilder("REJECT $name\n")
        for ((r, g) in runs) sb.append("  $g: 1-20=${f(share(r, g, 0, 20))} 21-40=${f(share(r, g, 20, 40))} 41-60=${f(share(r, g, 40, 60))} " +
            "отказов=${r.rejections} разведка=${r.explores}\n    ${r.trace}\n")
        sb.append("  среднее: 1-20=${f(runs.map { share(it.first, it.second, 0, 20) }.average())} 21-40=${f(runs.map { share(it.first, it.second, 20, 40) }.average())} " +
            "41-60=${f(runs.map { share(it.first, it.second, 40, 60) }.average())}\n")
        println(sb); File("build").mkdirs(); File("build/wave-reject-$name.txt").writeText(sb.toString())
        return runs
    }

    private fun check(runs: List<Pair<Run, String>>, withProfile: Boolean) {
        val early = runs.map { (r, g) -> share(r, g, 0, 20) }
        val late = runs.map { (r, g) -> share(r, g, 20, 40) }
        val later = runs.map { (r, g) -> share(r, g, 40, 60) }
        assertTrue("доля X в 1–20 ≥ 70% в среднем: ${early.map(::f)}", early.average() >= 0.70)
        assertTrue("доля X в 21–40 ≥ 75% в среднем: ${late.map(::f)}", late.average() >= 0.75)
        assertTrue("доля X в 41–60 ≥ 75% в среднем: ${later.map(::f)}", later.average() >= 0.75)
        assertTrue("ни в одном прогоне X не уходит ниже 50% в 21–60: ${runs.map { (r, g) -> f(share(r, g, 20, 60)) }}", runs.all { (r, g) -> share(r, g, 20, 60) >= 0.50 })
        // отказ от чужого — не «профиль не работает»: разведка (чарты без фильтра близости) не включается
        assertTrue("разведка включилась на отказах от чужого: ${runs.map { it.first.explores }}", runs.all { it.first.explores == 0 })
        if (withProfile) assertTrue("профиль X не забыт", runs.all { it.first.xAffinity >= it.first.xAffinityBefore - 0.05 })
    }

    @Test fun dislikingAlienTracksKeepsTheWaveOnTheUsersStyle() = check(scenario("dislike-likes", likes = 120, mode = "dislike", bySeed = false), true)

    @Test fun earlySkipsOfAlienTracksKeepTheWaveOnTheUsersStyle() = check(scenario("skip-likes", likes = 120, mode = "skip", bySeed = false), true)

    @Test fun trackWaveWithoutProfileStaysOnStyleAfterDislikes() = check(scenario("dislike-seed", likes = 0, mode = "dislike", bySeed = true), false)
}
