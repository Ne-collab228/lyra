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
 * Жалоба с телефона (0.2.2/0.2.3): «кучу дизлайков ставлю, и всё равно далеко от Montagem ушла». Пользователь слушает один стиль
 * (бразильский фонк; в симуляции — жанр X), волна подсовывает чужое, он дизлайкает/рано пропускает чужое. Правильная реакция —
 * отказ от ЧУЖОГО усиливает контекст (ближе к тому, что дослушано/лайкнуто), а не считается «сменой вкуса»: доля X растёт,
 * профиль X не забывается.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveRejectAlienTest {
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)

    class Run(val genres: List<String>, val rejections: Int, val firstRejectAt: Int, val driftDetections: Int, val xAffinity: Double, val xAffinityBefore: Double, val trace: String)

    /**
     * [likes] — сколько импортированных лайков в жанре X (0 — профиль пуст, волна по треку X); [mode] — реакция на чужое:
     * "dislike" — дизлайк (на телефоне это тихий переход без события Skipped) первых [maxDislikes] чужих, дальше ранний пропуск;
     * "skip" — только ранние пропуски. X пользователь дослушивает (иногда лайкает).
     * Чужое в начале навязывается: в чарты/«Главную» подложены популярные треки чужих жанров (как Last Christmas после Montagem).
     */
    private fun run(seed: Int, genre: String, n: Int, likes: Int, mode: String, maxDislikes: Int = 10, bySeed: Boolean = false): Run {
        var result: Run? = null
        runTest {
            val liked = catalog.tracks.filter { it.artist.genre == genre }.shuffled(Random(seed)).take(likes).map { it.track.videoId }
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed, likedIds = liked)
            rig.music.homeWorks = true
            rig.music.extraChartTracks = catalog.tracks.filter { it.artist.genre != genre }.sortedByDescending { it.pop }.take(12).map { it.track }
            if (likes > 0) { rig.engine.importFromAccount(); rig.settle() }
            val xAffBefore = rig.engine.profile.tagAffinity("genre:$genre", 0, rig.clockMs[0])
            val seedTrack = catalog.tracks.filter { it.artist.genre == genre && it.track.videoId !in liked }.shuffled(Random(seed + 5)).first().track
            val out = ArrayList<Track>(rig.engine.start(if (bySeed) WaveSeed.ByTrack(seedTrack) else WaveSeed.MyWave, WaveSettings()))
            val rnd = Random(seed + 4242)
            var rejections = 0; var firstReject = -1
            val trace = StringBuilder()
            var i = 0
            while (i < n) {
                val t = if (i < out.size) out[i] else rig.engine.next(1).firstOrNull() ?: break
                if (i >= out.size) out += t
                val g = catalog.byId.getValue(t.videoId).artist.genre
                val item = rig.engine.sequenceForTest().lastOrNull { it.videoId == t.videoId }
                rig.started(t)
                if (g == genre) {
                    rig.completed(t)
                    if (rnd.nextDouble() < 0.2) rig.liked(t)
                } else {
                    if (firstReject < 0) firstReject = i
                    rejections++
                    if (mode == "dislike" && rejections <= maxDislikes) rig.disliked(t) else rig.skipped(t, 2_500L + rnd.nextInt(2_500))
                }
                trace.append(if (g == genre) "X" else "-")
                if (item != null) trace.append("[${item.cls?.name?.take(3)}/${item.source?.name}/L${item.level}]")
                trace.append(' ')
                i++
            }
            val s = rig.engine.sessionForTest!!
            result = Run(
                out.take(n).map { catalog.byId.getValue(it.videoId).artist.genre }, rejections, firstReject, s.driftDetections,
                rig.engine.profile.tagAffinity("genre:$genre", 0, rig.clockMs[0]), xAffBefore, trace.toString(),
            )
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
        val runs = cases.map { (seed, g) -> run(seed, g, 60, likes, mode, bySeed = bySeed) to g }
        val sb = StringBuilder("REJECT $name\n")
        for ((r, g) in runs) sb.append("  $g: 1-20=${f(share(r, g, 0, 20))} 21-40=${f(share(r, g, 20, 40))} 41-60=${f(share(r, g, 40, 60))} " +
            "rejections=${r.rejections} drift=${r.driftDetections} affX ${"%.2f".format(Locale.US, r.xAffinityBefore)}→${"%.2f".format(Locale.US, r.xAffinity)}\n    ${r.trace}\n")
        sb.append("  mean: 1-20=${f(runs.map { share(it.first, it.second, 0, 20) }.average())} 21-40=${f(runs.map { share(it.first, it.second, 20, 40) }.average())} " +
            "41-60=${f(runs.map { share(it.first, it.second, 40, 60) }.average())}\n")
        println(sb); File("build").mkdirs(); File("build/wave-reject-$name.txt").writeText(sb.toString())
        return runs
    }

    private fun check(runs: List<Pair<Run, String>>) {
        val late = runs.map { (r, g) -> share(r, g, 20, 40) }
        val later = runs.map { (r, g) -> share(r, g, 40, 60) }
        // после 5–10 отказов от чужого доля своего стиля высокая и не падает
        assertTrue("доля X в 21–40 ≥ 60% в среднем: ${late.map(::f)}", late.average() >= 0.60)
        assertTrue("доля X в 41–60 ≥ 60% в среднем: ${later.map(::f)}", later.average() >= 0.60)
        assertTrue("ни в одном прогоне X не уходит ниже 40% в 21–60: ${runs.map { (r, g) -> f(share(r, g, 20, 60)) }}", runs.all { (r, g) -> share(r, g, 20, 60) >= 0.40 })
        // отказ от чужого — не «смена вкуса»
        assertTrue("детектор смены вкуса сработал на отказах от чужого: ${runs.map { it.first.driftDetections }}", runs.all { it.first.driftDetections == 0 })
    }

    @Test fun dislikingAlienTracksKeepsTheWaveOnTheUsersStyle() = check(scenario("dislike-likes", likes = 120, mode = "dislike", bySeed = false))

    @Test fun earlySkipsOfAlienTracksKeepTheWaveOnTheUsersStyle() = check(scenario("skip-likes", likes = 120, mode = "skip", bySeed = false))

    @Test fun trackWaveWithoutProfileStaysOnStyleAfterDislikes() = check(scenario("dislike-seed", likes = 0, mode = "dislike", bySeed = true))
}
