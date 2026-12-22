package com.volna.music.wave.core

import com.volna.music.wave.WaveConfig
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tanh

const val DAY_MS = 24L * 60 * 60 * 1000

/**
 * Ячейка аффинити: положительная, отрицательная и «сильная отрицательная» (дизлайк артиста) части
 * затухают независимо с разным периодом полураспада (2.1). Затухание применяется лениво — при чтении/записи.
 */
data class Cell(
    val pos: Double = 0.0,
    val neg: Double = 0.0,
    val strongNeg: Double = 0.0,
    val lastUpdated: Long = 0,
    val events: Int = 0,
    /** Значение общего счётчика событий профиля на момент [lastUpdated]; −1 — не задано (затухание по событиям не применяется). */
    val evStamp: Int = -1,
) {
    /** Множитель затухания по числу событий с момента [evStamp] (в прод-режиме перемножается с временным). */
    private fun evDecay(evNow: Int, halfLifeEvents: Double): Double =
        if (evStamp < 0 || evNow < 0 || halfLifeEvents <= 0.0) 1.0 else 0.5.pow((evNow - evStamp).coerceAtLeast(0) / halfLifeEvents)

    fun value(now: Long, cfg: WaveConfig, evNow: Int = -1, hlPosEvents: Double = cfg.halfLifePosEvents, hlNegEvents: Double = cfg.halfLifeNegEvents): Double {
        val dt = (now - lastUpdated).coerceAtLeast(0)
        return pos * decay(dt, cfg.halfLifePosDays) * evDecay(evNow, hlPosEvents) -
            neg * decay(dt, cfg.halfLifeNegDays) * evDecay(evNow, hlNegEvents) -
            strongNeg * decay(dt, cfg.halfLifeDislikeArtistDays)
    }

    /** Добавить вес [w] (сырой, со знаком), произошедший в момент [at]. [strong] — дизлайк артиста. */
    fun add(w: Double, at: Long, cfg: WaveConfig, strong: Boolean = false, countEvent: Boolean = true, evNow: Int = -1): Cell {
        val base = if (at >= lastUpdated) {
            val dt = at - lastUpdated
            Cell(
                pos * decay(dt, cfg.halfLifePosDays) * evDecay(evNow, cfg.halfLifePosEvents),
                neg * decay(dt, cfg.halfLifeNegDays) * evDecay(evNow, cfg.halfLifeNegEvents),
                strongNeg * decay(dt, cfg.halfLifeDislikeArtistDays), at, events, evNow,
            )
        } else this
        // Событие «из прошлого» (импорт): его вклад уже частично затух к lastUpdated.
        val age = (base.lastUpdated - at).coerceAtLeast(0)
        val ev = if (countEvent) 1 else 0
        return if (w >= 0) {
            base.copy(pos = (base.pos + w * decay(age, cfg.halfLifePosDays)).coerceAtMost(cfg.posCap), events = events + ev)
        } else if (strong) {
            base.copy(strongNeg = base.strongNeg - w * decay(age, cfg.halfLifeDislikeArtistDays), events = events + ev)
        } else {
            base.copy(neg = base.neg - w * decay(age, cfg.halfLifeNegDays), events = events + ev)
        }
    }

    companion object {
        fun decay(dtMs: Long, halfLifeDays: Double): Double =
            0.5.pow(dtMs.coerceAtLeast(0) / DAY_MS.toDouble() / halfLifeDays)
    }
}

data class CellKey(val key: String, val bucket: Int)

data class ArtistState(
    val name: String = "",
    val plays: Int = 0,
    val likedTracks: Int = 0,
    val dislikeCount: Int = 0,
    val dislikedAt: Long? = null,
    val lastPlayedAt: Long? = null,
    val libraryImported: Boolean = false,
)

data class TrackState(
    val normKey: String = "",
    val plays: Int = 0,
    val completions: Int = 0,
    val skips: Int = 0,
    val liked: Boolean = false,
    val lastPlayedAt: Long? = null,
    val imported: Boolean = false,
)

