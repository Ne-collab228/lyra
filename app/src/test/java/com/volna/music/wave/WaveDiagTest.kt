package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.core.Outcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.random.Random

/**
 * Диагностика симуляции (не приёмка): запускается только с WAVE_DIAG=1. Печатает окна по ожидаемой (по «приязни»)
 * и фактической доле попаданий, доли и попадания по классам слотов, уровни ослабления, «новые» в окне, дрейф.
 * WAVE_DIAG_RUNS — прогонов на пользователя, WAVE_DIAG_OFF — сдвиг зёрен реакций/движка, WAVE_DIAG_TASTES — сдвиг вкусов.
 */
class WaveDiagTest {
    private val env = System.getenv()
    private val on = env["WAVE_DIAG"] != null
    private val runs = env["WAVE_DIAG_RUNS"]?.toInt() ?: 6
    private val off = env["WAVE_DIAG_OFF"]?.toInt() ?: 0
    private val tOff = env["WAVE_DIAG_TASTES"]?.toInt() ?: 0
    private val catSize = env["WAVE_DIAG_PERGENRE"]?.toInt() ?: 5
    private val tracksPer = env["WAVE_DIAG_TRACKS"]?.toInt() ?: 0
    private val doDrift = env["WAVE_DIAG_NODRIFT"] == null
    private val trace = env["WAVE_DIAG_TRACE"] != null
    private val doGrowth = env["WAVE_DIAG_NOGROWTH"] == null

    private class Row(val hit: Boolean, val p: Double, val cls: String, val isNew: Boolean, val level: Int, val artist: String,
        val g: Int = 0, val det: Int = 0, val rep: Boolean = false, val vid: String = "", val good3: Int = 0, val poolGood: Int = 0, val catGood: Int = 0, val nElig: Int = 0, val nGood: Int = 0, val maxP: Double = 0.0, val top1P: Double = 0.0, val top5P: Double = 0.0)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun sim(user: SyntheticUser, n: Int, driftAt: Int? = null, driftTo: Set<String> = emptySet()): List<Row> {
        val out = ArrayList<Row>()
        val oldG = user.likedGenres
        runTest {
            val rig = Rig(backgroundScope, testScheduler, user.catalog, seed = user.seed)
            rig.engine.start(WaveSeed.MyWave, WaveSettings())
            repeat(n) { i ->
                if (driftAt != null && i == driftAt) user.likedGenres = driftTo
                val el = rig.engine.eligibleForTest(0).map { user.p(user.catalog.byId.getValue(it.first.videoId)) to it.second }
                val bySc = el.sortedByDescending { it.second }
                val playedIds = out.map { it.vid }.toHashSet()
                val good3 = rig.engine.eligibleForTest(3).count { user.p(user.catalog.byId.getValue(it.first.videoId)) > 0.45 }
                val poolGood = rig.engine.poolForTest().count { it.videoId !in playedIds && user.p(user.catalog.byId.getValue(it.videoId)) > 0.45 }
                val catGood = user.catalog.tracks.count { it.track.videoId !in playedIds && user.p(it) > 0.45 }
                val t = rig.engine.next(1).firstOrNull() ?: return@repeat
                if (trace && driftAt != null && i in (driftAt + 5)..(driftAt + 30)) {
                    val b = rig.engine.breakdownForTest(t.videoId)
                    val top = el.sortedByDescending { it.second }.take(3)
                    if (b != null) println("B${user.seed} $i ${user.catalog.byId.getValue(t.videoId).artist.genre}${if (user.catalog.byId.getValue(t.videoId).artist.genre in user.likedGenres) "*" else " "} tot=%.2f art=%.2f trk=%.2f tag=%.2f sess=%.2f src=%.2f nov=%.2f nb=%.2f graph=%.2f sart=%.2f pen=%.2f | top3 p=%s".format(
                        b.total, b.artist, b.track, b.tag, b.session, b.source, b.novelty, b.neighbour, b.graph, b.sessionArtist, b.penalty, top.joinToString(",") { "%.2f/%.2f".format(it.first, it.second) }))
                }
                val ct = user.catalog.byId.getValue(t.videoId)
                val p = user.p(ct)
                val r = user.react(rig, t)
                val si = rig.engine.sequenceForTest().last { it.videoId == t.videoId }
                if (si.level >= 2 && i >= 50 && rejectLog.size < 40) synchronized(rejectLog) { rejectLog += "i=$i " + rig.engine.rejectStatsForTest(1).entries.sortedByDescending { it.value }.joinToString(" ") { "${it.key}=${it.value}" } }
                if (trace && driftAt != null && i in (driftAt - 5)..(driftAt + 45)) {
                    val sc = el.firstOrNull { false }
                    println("T${user.seed} $i ${ct.artist.genre}${if (ct.artist.genre in user.likedGenres) "*" else " "} ${si.cls} ${si.source} ${si.seedKey} p=${"%.2f".format(p)} ${if (r.hit) "HIT" else "-"} lvl=${si.level} nGood=${el.count { it.first > 0.45 }} top1P=${"%.2f".format(bySc.firstOrNull()?.first ?: 0.0)}")
                }
                out += Row(r.hit, p, si.cls?.name ?: "-", si.isNew, si.level, ct.artist.id, if (ct.artist.genre in driftTo) 2 else if (ct.artist.genre in oldG) 1 else 0, rig.engine.sessionForTest?.driftDetections ?: 0, out.any { it.vid == t.videoId }, t.videoId, good3, poolGood, catGood, el.size, el.count { it.first > 0.45 },
                    el.maxOfOrNull { it.first } ?: 0.0, bySc.firstOrNull()?.first ?: 0.0, bySc.take(5).map { it.first }.average().takeIf { !it.isNaN() } ?: 0.0)
            }
        }
        return out
    }

