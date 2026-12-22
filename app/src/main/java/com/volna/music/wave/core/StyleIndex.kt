package com.volna.music.wave.core

import com.volna.music.wave.RadioConfig
import kotlin.math.min

/** Все артисты трека (для «это мой стиль» важны и соавторы: у ремиксов и фонка любимый артист часто второй). */
fun artistKeysOf(m: TrackMeta): Set<String> {
    val ids = m.track.artists.mapNotNull { it.id }
    return if (m.artistKey in ids || ids.isEmpty()) ids.toHashSet().also { it += m.artistKey } else ids.toHashSet()
}

/**
 * «Мой ли это стиль» без жанров и ключевых слов: по тому, как согласуются между собой радио YouTube.
 *
 * 1. Чем больше ДРУГИХ лайков пользователя (их артистов) встречается в радио, тем ближе это радио к его основному вкусу —
 *    это [Snapshot.core] радио (0..1, относительно лучших радио). Радио случайного лайка почти не содержит остальных лайков;
 *    у человека с двумя вкусами высокий core у радио обоих.
 * 2. Незнакомый трек «в стиле», если за него говорят другие радио с хорошим core: в них есть он сам или его артист
 *    ([Snapshot.evidence] ≥ [Snapshot.required]).
 *
 * Замер на живом YouTube (22.12, 59 лайков: 48 фонк + 11 чужих): в радио чужих лайков находится 0–1 других лайков, в радио фонка — чаще 4–12
 * (у 50 лайков «фонк + русский рок» в радио рока — до 9, хотя обычно меньше, чем у фонка: поэтому второй вкус меряем своей меркой);
 * среди треков, которых нет больше ни в одном радио, в стиле 6–25%, среди хорошо подтверждённых — 71–98%.
 *
 * Списки радио копятся в базе (уже сделанные запросы), поэтому со временем оценка точнее без новых запросов.
 * Изменяется только под мьютексом движка.
 */
class StyleIndex(private val rc: RadioConfig) {
    /** Первая страница радио (дальше выдача уходит от сида и как свидетельство не годится). */
    private class RadioList(val key: String, val kind: StreamKind, val anchorId: String?, val anchorArtists: Set<String>, val ids: List<String>, val artistsOf: List<Set<String>>) {
        val artists: Set<String> = artistsOf.flatMapTo(HashSet()) { it }
    }

    private val lists = LinkedHashMap<String, RadioList>()
    private var cached: Snapshot? = null
    private var cachedTaste: Any? = null

    /** Запомнить радио [key] (треки по порядку выдачи). Радио сида хранится одно — лайк и «дослушанное» одного трека не считаются дважды. */
    fun put(key: String, anchor: TrackMeta?, items: List<TrackMeta>) {
        val kind = StreamKind.ofKey(key) ?: return
        if (kind != StreamKind.LIKED && kind != StreamKind.RECENT && kind != StreamKind.LIKED_MIX) return
        val id = key.substringAfter(':', "").ifEmpty { null }
        val head = items.filter { it.videoId != id }.take(rc.styleListSize)
        if (head.size < 5) return
        if (id != null) for (k in listOf(StreamKind.LIKED, StreamKind.RECENT)) lists.remove(k.key(id))
        lists.remove(key)
        lists[key] = RadioList(key, kind, id, anchor?.let(::artistKeysOf).orEmpty(), head.map { it.videoId }, head.map(::artistKeysOf))
        while (lists.size > rc.styleMaxLists) lists.remove(evictionVictim(lists.keys) ?: break)
        cached = null
    }

    companion object {
        /**
         * Какое радио вытеснить, когда мест нет ([keys] — от старых к новым): сначала самое старое радио дослушанного,
         * радио лайков (и «Мне нравится») — основа вкуса — уходят, только когда дослушанного не осталось.
         */
        fun evictionVictim(keys: Iterable<String>): String? =
            keys.firstOrNull { StreamKind.ofKey(it) == StreamKind.RECENT } ?: keys.firstOrNull()
    }

    /** Трек дизлайкнут — его радио больше не довод «это мой стиль». */
    fun forget(id: String) {
        for (k in listOf(StreamKind.LIKED, StreamKind.RECENT)) if (lists.remove(k.key(id)) != null) cached = null
    }