/** Изменения профиля для записи в хранилище. */
data class ProfileDelta(
    val cells: Map<CellKey, Cell>,
    val artists: Map<String, ArtistState>,
    val tracks: Map<String, TrackState>,
    val bans: Map<String, Long?>,
    val removedBans: Set<String> = emptySet(),
) {
    val isEmpty get() = cells.isEmpty() && artists.isEmpty() && tracks.isEmpty() && bans.isEmpty() && removedBans.isEmpty()
}

/** Полный снимок для загрузки профиля из хранилища. */
data class ProfileSnapshot(
    val cells: Map<CellKey, Cell> = emptyMap(),
    val artists: Map<String, ArtistState> = emptyMap(),
    val tracks: Map<String, TrackState> = emptyMap(),
    val bans: Map<String, Long?> = emptyMap(),
)

/**
 * Профиль вкуса (2.2): аффинити артистов (`a:`), треков (`t:`), тегов (`g:`) в глобальной корзине (0)
 * и 8 контекстных (1..8). Всё хранится в памяти, изменения копятся в dirty-множествах и пишутся пачкой.
 */
class WaveProfile(private val cfg: WaveConfig) {
    private val cells = HashMap<CellKey, Cell>()
    private val artists = HashMap<String, ArtistState>()
    private val tracks = HashMap<String, TrackState>()
    private val bans = HashMap<String, Long?>()
    private val normPlayed = HashMap<String, Long>()
    private val tagKeys = HashSet<String>()

    private val dirtyCells = HashSet<CellKey>()
    private val dirtyArtists = HashSet<String>()
    private val dirtyTracks = HashSet<String>()
    private val dirtyBans = HashSet<String>()

    /** Число событий: [0] — всего, [1..8] — по контекстным корзинам. */
    val eventCounts = IntArray(9)
    val totalEvents: Int get() = eventCounts[0]

    fun load(s: ProfileSnapshot) {
        reset()
        cells.putAll(s.cells)
        artists.putAll(s.artists)
        tracks.putAll(s.tracks)
        bans.putAll(s.bans)
        for ((k, c) in s.cells) {
            if (k.key == EVENTS_KEY) eventCounts[k.bucket.coerceIn(0, 8)] = c.events
            else if (k.key.startsWith("g:")) tagKeys += k.key.substring(2)
        }
        for ((_, t) in s.tracks) if (t.normKey.isNotEmpty() && t.lastPlayedAt != null) {
            normPlayed[t.normKey] = max(normPlayed[t.normKey] ?: 0, t.lastPlayedAt)
        }
    }

    fun reset() {
        cells.clear(); artists.clear(); tracks.clear(); bans.clear(); normPlayed.clear(); tagKeys.clear()
        dirtyCells.clear(); dirtyArtists.clear(); dirtyTracks.clear(); dirtyBans.clear()
        eventCounts.fill(0)
    }

    // ───── запись ─────

    private fun addCell(key: String, bucket: Int, w: Double, at: Long, strong: Boolean = false, countEvent: Boolean = true) {
        val ck = CellKey(key, bucket)
        cells[ck] = (cells[ck] ?: Cell(lastUpdated = at)).add(w, at, cfg, strong, countEvent, eventCounts[0])
        dirtyCells += ck
    }

    /** Мягкое «забывание» накопленных оценок (артисты, треки, теги; сильные дизлайки не трогаем) при смене вкуса: pos и neg *= [factor]. */
    fun forgetPositive(factor: Double) {
        for ((k, c) in cells.entries.toList()) {
            if (k.key == EVENTS_KEY || (c.pos <= 0.0 && c.neg <= 0.0)) continue
            cells[k] = c.copy(pos = c.pos * factor, neg = c.neg * factor); dirtyCells += k
        }
    }

