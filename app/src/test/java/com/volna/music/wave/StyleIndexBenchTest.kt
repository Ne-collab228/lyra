package com.volna.music.wave

import com.volna.music.domain.model.*
import com.volna.music.wave.core.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Замер стоимости StyleIndex на реалистичном наполнении (150 радио по 50 треков, ~40 лайков). Печатает медианы в мс; если задана
 * VOLNA_BENCH_OUT — пишет туда «отпечаток» результатов (core/required/evidence/informative), чтобы сравнить версии до и после правок.
 */
class StyleIndexBenchTest {
    private fun m(id: String, artist: String) = TrackMeta(Track(id, id, listOf(ArtistRef(artist, artist))), artist, artist, null, id, null, emptyList(), isRemix = false, isLive = false, fetchedAt = 0)

    private class Data(val ix: StyleIndex, val likes: Map<String, Set<String>>, val keys: List<String>, val probe: List<TrackMeta>)

    private fun build(): Data {
        val r = Random(7)
        val clusters = 5
        fun trackOf(c: Int, i: Int) = m("c$c-t$i", "c$c-a${i % 60}")
        val ix = StyleIndex(RadioConfig())
        val keys = ArrayList<String>()
        for (n in 0 until 150) {
            val c = if (r.nextInt(100) < 70) 0 else 1 + r.nextInt(clusters - 1)
            val key = (if (n < 100) "lik:" else "rec:") + "s$n"
            val items = List(50) {
                val x = r.nextInt(100)
                when {
                    x < 60 -> trackOf(c, r.nextInt(300))
                    x < 70 -> trackOf((c + 1) % clusters, r.nextInt(300))
                    else -> m("noise${r.nextInt(5000)}", "noise-a${r.nextInt(1500)}")
                }
            }
            ix.put(key, m("s$n", "seed-a$n"), items)
            keys += key
        }
        val likes = (0 until 40).associate { "c0-t$it" to setOf("c0-a${it % 60}") }
        val probe = List(400) { if (it % 2 == 0) trackOf(r.nextInt(clusters), r.nextInt(300)) else m("noise${r.nextInt(5000)}", "noise-a${r.nextInt(1500)}") }
        return Data(ix, likes, keys, probe)
    }

    private fun median(n: Int, f: () -> Unit): Double {
        val t = DoubleArray(n) { val a = System.nanoTime(); f(); (System.nanoTime() - a) / 1e6 }
        t.sort(); return t[n / 2]
    }

    @Test fun bench() {
        val d = build()
        fun fresh() { d.ix.put("lik:bump", m("bump", "bump-a"), List(50) { m("c0-t$it", "c0-a${it % 60}") }) } // сбрасывает кэш снимка
        repeat(5) { fresh(); d.ix.snapshot(d.likes) }
        val snapMs = median(15) { fresh(); d.ix.snapshot(d.likes).informative }
        val s = d.ix.snapshot(d.likes)
        val requiredMs = median(15) { fresh(); val sn = d.ix.snapshot(d.likes); sn.informative; for (k in d.keys) sn.required(k) }
        val evidenceMs = median(15) { val sn = d.ix.snapshot(d.likes); for (p in d.probe) for (k in d.keys.take(8)) sn.evidence(p, k) }
        println("BENCH snapshot=%.2f ms, snapshot+required(150)=%.2f ms, evidence(400x8)=%.2f ms".format(snapMs, requiredMs, evidenceMs))

        File(System.getenv("VOLNA_BENCH_OUT") ?: return).writeText(buildString {
            val sn = d.ix.snapshot(d.likes)
            appendLine("informative=${sn.informative}")
            for (k in d.keys) appendLine("$k core=${sn.core(k)?.let { "%.6f".format(it) }} req=${"%.6f".format(sn.required(k))}")
            for (p in d.probe) appendLine("${p.videoId} " + d.keys.take(8).joinToString(" ") { "%.6f".format(sn.evidence(p, it)) })
            for ((id, a) in d.likes) appendLine("like $id ${sn.likeCore(id, a)?.let { "%.6f".format(it) }}")
        })
    }
}