    /** [likes] — лайки (или то, что заменяет их: многократно дослушанное): videoId → артисты. */
    fun snapshot(likes: Map<String, Set<String>>): Snapshot {
        cached?.let { if (cachedTaste == likes) return it }
        return Snapshot(likes).also { cached = it; cachedTaste = likes }
    }

    /** Список индексов без боксинга (какие радио содержат трек/артиста; порядок — как в [lists]). */
    private class Ints {
        var a = IntArray(2); var n = 0
        fun add(x: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = x }
    }

    inner class Snapshot(likes: Map<String, Set<String>>) {
        /** Радио на момент снимка; дальше везде индекс в этом массиве (без строковых ключей и временных множеств). */
        private val arr: Array<RadioList> = lists.values.toTypedArray()
        private val indexOf = HashMap<String, Int>(arr.size * 2)
        private val byTrack = HashMap<String, Ints>()
        private val byArtist = HashMap<String, Ints>()
        /** Сколько других лайков есть в радио (сам трек или его артист), доля от всех. */
        private val coverage = DoubleArray(arr.size)
        private val hits = IntArray(arr.size)
        /** Доля лайков в лучших радио; null — лайки в радио почти не узнаются (лайков мало), все радио считаем равными. */
        private val ref: Double?
        /** Вес радио как свидетельства (core · вес «Мне нравится»); считается один раз на снимок. */
        private val weights: DoubleArray
        private val stamp = IntArray(arr.size)
        private var stampNow = 0

        init {
            for ((i, l) in arr.withIndex()) {
                indexOf[l.key] = i
                for (id in l.ids) byTrack.getOrPut(id) { Ints() }.add(i)
                for (a in l.artists) byArtist.getOrPut(a) { Ints() }.add(i)
            }
            var hitsMax = 0
            for ((i, l) in arr.withIndex()) {
                val ids = l.ids.toHashSet()
                var hit = 0; var n = 0
                for ((id, arts) in likes) {
                    if (id == l.anchorId || arts.any { it in l.anchorArtists }) continue
                    n++
                    if (id in ids || arts.any { it in l.artists }) hit++
                }
                hits[i] = hit
                coverage[i] = if (n == 0) 0.0 else hit.toDouble() / n
                if (l.kind != StreamKind.LIKED_MIX) hitsMax = maxOf(hitsMax, hit)
            }
            ref = if (hitsMax < rc.styleMinHits) null else arr.indices.filter { arr[it].kind != StreamKind.LIKED_MIX }.map { coverage[it] }.sortedDescending().take(3).average()
            weights = DoubleArray(arr.size) { (core(it) ?: 1.0) * (if (arr[it].kind == StreamKind.LIKED_MIX) rc.styleMixWeight else 1.0) }
        }

        /**
         * Можно ли судить о стиле: радио хотя бы три и они согласуются между собой (не «сколько лайков, столько жанров»).
         * Считается при первом обращении: оценка каждого трека каждого радио — самая дорогая часть снимка.
         */
        val informative: Boolean by lazy(LazyThreadSafetyMode.NONE) {
            var agreed = 0; var all = 0
            val seeded = arr.count { it.kind != StreamKind.LIKED_MIX }
            if (seeded >= rc.styleMinRadios) for ((i, l) in arr.withIndex()) {
                if (l.kind == StreamKind.LIKED_MIX) continue
                for (j in l.ids.indices) {
                    all++
                    if (score(l.ids[j], l.artistsOf[j], i) >= rc.styleMinEvidence) agreed++
                }
            }
            all > 0 && agreed.toDouble() / all >= rc.styleMinAgreement
        }

        private fun core(i: Int): Double? {
            val best = ref ?: return null
            val c = coverage[i]
            val rel = c / (rc.styleCoreFull * best)
            // второй вкус слабее основного, но тоже вкус: несколько его лайков в радио — уже не случайность
            val own = if (hits[i] >= rc.styleTasteHits) c / rc.styleTasteShare else 0.0
            return min(1.0, maxOf(rel, own))
        }

        /** Насколько радио — про основной вкус пользователя (0..1); null — радио неизвестно или судить рано. */
        fun core(key: String): Double? = indexOf[key]?.let { core(it) }

        /**
         * Насколько лайк [id] похож на остальные лайки (0..1) — для выбора, чьё радио открывать: своё радио уже известно —
         * его core; нет — встречается ли лайк (или его артист) в радио других лайков. null — ничего не известно.
         */
        fun likeCore(id: String, artists: Set<String>): Double? {
            if (arr.isEmpty()) return null
            for (k in listOf(StreamKind.LIKED, StreamKind.RECENT)) core(k.key(id))?.let { return it }
            var x = 0.0
            val st = ++stampNow
            byTrack[id]?.let { for (j in 0 until it.n) { val i = it.a[j]; if (arr[i].kind != StreamKind.LIKED_MIX && stamp[i] != st) { stamp[i] = st; x += weights[i] } } }
            for (a in artists) byArtist[a]?.let { for (j in 0 until it.n) {
                val i = it.a[j]
                if (arr[i].kind != StreamKind.LIKED_MIX && a !in arr[i].anchorArtists && stamp[i] != st) { stamp[i] = st; x += weights[i] * rc.styleArtistWeight }
            } }
            return if (x == 0.0 && ref == null) null else min(1.0, x)
        }

        /** Σ core радио (кроме [own]), где есть трек, + слабее — где есть только его артист. Без выделения памяти. */
        private fun score(videoId: String, artists: Set<String>, own: Int): Double {
            var score = 0.0
            val st = ++stampNow
            byTrack[videoId]?.let { for (j in 0 until it.n) { val i = it.a[j]; if (stamp[i] != st) { stamp[i] = st; if (i != own) score += weights[i] } } }
            for (a in artists) byArtist[a]?.let { for (j in 0 until it.n) {
                val i = it.a[j]
                if (i != own && a !in arr[i].anchorArtists && stamp[i] != st) { stamp[i] = st; score += weights[i] * rc.styleArtistWeight }
            } }
            return score
        }

        /** Свидетельства за трек, взятый из радио [ownKey] (своё радио не считается). */
        fun evidence(m: TrackMeta, ownKey: String?): Double = score(m.videoId, artistKeysOf(m), ownKey?.let { indexOf[it] } ?: -1)

        private val ratioMemo = HashMap<String, HashMap<String, Double>>()

        /**
         * [evidence] относительно [required] радио [key] (≥ 1 — подходит). Запоминается в снимке: он живёт, пока не изменились
         * радио и вкус, поэтому повторные проверки между выдачами ничего не пересчитывают.
         */
        fun evidenceRatio(m: TrackMeta, key: String?): Double =
            ratioMemo.getOrPut(key.orEmpty()) { HashMap() }.getOrPut(m.videoId) { evidence(m, key) / required(key.orEmpty()) }

        /** Для диагностики: в скольких радио есть сам трек и в скольких — он или его артист. */
        fun radiosWith(m: TrackMeta): Pair<Int, Int> {
            val t = HashSet<Int>()
            byTrack[m.videoId]?.let { for (j in 0 until it.n) t += it.a[j] }
            val a = HashSet(t)
            for (x in artistKeysOf(m)) byArtist[x]?.let { for (j in 0 until it.n) a += it.a[j] }
            return t.size to a.size
        }

        private val typicalMemo = HashMap<String, Double>()

        /**
         * Сколько свидетельств нужно треку радио [key]: доля от того, сколько их у «типично своих» треков этого же радио
         * (80-й процентиль). Радио становится больше — растут и свидетельства, и случайные совпадения, поэтому порог относительный;
         * у меньшего из двух вкусов меньше и радио, и порог.
         */
        fun required(key: String): Double = typicalMemo.getOrPut(key) {
            val i = indexOf[key] ?: return@getOrPut rc.styleMinEvidence
            val l = arr[i]
            val all = l.ids.indices.map { score(l.ids[it], l.artistsOf[it], i) }.sorted()
            maxOf(rc.styleMinEvidence, rc.styleTypicalShare * all[(all.size * 0.8).toInt().coerceAtMost(all.size - 1)])
        }
    }
}