    /**
     * Отменить ранее применённый положительный вес [w] (Unlike): уменьшает положительную часть ячеек, не создавая «минуса»
     * (затухание по событиям между лайком и отменой иначе оставило бы остаток).
     */
    fun revertWeight(artistKey: String, videoId: String, tags: Map<String, Float>, w: Double, at: Long, bucket: Int) {
        for (b in buckets(bucket)) {
            revertCell(CellKey("a:$artistKey", b), w, at)
            revertCell(CellKey("t:$videoId", b), w, at)
            for ((tag, tw) in tags) revertCell(CellKey("g:$tag", b), w * tw, at)
        }
    }

    private fun revertCell(ck: CellKey, w: Double, at: Long) {
        val c = cells[ck] ?: return
        val fresh = c.add(0.0, at, cfg, countEvent = false, evNow = eventCounts[0])
        cells[ck] = fresh.copy(pos = (fresh.pos - w).coerceAtLeast(0.0)); dirtyCells += ck
    }

    private fun shrinkPos(ck: CellKey, w: Double) {
        val c = cells[ck] ?: return
        if (c.pos <= 0.0) return
        cells[ck] = c.copy(pos = c.pos / (1.0 + cfg.skipPosShrink * kotlin.math.abs(w)))
    }

    /**
     * Применить вес [w] к артисту/треку/тегам трека в глобальной и контекстной корзине.
     * [tagFactor] масштабирует вклад в теги (дизлайк вычитает с ×2).
     */
    fun applyWeight(
        artistKey: String, videoId: String, tags: Map<String, Float>,
        w: Double, at: Long, bucket: Int, tagFactor: Double = 1.0, includeArtist: Boolean = true,
    ) {
        if (w == 0.0) return
        for (b in buckets(bucket)) {
            if (includeArtist) {
                // ошибка предсказания: пропуск артиста, который нравился, сокращает накопленное «+» (переобучение, дрейф вкуса)
                if (w < 0 && cfg.skipPosShrink > 0.0) shrinkPos(CellKey("a:$artistKey", b), w)
                addCell("a:$artistKey", b, w, at)
            }
            addCell("t:$videoId", b, w, at)
            for ((tag, tw) in tags) addCell("g:$tag", b, w * tw * tagFactor, at)
        }
        for (tag in tags.keys) tagKeys += tag
    }

    /** Добавить только к артисту (холодный старт, библиотека). */
    fun applyArtistWeight(artistKey: String, name: String, w: Double, at: Long, bucket: Int = 0, strong: Boolean = false) {
        for (b in buckets(bucket)) addCell("a:$artistKey", b, w, at, strong)
        touchArtist(artistKey, name)
    }

    /** Дополнительный сильный штраф артисту (дизлайк): отдельная часть с периодом 365 дней. */
    fun applyStrongArtistPenalty(artistKey: String, raw: Double, at: Long, bucket: Int) {
        for (b in buckets(bucket)) addCell("a:$artistKey", b, raw, at, strong = true)
    }

    fun registerEvent(bucket: Int, at: Long = 0) {
        for (b in buckets(bucket)) {
            eventCounts[b]++
            val ck = CellKey(EVENTS_KEY, b)
            cells[ck] = (cells[ck] ?: Cell()).copy(events = eventCounts[b], lastUpdated = maxOf(cells[ck]?.lastUpdated ?: 0L, at))
            dirtyCells += ck
        }
    }

    private fun buckets(bucket: Int): IntArray = if (bucket in 1..8) intArrayOf(0, bucket) else intArrayOf(0)

    private fun touchArtist(key: String, name: String): ArtistState {
        val a = artists[key] ?: ArtistState(name = name)
        val n = if (a.name.isEmpty() && name.isNotEmpty()) a.copy(name = name) else a
        artists[key] = n
        dirtyArtists += key
        return n
    }

    fun updateArtist(key: String, name: String, f: (ArtistState) -> ArtistState) {
        artists[key] = f(touchArtist(key, name))
        dirtyArtists += key
    }

