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
 * «Любимое ставит любимое, а незнакомое — вообще не моё» (22.12). Радио с чужими треками моделируются по замеру живых радио
 * ([FakeMusicRepository.alienShare]); оценка на настоящем YouTube — [WaveStyleEvalTest]. Стиль здесь — скрытый жанр каталога,
 * движок его не видит.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaveStyleTest {
    /** Каталог побольше: в маленьком (80 артистов) любой чужой артист случайно попадает в несколько радио, чего на YouTube нет. */
    private val catalog = Catalog(perGenre = 40, tracksPerArtist = 10)

    private class Res(val tracks: List<Catalog.CTrack>, val liked: Set<String>, val radioAtStart: Int, val calls: Int, val trace: String) {
        val unfamiliar = tracks.filter { it.track.videoId !in liked }
        fun inStyle(g: Set<String>) = unfamiliar.count { it.artist.genre in g }.toDouble() / unfamiliar.size
    }

    /** Слушатель: своё дослушивает, чужое в половине случаев пропускает, в половине оно доигрывает фоном. */
    private fun listen(likes: List<String>, taste: Set<String>, seed: Int, mode: WaveCharacter = WaveCharacter.FAVORITE, n: Int = 60): Res {
        var res: Res? = null
        runTest {
            val rig = Rig(backgroundScope, testScheduler, catalog, seed = seed, likedIds = likes)
            rig.music.alienShare = { p -> listOf(0.35, 0.45, 0.55, 0.6)[p.coerceAtMost(3)] }
            rig.music.alienShareLikedMix = 0.55
            rig.engine.importFromAccount(); rig.settle()
            val base = rig.music.calls["radio"] ?: 0
            val out = ArrayList(rig.engine.start(WaveSeed.MyWave, WaveSettings(character = mode)))
            rig.settle()
            val atStart = (rig.music.calls["radio"] ?: 0) - base
            val rnd = Random(seed + 77)
            for (i in 0 until n) {
                val t = if (i < out.size) out[i] else rig.engine.next(1).firstOrNull()?.also { out += it } ?: break
                rig.started(t)
                if (catalog.byId.getValue(t.videoId).artist.genre in taste || rnd.nextDouble() < 0.5) rig.completed(t) else rig.skipped(t, 4_000)
            }
            assertEquals("волна не должна останавливаться", n, out.take(n).size)
            val trace = rig.engine.sequenceForTest().joinToString(" ") { (if (it.videoId in likes) "L" else if (catalog.byId.getValue(it.videoId).artist.genre in taste) "+" else "-") + "[${it.seedKey?.substringBefore(':')}${it.level}]" }
            res = Res(out.take(n).map { catalog.byId.getValue(it.videoId) }, likes.toSet(), atStart, rig.music.calls.values.sum(), trace)
        }
        return res!!
    }

    private fun likes(seed: Int, main: Map<String, Int>, strays: Int): List<String> {
        val r = Random(seed)
        return (main.flatMap { (g, n) -> catalog.tracks.filter { it.artist.genre == g }.shuffled(r).take(n) } +
            catalog.tracks.filter { it.artist.genre !in main }.shuffled(r).take(strays)).shuffled(r).map { it.track.videoId }
    }

    private fun report(name: String, runs: List<Res>, taste: Set<String>): Double {
        val avg = runs.map { it.inStyle(taste) }.average()
        val s = "СТИЛЬ $name: незнакомые в стиле %.0f%%, незнакомых %.0f%%, радио на старте %.1f, запросов %.0f\n".format(Locale.US, avg * 100,
            runs.map { it.unfamiliar.size.toDouble() / it.tracks.size }.average() * 100, runs.map { it.radioAtStart }.average(), runs.map { it.calls }.average()) + runs.joinToString("\n") { "    " + it.trace } + "\n"
        println(s); File("build").mkdirs(); File("build/wave-style-$name.txt").writeText(s)
        return avg
    }

    private val seeds = 1..6
    private fun unfamiliarShare(r: List<Res>) = r.map { it.unfamiliar.size.toDouble() / it.tracks.size }.average()

    @Test fun strayLikesDoNotPullTheFavoriteWaveAway() {
        val runs = seeds.map { listen(likes(it, mapOf("electronic" to 45), strays = 12), setOf("electronic"), it) }
        val x = report("one", runs, setOf("electronic"))
        assertTrue("незнакомые в стиле: $x", x >= 0.8)
        assertTrue("незнакомое остаётся: ${unfamiliarShare(runs)}", unfamiliarShare(runs) >= 0.35)
    }

    @Test fun twoTastesAreBothKept() {
        val taste = setOf("metal", "jazz")
        val runs = seeds.map { listen(likes(it, mapOf("metal" to 25, "jazz" to 25), strays = 5), taste, it, n = 80) }
        val x = report("two", runs, taste)
        assertTrue("незнакомые в стиле: $x", x >= 0.8)
        for (g in taste) {
            val share = runs.map { r -> r.unfamiliar.count { it.artist.genre == g }.toDouble() / r.unfamiliar.size }.average()
            assertTrue("$g не потерян: $share", share >= 0.2)
        }
    }

    @Test fun fewLikesStillGiveAWave() {
        val runs = seeds.map { listen(likes(it, mapOf("rock" to 4), strays = 0), setOf("rock"), it) }
        val x = report("few", runs, setOf("rock"))
        assertTrue("незнакомые в стиле: $x", x >= 0.75)
    }

    @Test fun discoverKeepsTheStyleToo() {
        val runs = seeds.map { listen(likes(it, mapOf("electronic" to 25, "hiphop" to 25), strays = 8), setOf("electronic", "hiphop"), it, WaveCharacter.DISCOVER) }
        val x = report("discover", runs, setOf("electronic", "hiphop"))
        assertTrue("незнакомые в стиле: $x", x >= 0.55)
        assertTrue("в «Незнакомом» нет лайков", runs.all { r -> r.unfamiliar.size == r.tracks.size })
    }
}
