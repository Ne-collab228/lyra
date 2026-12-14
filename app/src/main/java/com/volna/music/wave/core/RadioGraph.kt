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
        bump(a, b, w); bump(b, a, w)
    }

    private fun bump(a: String, b: String, w: Float) {
        val row = artistCooc.getOrPut(a) { HashMap() }
        val nv = ((row[b] ?: 0f) + w).coerceAtLeast(0f)
        if (nv <= 0f) { row.remove(b); if (row.isEmpty()) artistCooc.remove(a) } else row[b] = nv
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
        artistCooc.clear(); artistMaxOther.clear(); topCache.clear(); sim2Cache.clear()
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

    private val topCache = HashMap<String, List<String>>()
    private var topVersion = -1

    /** Топ-[SMOOTH_TOP] ближайших соседей артиста одним проходом (без сортировки всей строки); кэш живёт до смены версии графа. */
    private fun topNeighbours(a: String): List<String> {
        if (topVersion != artistVersion) { topCache.clear(); topVersion = artistVersion }
        topCache[a]?.let { return it }
        val row = artistCooc[a]
        val res: List<String> = if (row == null) emptyList() else {
            val keys = arrayOfNulls<String>(SMOOTH_TOP); val vals = FloatArray(SMOOTH_TOP); var n = 0
            for ((k, v) in row) {
                if (n == SMOOTH_TOP && v <= vals[n - 1]) continue
                var i = if (n < SMOOTH_TOP) n++ else n - 1
                while (i > 0 && vals[i - 1] < v) { vals[i] = vals[i - 1]; keys[i] = keys[i - 1]; i-- }
                vals[i] = v; keys[i] = k
            }
            (0 until n).map { keys[it]!! }
        }
        topCache[a] = res
        return res
    }

    /**
     * Близость артистов с транзитивным сглаживанием: артисты одного стиля не всегда встречались в одном радио, но у них общие соседи
     * (a ~ c ~ b). Берётся максимум из прямой близости и 0.6 × лучшая цепочка через одного из ближайших соседей [a].
     */
    fun artistSim2(a: String, b: String): Double {
        if (a == b) return 1.0
        if (sim2Version != artistVersion || sim2Cache.size > SIM2_CACHE_MAX) { sim2Cache.clear(); sim2Version = artistVersion }
        val key = a + "\u0001" + b
        sim2Cache[key]?.let { return it }
        return computeSim2(a, b).also { sim2Cache[key] = it }
    }

    private val sim2Cache = HashMap<String, Double>()
    private var sim2Version = -1

    private fun computeSim2(a: String, b: String): Double {
        val direct = artistSim(a, b)
        if (direct >= 0.6 || a == b) return direct
        val top = topNeighbours(a)
        if (top.isEmpty()) return direct
        var best = direct
        for (c in top) {
            if (c == b) continue
            val x = artistSim(a, c)
            if (x * 0.6 <= best) continue
            val y = artistSim(c, b)
            if (x * y * 0.6 > best) best = x * y * 0.6
        }
        return best
    }

    private var invVersion = -1
    private val inv = HashMap<String, MutableList<Pair<String, Int>>>()
    private fun ensureInverse() {
        if (invVersion == version) return
        inv.clear()
        for ((seed, e) in lists) for ((rank, id) in e.neighbours.withIndex()) inv.getOrPut(id) { ArrayList(2) } += seed to rank
        invVersion = version
    }

    /**
     * Жанровые теги для трека без тегов — из его соседей по графу радио: в каждом списке, где он есть, берутся теги сида (вес ×2) и ближайших
     * [INFER_TOP] соседей, взвешенные по рангу. Доля считается от всех взвешенных узлов, включая неразмеченные, поэтому слабо размеченное
     * окружение даёт низкую уверенность. Возвращает тег → вес (потолок [INFER_MAX]); пусто, если уверенности нет.
     */
    fun inferGenreTags(id: String, tagsOf: (String) -> Map<String, Float>?): Map<String, Float> {
        ensureInverse()
        val mem = inv[id] ?: return emptyMap()
        val sum = HashMap<String, Double>()
        var total = 0.0
        fun add(tags: Map<String, Float>?, w: Double) {
            total += w
            if (tags == null) return
            for ((t, v) in tags) if (t.startsWith("genre:")) sum.merge(t, w * v, Double::plus)
        }
        for ((seed, rank) in mem) {
            val e = lists[seed] ?: continue
            val w0 = weight(rank)
            add(tagsOf(seed), 2.0 * w0)
            for ((r2, nid) in e.neighbours.withIndex()) {
                if (r2 >= INFER_TOP) break
                if (nid != id) add(tagsOf(nid), w0 * weight(r2))
            }
        }
        if (total <= 0.0) return emptyMap()
        val out = HashMap<String, Float>()
        for ((t, v) in sum) { val share = v / total; if (share >= INFER_MIN_SHARE) out[t] = (share * 1.2).coerceAtMost(INFER_MAX).toFloat() }
        return out
    }

    fun has(seedId: String) = lists.containsKey(seedId)

    /** Первые [n] соседей сида в порядке выдачи радио (пусто, если радио не запрашивали). */
    fun neighbours(seedId: String, n: Int): List<String> = lists[seedId]?.neighbours?.take(n).orEmpty()

    private companion object { const val ARTIST_PAIR_TOP = 20; const val SMOOTH_TOP = 8; const val SIM2_CACHE_MAX = 200_000; const val INFER_TOP = 12; const val INFER_MIN_SHARE = 0.25; const val INFER_MAX = 0.5 }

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