    fun updateTrack(videoId: String, normKey: String, f: (TrackState) -> TrackState) {
        val t = tracks[videoId] ?: TrackState(normKey = normKey)
        tracks[videoId] = f(if (t.normKey.isEmpty() && normKey.isNotEmpty()) t.copy(normKey = normKey) else t)
        dirtyTracks += videoId
    }

    fun markPlayed(meta: TrackMeta, at: Long) {
        updateArtist(meta.artistKey, meta.artistName) { it.copy(plays = it.plays + 1, lastPlayedAt = at) }
        updateTrack(meta.videoId, meta.normKey) { it.copy(plays = it.plays + 1, lastPlayedAt = at) }
        normPlayed[meta.normKey] = at
    }

    fun banTrack(videoId: String, normKey: String, at: Long) {
        bans["t:$videoId"] = null
        bans["n:$normKey"] = null
        dirtyBans += "t:$videoId"; dirtyBans += "n:$normKey"
    }

    /** Бан только по videoId (метаданные трека неизвестны: статус «дизлайк» пришёл из YouTube раньше самого трека). */
    fun banVideo(videoId: String) {
        bans["t:$videoId"] = null
        dirtyBans += "t:$videoId"
    }

    fun unbanTrack(videoId: String, normKey: String) {
        bans.remove("t:$videoId"); bans.remove("n:$normKey")
        dirtyBans += "t:$videoId"; dirtyBans += "n:$normKey"
    }

    fun banArtist(key: String, name: String, at: Long) {
        updateArtist(key, name) { it.copy(dislikedAt = at) }
    }

    fun drainDirty(): ProfileDelta {
        val d = ProfileDelta(
            cells = dirtyCells.associateWith { cells.getValue(it) },
            artists = dirtyArtists.associateWith { artists.getValue(it) },
            tracks = dirtyTracks.associateWith { tracks.getValue(it) },
            bans = dirtyBans.filter { bans.containsKey(it) }.associateWith { bans[it] },
            removedBans = dirtyBans.filter { !bans.containsKey(it) }.toSet(),
        )
        dirtyCells.clear(); dirtyArtists.clear(); dirtyTracks.clear(); dirtyBans.clear()
        return d
    }

    // ───── чтение ─────

    private fun useCtx(bucket: Int): Boolean =
        bucket in 1..8 && totalEvents >= cfg.coldStartEvents && eventCounts[bucket] >= cfg.ctxMinEvents

    private fun norm(x: Double) = tanh(x / cfg.affinityScale)

    /** Сырое (ненормированное) значение: 0.7·global + 0.3·ctx, если контекстная корзина «созрела». */
    fun raw(key: String, bucket: Int, now: Long): Double {
        val g = cells[CellKey(key, 0)]?.value(now, cfg, eventCounts[0]) ?: 0.0
        if (!useCtx(bucket)) return g
        val c = cells[CellKey(key, bucket)] ?: return g
        return cfg.ctxGlobalShare * g + (1 - cfg.ctxGlobalShare) * c.value(now, cfg, eventCounts[0])
    }

    fun artistAffinity(artistKey: String, bucket: Int, now: Long): Double = norm(raw("a:$artistKey", bucket, now))
    /** Сырое (ненормированное) значение сигнала по треку с затуханием; для графа радио. */
    fun trackRaw(videoId: String, now: Long): Double = cells[CellKey("t:$videoId", 0)]?.value(now, cfg, eventCounts[0]) ?: 0.0
    /** То же с быстрым (по событиям) затуханием: «что нравилось недавно» — для графа радио, где важна свежесть. */
    fun trackRawRecent(videoId: String, now: Long, halfLifeEvents: Double): Double =
        cells[CellKey("t:$videoId", 0)]?.value(now, cfg, eventCounts[0], halfLifeEvents, halfLifeEvents) ?: 0.0
    fun trackAffinity(videoId: String, now: Long): Double = norm(cells[CellKey("t:$videoId", 0)]?.value(now, cfg, eventCounts[0]) ?: 0.0)
    fun tagAffinity(tag: String, bucket: Int, now: Long): Double = norm(raw("g:$tag", bucket, now))

