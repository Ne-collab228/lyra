package com.volna.music.wave.core

import com.volna.music.wave.WaveConfig
import kotlin.math.exp

/**
 * Граф соседства из радио YouTube Music (по сути item-item рекомендатель самого YouTube): для каждого трека-сида,
 * чьё радио мы запрашивали, хранится упорядоченный список соседей; вес ребра сид→сосед = exp(−rank / tau).
 *
 * Скор кандидата d = Σ по спискам L, в которых он есть: w_L(d) · (eval(seed_L) + β · Σ_{x∈L} w_L(x) · eval(x)),
 * где eval — оценка трека пользователем (лайк/дослушал → положительная, пропуск → отрицательная).
 * Первое слагаемое — прямое ребро «понравившийся трек → его соседи»; второе — со-членство: кандидат лежит в радио
 * того же сида, что и оценённый трек. Отрицательные оценки вычитают.
 */
class RadioGraph(private val cfg: WaveConfig) {
    private class Entry(val neighbours: List<String>, var at: Long)

    private val lists = LinkedHashMap<String, Entry>()
    var version = 0
        private set

    val size: Int get() = lists.size

    /** Артист трека (по videoId) — задаёт движок; без него граф артистов не строится. */
    var artistOf: ((String) -> String?)? = null
    /** Совстречаемость артистов в одних радио (вес пар seed→сосед и сосед↔сосед по рангам). */
    private val artistCooc = HashMap<String, HashMap<String, Float>>()
    private val artistMaxOther = HashMap<String, Float>()
    private var artistVersion = 0
    private var maxVersion = -1

    private fun addArtistPair(a: String, b: String, w: Float) {
        if (a == b) return
        artistCooc.getOrPut(a) { HashMap() }.merge(b, w) { x, y -> (x + y).coerceAtLeast(0f) }
        artistCooc.getOrPut(b) { HashMap() }.merge(a, w) { x, y -> (x + y).coerceAtLeast(0f) }
    }

    /** Вклад одного списка в граф артистов (sign = +1 добавить, −1 убрать). */
    private fun contribute(seedId: String, ns: List<String>, sign: Float) {
        val f = artistOf ?: return
        val sa = f(seedId)
        val arts = ArrayList<Pair<String?, Float>>(ns.size)
        for ((rank, id) in ns.withIndex()) arts += f(id) to weight(rank).toFloat()
        if (sa != null) for ((a, w) in arts) if (a != null) addArtistPair(sa, a, sign * w)
        // сосед↔сосед по верхушке списка: общий «стиль» радио
        val top = arts.take(ARTIST_PAIR_TOP)
        for (i in top.indices) { val (ai, wi) = top[i]; if (ai == null) continue
            for (j in i + 1 until top.size) { val (aj, wj) = top[j]; if (aj != null) addArtistPair(ai, aj, sign * 0.5f * wi * wj) } }
        artistVersion++
    }

    /** Пересчитать граф артистов с нуля (после загрузки кандидатов, когда стали известны артисты треков). */
    fun rebuildArtists() {
        artistCooc.clear(); artistMaxOther.clear()
        for ((seed, e) in lists) contribute(seed, e.neighbours, 1f)
    }

    /** Близость артистов 0..1: совстречаемость в радио, нормированная на самого близкого соседа артиста [a]. */
    fun artistSim(a: String, b: String): Double {
        if (a == b) return 1.0
        val row = artistCooc[a] ?: return 0.0
        val v = row[b] ?: return 0.0
        if (maxVersion != artistVersion) { artistMaxOther.clear(); maxVersion = artistVersion }
        val mx = artistMaxOther.getOrPut(a) { row.values.maxOrNull() ?: 0f }
        return if (mx <= 0f) 0.0 else (v / mx).toDouble().coerceIn(0.0, 1.0)
    }
    fun has(seedId: String) = lists.containsKey(seedId)

    /** Первые [n] соседей сида в порядке выдачи радио (пусто, если радио не запрашивали). */
    fun neighbours(seedId: String, n: Int): List<String> = lists[seedId]?.neighbours?.take(n).orEmpty()

    private companion object { const val ARTIST_PAIR_TOP = 20 }

    fun weight(rank: Int): Double = exp(-rank.toDouble() / cfg.graphRankTau)

    /** Записать (или обновить) список соседей сида в порядке выдачи радио. */
    fun put(seedId: String, neighbours: List<String>, at: Long) {
        val clean = neighbours.filter { it != seedId }.distinct()
        if (clean.isEmpty()) return
        lists.remove(seedId)?.let { contribute(seedId, it.neighbours, -1f) }
        lists[seedId] = Entry(clean, at)
        contribute(seedId, clean, 1f)
        version++
        while (lists.size > cfg.radioGraphMaxSeeds) { val k = lists.keys.first(); lists.remove(k)?.let { contribute(k, it.neighbours, -1f) } }
    }

    fun load(all: Map<String, List<String>>, at: Long) { for ((k, v) in all) put(k, v, at) }

    fun snapshot(): Map<String, List<String>> = lists.mapValues { it.value.neighbours }

    /** Скоры графа для всех членов списков; [eval] — оценка трека пользователем (0 для неоценённых). */
    fun scores(eval: (String) -> Double): Map<String, Double> {
        if (lists.isEmpty()) return emptyMap()
        val out = HashMap<String, Double>()
        val beta = cfg.graphCoMember
        for ((seed, e) in lists) {
            var ls = eval(seed)
            var co = 0.0
            for ((rank, id) in e.neighbours.withIndex()) {
                val v = eval(id)
                if (v != 0.0) co += weight(rank) * v
            }
            ls += beta * co
            if (ls == 0.0) continue
            for ((rank, id) in e.neighbours.withIndex()) out.merge(id, weight(rank) * ls, Double::plus)
        }
        return out
    }
}
