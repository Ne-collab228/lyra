package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.random.Random

/**
 * Баг с телефона: залогинен, импортированы сотни лайков, «Моя волна» (по умолчанию) первые 15–17 треков играла только из лайков.
 * Профиль: 300 импортированных лайков (из любимых жанров синтетического пользователя), истории в приложении нет, каталог 80 артистов × 20 треков.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveLikedStartTest {
    private val catalog = Catalog(perGenre = 10, tracksPerArtist = 20)

    class Run(val tracks: List<Track>, val likedIds: Set<String>, val likedArtists: Set<String>, val catalog: Catalog) {
        fun likedShare(from: Int, to: Int) = tracks.subList(from, minOf(to, tracks.size)).count { it.videoId in likedIds } / (minOf(to, tracks.size) - from).toDouble()
        /** Артист-новичок: трек не из лайков и артист не из артистов лайков (строже, чем «новый трек»). */
        fun newArtistShare(from: Int, to: Int) = tracks.subList(from, minOf(to, tracks.size)).count { it.videoId !in likedIds && catalog.byId.getValue(it.videoId).artist.id !in likedArtists } / (minOf(to, tracks.size) - from).toDouble()
        fun notLikedShare(from: Int, to: Int) = 1.0 - likedShare(from, to)
    }

    /** 300 лайков: любимые жанры/артисты пользователя, выбор детерминирован. */
    private fun profile(seed: Int): Pair<SyntheticUser, List<String>> {
        val r = Random(seed * 31)
        val lg = catalog.genres.shuffled(r).take(2).toSet()
        val fav = catalog.artists.filter { it.genre in lg }.shuffled(r).take(3).map { it.id }.toSet()
        val user = SyntheticUser(catalog, seed * 10, lg, fav, null)
        val liked = catalog.tracks.filter { user.p(it) > 0.45 }.shuffled(Random(seed)).take(300).map { it.track.videoId }
        return user to liked
    }

    /**
     * Играет [n] треков волны «по умолчанию»; [bored] — пользователь быстро пропускает лайкнутые (3–6 с), остальные оценивает как обычно.
     * [react] определяет реакцию на нелайкнутые: по приязни (p) синтетического пользователя.
     */
    private fun run(seed: Int, n: Int, bored: Boolean, configure: (Rig) -> Unit = {}): Run {
        val (user, likedIds) = profile(seed)
        val liked = likedIds.toSet()
        var result: Run? = null
        runTest {
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed, likedIds = likedIds)
            configure(rig)
            rig.engine.importFromAccount(); rig.settle()
            val first = rig.engine.start(WaveSeed.MyWave, WaveSettings())
            val out = ArrayList<Track>(first)
            val rnd = Random(seed + 777)
            var i = 0
            while (i < n) {
                val t = if (i < out.size) out[i] else rig.engine.next(1).firstOrNull() ?: break
                if (i >= out.size) out += t
                if (bored && t.videoId in liked) { rig.started(t); rig.skipped(t, 3_000L + rnd.nextInt(3_000)) } else user.react(rig, t)
                i++
            }
            result = Run(out.take(n), liked, likedIds.map { catalog.byId.getValue(it).artist.id }.toSet(), catalog)
        }
        return result!!
    }

    private val seeds = listOf(1, 2, 3, 4, 5, 6)
    private fun f(x: Double) = String.format(Locale.US, "%.0f%%", x * 100)

    @Test fun firstFiftyTracksAreNotJustLikes() {
        val runs = seeds.map { run(it, 50, bored = false) }
        val liked = runs.map { it.likedShare(0, 50) }
        val newArt = runs.map { it.newArtistShare(0, 50) }
        val notLiked = runs.map { it.notLikedShare(0, 50) }
        val first10 = runs.map { it.likedShare(0, 10) }
        report("natural", runs)
        assertTrue("доля лайков в первых 50 ≤ 30%: ${liked.map(::f)}", liked.all { it <= 0.30 + 1e-9 })
        assertTrue("лайков в первых 10 ≤ 3: ${first10.map(::f)}", first10.all { it <= 0.30 + 1e-9 })
        assertTrue("не из лайков ≥ 70%: ${notLiked.map(::f)}", notLiked.all { it >= 0.70 - 1e-9 })
        // «новое для пользователя» = трек, которого нет в его лайках; артист-новичок (вне артистов лайков) — отдельная метрика (в отчёт):
        // лимит «новых артистов ≤30% в окне» движка действует независимо, а лайки пользователя покрывают почти все артисты его жанров
        assertTrue("новых (не из лайков) в среднем ≥ 40% — а должно быть ≥ 70%: ${notLiked.map(::f)}", notLiked.average() >= 0.70)
        // старт: не подряд одни лайки
        for (r in runs) assertTrue("в первых 5 не больше 2 лайкнутых", r.tracks.take(5).count { it.videoId in r.likedIds } <= 2)
    }

    @Test fun earlySkipsOfLikedTracksQuicklyReduceTheirShare() {
        val runs = seeds.map { run(it, 50, bored = true) }
        report("bored", runs)
        val head = runs.map { it.likedShare(0, 15) }
        val tail = runs.map { it.likedShare(15, 50) }
        assertTrue("после ранних пропусков лайков ≤ 15% в 16–50: ${tail.map(::f)}", tail.all { it <= 0.15 + 1e-9 })
        assertTrue("за первые 15 доля лайков ≤ 30%: ${head.map(::f)}", head.all { it <= 0.30 + 1e-9 })
        assertTrue("новых (не из лайков) ≥ 70%", runs.map { it.notLikedShare(0, 50) }.average() >= 0.70)
    }

    private fun report(name: String, runs: List<Run>) {
        val s = "LIKEDSTART $name liked(0-50)=${f(runs.map { it.likedShare(0, 50) }.average())} liked(0-10)=${f(runs.map { it.likedShare(0, 10) }.average())} " +
            "liked(10-20)=${f(runs.map { it.likedShare(10, 20) }.average())} liked(20-50)=${f(runs.map { it.likedShare(20, 50) }.average())} " +
            "notLiked=${f(runs.map { it.notLikedShare(0, 50) }.average())} newArtist=${f(runs.map { it.newArtistShare(0, 50) }.average())} " +
            "per-run liked=${runs.map { f(it.likedShare(0, 50)) }} firstLikedStreak=${runs.map { r -> r.tracks.takeWhile { it.videoId in r.likedIds }.size }}"
        println(s); File("build").mkdirs(); File("build/wave-liked-start-$name.txt").writeText(s)
    }
}