    /** Вектор вкуса: нормированные аффинити тегов (со знаком), без почти нулевых. */
    fun tasteVec(bucket: Int, now: Long): Map<String, Float> {
        val out = HashMap<String, Float>(tagKeys.size)
        for (t in tagKeys) {
            val v = tagAffinity(t, bucket, now)
            if (kotlin.math.abs(v) > 0.02) out[t] = v.toFloat()
        }
        return out
    }

    fun artistState(key: String): ArtistState? = artists[key]
    fun trackState(videoId: String): TrackState? = tracks[videoId]
    fun artistPlays(key: String): Int = artists[key]?.plays ?: 0
    fun artistLiked(key: String): Boolean = (artists[key]?.likedTracks ?: 0) > 0
    fun trackPlays(videoId: String): Int = tracks[videoId]?.plays ?: 0
    fun isLiked(videoId: String): Boolean = tracks[videoId]?.liked == true
    fun likedTrackIds(): List<String> = tracks.filterValues { it.liked }.keys.toList()

    fun isTrackBanned(videoId: String, normKey: String, now: Long): Boolean {
        for (k in arrayOf("t:$videoId", "n:$normKey")) {
            if (bans.containsKey(k)) {
                val until = bans[k]
                if (until == null || until > now) return true
            }
        }
        return false
    }

    fun isArtistBanned(key: String, now: Long): Boolean {
        val at = artists[key]?.dislikedAt ?: return false
        return now - at < cfg.banArtistDays * DAY_MS
    }

    /** Последнее воспроизведение (по videoId или по версии того же трека). */
    fun lastPlayedAt(videoId: String, normKey: String): Long? {
        val a = tracks[videoId]?.lastPlayedAt
        val b = normPlayed[normKey]
        return if (a == null) b else if (b == null) a else max(a, b)
    }

    /** Лучшие треки по положительному аффинити (для радио-сидов и «библиотеки»). */
    fun topTracks(n: Int, now: Long, minAffinity: Double = 0.15): List<String> =
        tracks.keys.map { it to trackAffinity(it, now) }.filter { it.second >= minAffinity }
            .sortedByDescending { it.second }.take(n).map { it.first }

    fun topArtists(n: Int, now: Long, min: Double = 0.1): List<Pair<String, Double>> =
        artists.keys.map { it to artistAffinity(it, 0, now) }.filter { it.second >= min }
            .sortedByDescending { it.second }.take(n)

    fun knownArtists(): Set<String> = artists.keys

    /** Недавно дослушанные треки (дослушиваний больше, чем пропусков), свежие первыми — сиды радио «дослушанного». */
    fun recentCompleted(n: Int, since: Long): List<String> =
        tracks.entries.filter { (_, t) -> t.completions > 0 && t.completions >= t.skips && (t.lastPlayedAt ?: 0L) >= since }
            .sortedByDescending { it.value.lastPlayedAt ?: 0L }.take(n).map { it.key }

    /** Многократно дослушанное ([min] раз и больше, чаще, чем пропущенное) — вкус пользователя, у которого мало лайков. */
    fun frequentlyCompleted(min: Int): List<String> =
        tracks.entries.filter { (_, t) -> !t.liked && t.skips < maxOf(t.completions, t.plays) && (t.completions >= min || t.imported && t.plays >= min) }
            // детерминированно: чаще дослушанное, затем свежее, затем по id — при малом числе лайков это и есть вкус
            .sortedWith(compareByDescending<Map.Entry<String, TrackState>> { maxOf(it.value.completions, if (it.value.imported) it.value.plays else 0) }
                .thenByDescending { it.value.lastPlayedAt ?: 0L }.thenBy { it.key })
            .map { it.key }