    private val rejectLog = ArrayList<String>()
    private fun pct(x: Double) = String.format(Locale.US, "%.1f", x * 100)

    /** Жадный оракул (знает приязнь): лучший трек при зазоре 8, ≤3 в окне 30, альбом 15, без повторов (или возврат хитов через [ret]). */
    private fun oracle(user: SyntheticUser, n: Int, ret: Int?, rnd: Random): List<Double> {
        val c = user.catalog
        val seq = ArrayList<Catalog.CTrack>(); val out = ArrayList<Double>(); val hits = HashSet<String>()
        repeat(n) {
            val i = seq.size
            fun ok(t: Catalog.CTrack): Boolean {
                val lastArt = seq.indexOfLast { it.artist === t.artist }
                if (lastArt >= 0 && i - lastArt < 8) return false
                if (seq.takeLast(29).count { it.artist === t.artist } >= 3) return false
                val lastAlb = seq.indexOfLast { it.artist === t.artist && it.albumIdx == t.albumIdx }
                if (lastAlb >= 0 && i - lastAlb < 15) return false
                val lastT = seq.indexOfLast { it === t }
                if (lastT >= 0) { if (ret == null || t.track.videoId !in hits || i - lastT <= ret) return false }
                return true
            }
            val best = c.tracks.filter(::ok).maxByOrNull { user.p(it) } ?: return@repeat
            seq += best; val p = user.p(best); out += p
            if (rnd.nextDouble() < p) hits += best.track.videoId
        }
        return out
    }

