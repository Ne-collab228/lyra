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
    fun has(seedId: String) = lists.containsKey(seedId)

    /** Первые [n] соседей сида в порядке выдачи радио (пусто, если радио не запрашивали). */
    fun neighbours(seedId: String, n: Int): List<String> = lists[seedId]?.neighbours?.take(n).orEmpty()

    fun weight(rank: Int): Double = exp(-rank.toDouble() / cfg.graphRankTau)

    /** Записать (или обновить) список соседей сида в порядке выдачи радио. */
    fun put(seedId: String, neighbours: List<String>, at: Long) {
        val clean = neighbours.filter { it != seedId }.distinct()
        if (clean.isEmpty()) return
        lists.remove(seedId)
        lists[seedId] = Entry(clean, at)
        version++
        while (lists.size > cfg.radioGraphMaxSeeds) lists.remove(lists.keys.first())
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