    /** Баны треков (дизлайки) — переживают сброс статистики волны: дизлайк — явное слово пользователя, а не статистика. */
    fun trackBans(): Map<String, Long?> = bans.filterKeys { it.startsWith("t:") || it.startsWith("n:") }

    fun restoreBans(saved: Map<String, Long?>) {
        for ((k, v) in saved) { bans[k] = v; dirtyBans += k }
    }

    companion object {
        const val EVENTS_KEY = "m:events"
    }
}

/** Язык артиста по голосованию его треков (2.2, «артист-уровень»). Только в памяти. */
class ArtistLangIndex {
    private val ru = HashMap<String, Int>()
    private val other = HashMap<String, Int>()
    private val seen = HashMap<String, MutableSet<String>>()

    /** Учитывает только уверенные оценки по скрипту (кириллица или нелатинский скрипт). */
    fun observe(meta: TrackMeta) {
        val key = meta.artistKey
        val set = seen.getOrPut(key) { HashSet() }
        if (!set.add(meta.videoId)) return
        val scriptEntries = meta.tagEntries.filter { it.source == TagSource.SCRIPT }
        if (scriptEntries.any { it.tag == Tags.LANG_RU }) ru.merge(key, 1, Int::plus)
        else if (scriptEntries.any { it.tag != Tags.LANG_FOREIGN } || scriptEntries.any { it.weight >= 0.4f && it.tag == Tags.LANG_FOREIGN }) {
            // латиница тоже голос «не-русский» — но только если у артиста нет русских голосов
            other.merge(key, 1, Int::plus)
        }
    }

    fun hint(artistKey: String): String? {
        val r = ru[artistKey] ?: 0
        val o = other[artistKey] ?: 0
        val n = r + o
        if (n < 2) return null
        return when {
            r.toDouble() / n >= 0.65 -> "ru"
            o.toDouble() / n >= 0.65 -> "foreign"
            else -> null
        }
    }
}

/**
 * Теги артиста (жанр/настроение/занятие) по размеченным трекам: жанр — свойство артиста, поэтому разметка одного
 * трека (например, попадание в плейлист категории) переносится на остальные его треки с весом [factor].
 * Только в памяти; пул перетегируется при изменении [version].
 */
class ArtistTagIndex(private val factor: Double) {
    private class Acc { var n = 0; val sum = HashMap<String, Float>(); val seen = HashSet<String>() }
    private val acc = HashMap<String, Acc>()
    var version = 0
        private set

    fun observe(meta: TrackMeta) {
        val direct = meta.tagEntries.filter { it.source == TagSource.MOOD_PL && Tags.isPropagatable(it.tag) && it.tag != Tags.INSTRUMENTAL }
        if (direct.isEmpty()) return
        val a = acc.getOrPut(meta.artistKey) { Acc() }
        if (!a.seen.add(meta.videoId)) return
        a.n++
        for (e in direct) a.sum.merge(e.tag, e.weight, Float::plus)
        version++
    }

    /** Усреднённые по размеченным трекам артиста теги × [factor]. */
    fun hint(artistKey: String): Map<String, Float> {
        val a = acc[artistKey] ?: return emptyMap()
        val f = factor.toFloat()
        return a.sum.mapValues { (it.value / a.n * f).coerceAtMost(1f) }.filterValues { it >= 0.1f }
    }

    fun apply(meta: TrackMeta): TrackMeta {
        val hint = hint(meta.artistKey)
        val base = meta.tagEntries.filter { it.source != TagSource.ARTIST_PROP }
        val have = base.map { it.tag }.toHashSet()
        val extra = hint.filterKeys { it !in have }.map { (t, w) -> TagEntry(t, TagSource.ARTIST_PROP, w) }
        val old = meta.tagEntries.count { it.source == TagSource.ARTIST_PROP }
        if (extra.isEmpty() && old == 0) return meta
        val next = meta.tagEntries.filter { it.source != TagSource.ARTIST_PROP } + extra
        return if (next == meta.tagEntries) meta else meta.copy(tagEntries = next)
    }
}