    @Test fun diag() {
        if (!on) return
        val catalog = Catalog(perGenre = catSize, tracksPerArtist = tracksPer)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3) { r -> Thread(r).apply { isDaemon = true } }
        val tastes = (1..6).map { s0 ->
            val s = s0 + tOff
            val r = Random(s * 31)
            val lg = catalog.genres.shuffled(r).take(2).toSet()
            val fav = catalog.artists.filter { it.genre in lg }.shuffled(r).take(3).map { it.id }.toSet()
            Triple(s, lg, fav to (when (s % 3) { 0 -> true; 1 -> null; else -> false } as Boolean?))
        }
        val sb = StringBuilder()
        for ((s, lg, fr) in tastes) {
            val u = SyntheticUser(catalog, s * 10, lg, fr.first, fr.second)
            val ps = catalog.tracks.map { u.p(it) }
            val o1 = oracle(u, 140, null, Random(s)); val o2 = oracle(u, 140, 20, Random(s))
            sb.appendLine("taste $s: good(p>.45)=${ps.count { it > 0.45 }} mean=${pct(ps.filter { it > 0.45 }.average())} | oracle noRepeat windows " +
                (0 until 7).joinToString(" ") { b -> pct(o1.subList(b * 20, minOf(o1.size, b * 20 + 20)).average()) } + " | with returns " +
                (0 until 7).joinToString(" ") { b -> pct(o2.subList(b * 20, b * 20 + 20).average()) })
        }
        if (doGrowth) {
            val res = (0 until tastes.size * runs).map { k ->
                pool.submit<List<Row>> {
                    val (s, lg, fr) = tastes[k / runs]; val run = k % runs + off
                    sim(SyntheticUser(catalog, s * 10 + run, lg, fr.first, fr.second), 100)
                }
            }.map { it.get() }
            sb.appendLine("GROWTH runs=${res.size} off=$off tastes=$tOff perGenre=$catSize")
            val hitW = (0 until 5).map { b -> res.map { r -> r.subList(b * 20, b * 20 + 20).count { it.hit } / 20.0 }.average() }
            val pW = (0 until 5).map { b -> res.map { r -> r.subList(b * 20, b * 20 + 20).sumOf { it.p } / 20.0 }.average() }
            sb.appendLine("hit  windows: " + hitW.joinToString(" ") { pct(it) } + "  late=" + pct(hitW.drop(2).average()) + " growth=" + pct(hitW[4] - hitW[0]))
            sb.appendLine("p    windows: " + pW.joinToString(" ") { pct(it) } + "  late=" + pct(pW.drop(2).average()) + " growth=" + pct(pW[4] - pW[0]))
            for (b in 0 until 5) {
                val rows = res.flatMap { it.subList(b * 20, b * 20 + 20) }
                val byCls = rows.groupBy { it.cls }.entries.sortedBy { it.key }
                sb.appendLine("  w$b: " + byCls.joinToString("  ") { (c, l) -> "$c ${pct(l.size / rows.size.toDouble())}%/${pct(l.sumOf { it.p } / l.size)}" } +
                    "  lvl>=2 ${pct(rows.count { it.level >= 2 } / rows.size.toDouble())}% new ${pct(rows.count { it.isNew } / rows.size.toDouble())}% (p ${pct(rows.filter { it.isNew }.map { it.p }.average())})")
            }
            for (b in 0 until 5) {
                val rows = res.flatMap { it.subList(b * 20, b * 20 + 20) }
                sb.appendLine("  e$b: rep ${pct(rows.count { it.rep } / rows.size.toDouble())}% (p ${pct(rows.filter { it.rep }.map { it.p }.average())}) elig ${"%.0f".format(rows.map { it.nElig }.average())} good ${"%.1f".format(rows.map { it.nGood }.average())} maxP ${pct(rows.map { it.maxP }.average())} top1P ${pct(rows.map { it.top1P }.average())} top5P ${pct(rows.map { it.top5P }.average())} good@lvl3 ${"%.1f".format(rows.map { it.good3 }.average())} goodUnplayed pool ${"%.1f".format(rows.map { it.poolGood }.average())} catalog ${"%.1f".format(rows.map { it.catGood }.average())}")
            }
            var newMax = 0; var newMaxStrict = 0; val maxShare = ArrayList<Double>(); val uniq = ArrayList<Int>(); var gap = 99
            for (r in res) {
                for (i in 50..(r.size - 20)) {
                    val w = r.subList(i, i + 20)
                    newMax = maxOf(newMax, w.count { it.isNew }); newMaxStrict = maxOf(newMaxStrict, w.count { it.isNew && it.level < 2 })
                }
                maxShare += r.groupingBy { it.artist }.eachCount().values.max() / r.size.toDouble()
                uniq += r.takeLast(50).map { it.artist }.toSet().size
                val last = HashMap<String, Int>()
                for ((i, x) in r.withIndex()) { last[x.artist]?.let { gap = minOf(gap, i - it) }; last[x.artist] = i }
            }
            val viol = res.sumOf { r -> (50..(r.size - 20)).count { i -> r.subList(i, i + 20).count { it.isNew } > 6 } }
            sb.appendLine("lvl>=2 picks by 10: " + (0 until 10).joinToString(" ") { b -> res.sumOf { r -> r.subList(b * 10, b * 10 + 10).count { it.level >= 2 } }.toString() } +
                "  | new lvl>=2 by 10: " + (0 until 10).joinToString(" ") { b -> res.sumOf { r -> r.subList(b * 10, b * 10 + 10).count { it.level >= 2 && it.isNew } }.toString() } +
                "  | levels: " + (0..6).joinToString(",") { l -> res.sumOf { r -> r.drop(50).count { it.level == l } }.toString() })
            sb.appendLine("false change detections per run: ${"%.2f".format(res.map { it.last().det }.average())}")
            sb.appendLine("newMax=$newMax (lvl<2: $newMaxStrict) violWindows=$viol maxShare=${pct(maxShare.average())} uniq50=${"%.1f".format(uniq.average())} gap=$gap")
        }
        if (doDrift) {
            val res = (0 until tastes.size * runs).map { k ->
                pool.submit<List<Row>> {
                    val (s, lg, fr) = tastes[k / runs]; val run = k % runs + off
                    val newGenres = catalog.genres.filter { it !in lg }.shuffled(Random(s)).take(2).toSet()
                    sim(SyntheticUser(catalog, s * 10 + run, lg, emptySet(), fr.second), 140, 80, newGenres)
                }
            }.map { it.get() }
            val w = listOf(60 to 80, 80 to 100, 100 to 120, 120 to 140)
            sb.appendLine("DRIFT hit: " + w.joinToString(" ") { (a, b) -> pct(res.map { r -> r.subList(a, b).count { it.hit } / 20.0 }.average()) } +
                "   p: " + w.joinToString(" ") { (a, b) -> pct(res.map { r -> r.subList(a, b).sumOf { it.p } / 20.0 }.average()) })
            val firstDet = res.map { r -> r.indexOfFirst { it.det > 0 } }
            sb.appendLine("  detections: before drift ${"%.2f".format(res.map { it[79].det }.average())}/run, after ${"%.2f".format(res.map { it.last().det - it[79].det }.average())}/run, first after-drift detection at +" +
                res.map { r -> r.indexOfFirst { it.det > r[79].det } }.filter { it >= 0 }.map { it - 80 }.let { if (it.isEmpty()) "-" else "%.1f (n=%d)".format(it.average(), it.size) })
            val w5 = (80 until 140 step 5)
            run {
                val rows = res.flatMap { it.subList(88, 108) }
                for (g in 0..2) { val l = rows.filter { it.g == g }; sb.appendLine("  [88,108) genre=$g share ${pct(l.size / rows.size.toDouble())}: " + l.groupBy { it.cls }.entries.sortedBy { it.key }.joinToString(" ") { "${it.key} ${it.value.size}" } + " | top1P avg ${pct(l.map { it.top1P }.average())} nGood ${"%.1f".format(l.map { it.nGood }.average())} rep ${l.count { it.rep }}") }
            }
            sb.appendLine("  share old/new genre by 5: " + (70 until 140 step 5).joinToString(" ") { a -> val rows = res.flatMap { it.subList(a, a + 5) }; "${pct(rows.count { it.g == 1 } / rows.size.toDouble()).substringBefore('.')}/${pct(rows.count { it.g == 2 } / rows.size.toDouble()).substringBefore('.')}" })
            sb.appendLine("  drift p by 5: " + w5.joinToString(" ") { a -> pct(res.map { r -> r.subList(a, a + 5).sumOf { it.p } / 5.0 }.average()) })
            for ((a, b) in w) {
                val rows = res.flatMap { it.subList(a, b) }
                sb.appendLine("  [$a,$b): " + rows.groupBy { it.cls }.entries.sortedBy { it.key }.joinToString("  ") { (c, l) -> "$c ${pct(l.size / rows.size.toDouble())}%/${pct(l.sumOf { it.p } / l.size)}" })
            }
        }
        rejectLog.take(15).forEach { sb.appendLine("  reject@lvl1: $it") }
        println(sb)
        File("build").mkdirs()
        File("build/wave-diag-${env["WAVE_DIAG_TAG"] ?: "x"}.txt").writeText(sb.toString())
    }
}
