package com.volna.music.desktop.data

import com.volna.music.player.TrackDto
import com.volna.music.wave.core.ArtistState
import com.volna.music.wave.core.Candidate
import com.volna.music.wave.core.Cell
import com.volna.music.wave.core.CellKey
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.core.ProfileSnapshot
import com.volna.music.wave.core.TagEntry
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.core.TrackState
import com.volna.music.wave.store.SessionSnapshot
import com.volna.music.wave.store.StoredEvent
import com.volna.music.wave.store.StoredMoodCategory
import com.volna.music.wave.store.WaveStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Хранилище «Волны» для desktop вместо Room: профиль вкуса, события, мета-данные треков, граф радио, настройки и сессия
 * лежат в одном JSON-файле ([file]); запись атомарная и отложенная (изменения копятся не дольше [saveDelayMs]).
 * Кандидаты в пуле не сохраняются (восстановимы из сети). Повреждённый файл откладывается в сторону, профиль начинается заново.
 */
class FileWaveStore(
    private val file: File,
    private val log: (String) -> Unit = {},
    private val saveDelayMs: Long = 2_000L,
    private val maxEvents: Int = 20_000,
    private val maxMetas: Int = 6_000,
) : WaveStore, AutoCloseable {
    @Serializable private class CellDto(val key: String = "", val bucket: Int = 0, val pos: Double = 0.0, val neg: Double = 0.0, val strongNeg: Double = 0.0, val lastUpdated: Long = 0L, val events: Int = 0, val evStamp: Int = 0)
    @Serializable private class ArtistDto(val id: String = "", val name: String = "", val plays: Int = 0, val likedTracks: Int = 0, val dislikeCount: Int = 0, val dislikedAt: Long? = null, val lastPlayedAt: Long? = null, val libraryImported: Boolean = false)
    @Serializable private class TrackStateDto(val id: String = "", val normKey: String = "", val plays: Int = 0, val completions: Int = 0, val skips: Int = 0, val liked: Boolean = false, val lastPlayedAt: Long? = null, val imported: Boolean = false)
    @Serializable private class BanDto(val key: String = "", val until: Long? = null)
    @Serializable private class EventDto(val v: String = "", val a: String? = null, val at: Long = 0L, val pm: Long = 0L, val dm: Long = 0L, val t: String = "", val s: String = "", val src: String = "", val sh: Int = 0, val cb: Int = 0, val ss: Int = 0)
    @Serializable private class TagDto(val tag: String = "", val source: String = "", val weight: Float = 0f)
    @Serializable private class MetaDto(
        val track: TrackDto? = null, val artistKey: String = "", val artistName: String = "", val albumId: String? = null, val normKey: String = "", val year: Int? = null,
        val tags: List<TagDto> = emptyList(), val isRemix: Boolean = false, val isLive: Boolean = false, val fetchedAt: Long = 0L,
    )
    @Serializable private class EdgeDto(val seed: String = "", val at: Long = 0L, val ids: List<String> = emptyList())
    @Serializable private class MoodDto(val params: String = "", val browseId: String = "", val title: String = "", val kind: String = "", val tag: String = "", val syncedAt: Long = 0L)
    @Serializable private class SessionDto(
        val id: String = "", val startedAt: Long = 0L, val activity: String? = null, val character: String? = null, val mood: String? = null, val language: String? = null,
        val seedType: String? = null, val seedId: String? = null, val sessionVec: Map<String, Float> = emptyMap(), val avoidTags: Map<String, Int> = emptyMap(),
        val skipStreak: Int = 0, val temperature: Float = 0f, val srcBoost: Map<String, Double> = emptyMap(), val queue: List<String> = emptyList(),
    )
    @Serializable private class FileDto(
        val cells: List<CellDto> = emptyList(), val artists: List<ArtistDto> = emptyList(), val tracks: List<TrackStateDto> = emptyList(),
        val bans: List<BanDto> = emptyList(), val events: List<EventDto> = emptyList(), val metas: List<MetaDto> = emptyList(),
        val edges: List<EdgeDto> = emptyList(), val moods: List<MoodDto> = emptyList(), val kv: Map<String, String> = emptyMap(),
        val session: SessionDto? = null,
    )

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val lock = Any()

    /**
     * Файл другой версии не должен считаться повреждённым: неизвестные поля игнорируются, отсутствующие берут значения по умолчанию,
     * а запись, которую не удалось разобрать, пропускается (теряется одна запись, а не весь профиль). Отложенным в сторону
     * файл становится, только если это вообще не JSON-объект.
     */
    private fun parseTolerant(text: String): FileDto {
        val root = json.parseToJsonElement(text).jsonObject
        fun <T> list(key: String, ser: kotlinx.serialization.KSerializer<T>): List<T> =
            (root[key] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { runCatching { json.decodeFromJsonElement(ser, it) }.getOrNull() }.orEmpty()
        return FileDto(
            cells = list("cells", CellDto.serializer()), artists = list("artists", ArtistDto.serializer()), tracks = list("tracks", TrackStateDto.serializer()),
            bans = list("bans", BanDto.serializer()), events = list("events", EventDto.serializer()), metas = list("metas", MetaDto.serializer()),
            edges = list("edges", EdgeDto.serializer()), moods = list("moods", MoodDto.serializer()),
            kv = runCatching { json.decodeFromJsonElement(kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.serializer<String>(), kotlinx.serialization.serializer<String>()), root["kv"] ?: kotlinx.serialization.json.JsonObject(emptyMap())) }.getOrDefault(emptyMap()),
            session = root["session"]?.let { runCatching { json.decodeFromJsonElement(SessionDto.serializer(), it) }.getOrNull() },
        )
    }

    private val cells = HashMap<CellKey, Cell>()
    private val artists = HashMap<String, ArtistState>()
    private val tracks = HashMap<String, TrackState>()
    private val bans = HashMap<String, Long?>()
    private val events = ArrayList<StoredEvent>()
    private val metas = object : LinkedHashMap<String, TrackMeta>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackMeta>?) = size > maxMetas
    }
    private val candidates = HashMap<String, Candidate>()
    private val edges = LinkedHashMap<String, Pair<Long, List<String>>>()
    private var moods: List<StoredMoodCategory> = emptyList()
    private val kv = HashMap<String, String>()
    private var session: SessionSnapshot? = null

    private var dirty = false
    private var closed = false
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lyra-wave-writer").apply { isDaemon = true } }
    private var scheduled: ScheduledFuture<*>? = null

    init { SafeFiles.cleanStaleTemps(file); load() }

    private fun load() {
        val dto = SafeFiles.readParsed(file, log) { parseTolerant(it) } ?: return
        synchronized(lock) {
            dto.cells.forEach { cells[CellKey(it.key, it.bucket)] = Cell(it.pos, it.neg, it.strongNeg, it.lastUpdated, it.events, it.evStamp) }
            dto.artists.forEach { artists[it.id] = ArtistState(it.name, it.plays, it.likedTracks, it.dislikeCount, it.dislikedAt, it.lastPlayedAt, it.libraryImported) }
            dto.tracks.forEach { tracks[it.id] = TrackState(it.normKey, it.plays, it.completions, it.skips, it.liked, it.lastPlayedAt, it.imported) }
            dto.bans.forEach { bans[it.key] = it.until }
            dto.events.forEach { events += StoredEvent(it.v, it.a, it.at, it.pm, it.dm, it.t, it.s, it.src, it.sh, it.cb, it.ss) }
            dto.metas.forEach { m ->
                val tr = m.track ?: return@forEach
                val meta = TrackMeta(tr.toTrack(), m.artistKey, m.artistName, m.albumId, m.normKey, m.year, m.tags.map { TagEntry(it.tag, it.source, it.weight) }, m.isRemix, m.isLive, m.fetchedAt)
                metas[meta.videoId] = meta
            }
            dto.edges.forEach { edges[it.seed] = it.at to it.ids }
            moods = dto.moods.map { StoredMoodCategory(it.params, it.browseId, it.title, it.kind, it.tag, it.syncedAt) }
            kv.putAll(dto.kv)
            session = dto.session?.let { SessionSnapshot(it.id, it.startedAt, it.activity, it.character, it.mood, it.language, it.seedType, it.seedId, it.sessionVec, it.avoidTags, it.skipStreak, it.temperature, it.srcBoost, it.queue) }
        }
    }

    private fun touch() {
        dirty = true
        if (!closed && scheduled?.isDone != false) scheduled = writer.schedule({ flush() }, saveDelayMs, TimeUnit.MILLISECONDS)
    }

    private fun snapshot(): FileDto = FileDto(
        cells = cells.map { (k, c) -> CellDto(k.key, k.bucket, c.pos, c.neg, c.strongNeg, c.lastUpdated, c.events, c.evStamp) },
        artists = artists.map { (id, a) -> ArtistDto(id, a.name, a.plays, a.likedTracks, a.dislikeCount, a.dislikedAt, a.lastPlayedAt, a.libraryImported) },
        tracks = tracks.map { (id, t) -> TrackStateDto(id, t.normKey, t.plays, t.completions, t.skips, t.liked, t.lastPlayedAt, t.imported) },
        bans = bans.map { (k, u) -> BanDto(k, u) },
        events = events.takeLast(maxEvents).map { EventDto(it.videoId, it.artistKey, it.startedAt, it.playedMs, it.durationMs, it.type, it.sessionId, it.source, it.settingsHash, it.ctxBucket, it.skipStreak) },
        metas = metas.values.map { m -> MetaDto(TrackDto.of(m.track), m.artistKey, m.artistName, m.albumId, m.normKey, m.year, m.tagEntries.map { TagDto(it.tag, it.source, it.weight) }, m.isRemix, m.isLive, m.fetchedAt) },
        edges = edges.map { (k, v) -> EdgeDto(k, v.first, v.second) },
        moods = moods.map { MoodDto(it.params, it.browseId, it.title, it.kind, it.tag, it.syncedAt) },
        kv = HashMap(kv),
        session = session?.let { SessionDto(it.id, it.startedAt, it.activity, it.character, it.mood, it.language, it.seedType, it.seedId, it.sessionVec, it.avoidTags, it.skipStreak, it.temperature, it.srcBoost, it.queue) },
    )

    /** Записать накопленное сейчас. */
    fun flush() {
        val text: String
        synchronized(lock) {
            if (!dirty) return
            dirty = false
            text = json.encodeToString(FileDto.serializer(), snapshot())
        }
        try { SafeFiles.writeAtomic(file, text) } catch (e: Exception) {
            synchronized(lock) { dirty = true }
            log("волна: не удалось записать профиль (${e.javaClass.simpleName})")
        }
    }

    override fun close() {
        synchronized(lock) { closed = true }
        flush()
        writer.shutdown()
    }

    override suspend fun loadProfile(): ProfileSnapshot = synchronized(lock) { ProfileSnapshot(HashMap(cells), HashMap(artists), HashMap(tracks), HashMap(bans)) }

    override suspend fun saveProfileDelta(delta: ProfileDelta) = synchronized(lock) {
        if (delta.isEmpty) return@synchronized
        cells.putAll(delta.cells); artists.putAll(delta.artists); tracks.putAll(delta.tracks); bans.putAll(delta.bans)
        for (k in delta.removedBans) bans.remove(k)
        touch()
    }

    override suspend fun clearProfile() = synchronized(lock) {
        cells.clear(); artists.clear(); tracks.clear(); bans.clear(); events.clear(); session = null
        touch()
    }

    override suspend fun appendEvent(e: StoredEvent) = synchronized(lock) {
        events += e
        if (events.size > maxEvents + 2_000) events.subList(0, events.size - maxEvents).clear()
        touch()
    }

    override suspend fun pruneEvents(olderThan: Long) = synchronized(lock) { if (events.removeAll { it.startedAt < olderThan }) touch() }

    override suspend fun saveMetas(metas: Collection<TrackMeta>) = synchronized(lock) {
        for (m in metas) this.metas[m.videoId] = m
        if (metas.isNotEmpty()) touch()
    }

    override suspend fun loadMetas(ids: Collection<String>): Map<String, TrackMeta> = synchronized(lock) { ids.mapNotNull { id -> metas[id]?.let { id to it } }.toMap() }

    // кандидаты живут только в памяти процесса (в файл не пишутся)
    override suspend fun saveCandidates(list: Collection<Candidate>) = synchronized(lock) {
        for (c in list) { candidates[c.videoId] = c; metas[c.videoId] = c.meta }
        if (list.isNotEmpty()) touch()
    }
    override suspend fun loadCandidates(minFetchedAt: Long): List<Candidate> = synchronized(lock) { candidates.values.filter { it.fetchedAt >= minFetchedAt } }
    override suspend fun pruneCandidates(olderThan: Long) = synchronized(lock) { candidates.values.removeAll { it.fetchedAt < olderThan }; Unit }

    override suspend fun saveRadioEdges(lists: Map<String, List<String>>, at: Long) = synchronized(lock) {
        for ((k, v) in lists) edges[k] = at to v
        if (lists.isNotEmpty()) touch()
    }
    override suspend fun loadRadioEdges(minAt: Long): Map<String, List<String>> = synchronized(lock) { edges.filter { it.value.first >= minAt }.mapValues { it.value.second } }
    override suspend fun pruneRadioEdges(olderThan: Long) = synchronized(lock) { if (edges.values.removeAll { it.first < olderThan }) touch() }

    override suspend fun saveSession(s: SessionSnapshot) = synchronized(lock) { session = s; touch() }

    override suspend fun loadMoodCategories(): List<StoredMoodCategory> = synchronized(lock) { moods.toList() }
    override suspend fun saveMoodCategories(list: List<StoredMoodCategory>) = synchronized(lock) { moods = list.toList(); touch() }

    override suspend fun getKv(key: String): String? = synchronized(lock) { kv[key] }
    override suspend fun setKv(key: String, value: String?) = synchronized(lock) { if (value == null) kv.remove(key) else kv[key] = value; touch() }
}
