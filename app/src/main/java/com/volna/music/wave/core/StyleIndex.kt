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
        while (lists.size > rc.styleMaxLists) lists.remove(lists.keys.first())
        cached = null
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

    inner class Snapshot(likes: Map<String, Set<String>>) {
        private val byTrack = HashMap<String, ArrayList<RadioList>>()
        private val byArtist = HashMap<String, ArrayList<RadioList>>()
        /** Сколько других лайков есть в радио (сам трек или его артист), доля от всех. */
        private val coverage = HashMap<String, Double>()
        private val hits = HashMap<String, Int>()
        /** Доля лайков в лучших радио; null — лайки в радио почти не узнаются (лайков мало), все радио считаем равными. */
        private val ref: Double?
        /** Можно ли судить о стиле: радио хотя бы три и они согласуются между собой (не «сколько лайков, столько жанров»). */
        val informative: Boolean

        init {
            for (l in lists.values) {
                for (id in l.ids) byTrack.getOrPut(id) { ArrayList() } += l
                for (a in l.artists) byArtist.getOrPut(a) { ArrayList() } += l
            }
            var hitsMax = 0
            val seeded = lists.values.filter { it.kind != StreamKind.LIKED_MIX }
            for (l in lists.values) {
                val ids = l.ids.toHashSet()
                var hit = 0; var n = 0
                for ((id, arts) in likes) {
                    if (id == l.anchorId || arts.any { it in l.anchorArtists }) continue
                    n++
                    if (id in ids || arts.any { it in l.artists }) hit++
                }
                hits[l.key] = hit
                coverage[l.key] = if (n == 0) 0.0 else hit.toDouble() / n
                if (l.kind != StreamKind.LIKED_MIX) hitsMax = maxOf(hitsMax, hit)
            }
            ref = if (hitsMax < rc.styleMinHits) null else seeded.map { coverage.getValue(it.key) }.sortedDescending().take(3).average()
            var agreed = 0; var all = 0
            if (seeded.size >= rc.styleMinRadios) for (l in seeded) for (i in l.ids.indices) {
                all++
                if (score(l.ids[i], l.artistsOf[i], l.key) >= rc.styleMinEvidence) agreed++
            }
            informative = all > 0 && agreed.toDouble() / all >= rc.styleMinAgreement
        }

        /** Насколько радио — про основной вкус пользователя (0..1); null — радио неизвестно или судить рано. */
        fun core(key: String): Double? {
            val c = coverage[key] ?: return null
            val best = ref ?: return null
            val rel = c / (rc.styleCoreFull * best)
            // второй вкус слабее основного, но тоже вкус: несколько его лайков в радио — уже не случайность
            val own = if ((hits[key] ?: 0) >= rc.styleTasteHits) c / rc.styleTasteShare else 0.0
            return min(1.0, maxOf(rel, own))
        }

        /**
         * Насколько лайк [id] похож на остальные лайки (0..1) — для выбора, чьё радио открывать: своё радио уже известно —
         * его core; нет — встречается ли лайк (или его артист) в радио других лайков. null — ничего не известно.
         */
        fun likeCore(id: String, artists: Set<String>): Double? {
            if (lists.isEmpty()) return null
            for (k in listOf(StreamKind.LIKED, StreamKind.RECENT)) core(k.key(id))?.let { return it }
            var x = 0.0
            val seen = HashSet<String>()
            for (l in byTrack[id].orEmpty()) if (l.kind != StreamKind.LIKED_MIX && seen.add(l.key)) x += weight(l)
            for (a in artists) for (l in byArtist[a].orEmpty()) if (l.kind != StreamKind.LIKED_MIX && a !in l.anchorArtists && seen.add(l.key)) x += weight(l) * rc.styleArtistWeight
            return if (x == 0.0 && ref == null) null else min(1.0, x)
        }

        private fun weight(l: RadioList): Double = (core(l.key) ?: 1.0) * (if (l.kind == StreamKind.LIKED_MIX) rc.styleMixWeight else 1.0)

        /** Σ core радио (кроме [ownKey]), где есть трек, + слабее — где есть только его артист. */
        private fun score(videoId: String, artists: Set<String>, ownKey: String?): Double {
            var score = 0.0
            val seen = HashSet<String>()
            for (l in byTrack[videoId].orEmpty()) if (seen.add(l.key) && l.key != ownKey) score += weight(l)
            for (a in artists) for (l in byArtist[a].orEmpty())
                if (l.key != ownKey && a !in l.anchorArtists && seen.add(l.key)) score += weight(l) * rc.styleArtistWeight
            return score
        }

        /** Свидетельства за трек, взятый из радио [ownKey] (своё радио не считается). */
        fun evidence(m: TrackMeta, ownKey: String?): Double = score(m.videoId, artistKeysOf(m), ownKey)

        /** Для диагностики: в скольких радио есть сам трек и в скольких — он или его артист. */
        fun radiosWith(m: TrackMeta): Pair<Int, Int> {
            val t = byTrack[m.videoId].orEmpty().mapTo(HashSet()) { it.key }
            val a = HashSet(t)
            for (x in artistKeysOf(m)) byArtist[x].orEmpty().mapTo(a) { it.key }
            return t.size to a.size
        }

        private val typicalMemo = HashMap<String, Double>()

        /**
         * Сколько свидетельств нужно треку радио [key]: доля от того, сколько их у «типично своих» треков этого же радио
         * (80-й процентиль). Радио становится больше — растут и свидетельства, и случайные совпадения, поэтому порог относительный;
         * у меньшего из двух вкусов меньше и радио, и порог.
         */
        fun required(key: String): Double = typicalMemo.getOrPut(key) {
            val l = lists[key] ?: return@getOrPut rc.styleMinEvidence
            val all = l.ids.indices.map { score(l.ids[it], l.artistsOf[it], key) }.sorted()
            maxOf(rc.styleMinEvidence, rc.styleTypicalShare * all[(all.size * 0.8).toInt().coerceAtMost(all.size - 1)])
        }
    }
}
