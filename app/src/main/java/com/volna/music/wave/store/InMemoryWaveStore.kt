package com.volna.music.wave.store

import com.volna.music.wave.core.Candidate
import com.volna.music.wave.core.Cell
import com.volna.music.wave.core.CellKey
import com.volna.music.wave.core.ArtistState
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.core.ProfileSnapshot
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.core.TrackState

/** Хранилище в памяти: для тестов, симуляции и как запасной вариант. */
class InMemoryWaveStore : WaveStore {
    private val cells = HashMap<CellKey, Cell>()
    private val artists = HashMap<String, ArtistState>()
    private val tracks = HashMap<String, TrackState>()
    private val bans = HashMap<String, Long?>()
    val events = ArrayList<StoredEvent>()
    private val metas = HashMap<String, TrackMeta>()
    private val candidates = HashMap<String, Candidate>()
    private val moods = ArrayList<StoredMoodCategory>()
    private val kv = HashMap<String, String>()
    var lastSession: SessionSnapshot? = null

    override suspend fun loadProfile() = ProfileSnapshot(HashMap(cells), HashMap(artists), HashMap(tracks), HashMap(bans))

    override suspend fun saveProfileDelta(delta: ProfileDelta) {
        cells.putAll(delta.cells); artists.putAll(delta.artists); tracks.putAll(delta.tracks)
        bans.putAll(delta.bans)
        for (k in delta.removedBans) bans.remove(k)
    }

    override suspend fun clearProfile() {
        cells.clear(); artists.clear(); tracks.clear(); bans.clear(); events.clear()
    }

    override suspend fun appendEvent(e: StoredEvent) { events += e }
    override suspend fun pruneEvents(olderThan: Long) { events.removeAll { it.startedAt < olderThan } }

    override suspend fun saveMetas(metas: Collection<TrackMeta>) { for (m in metas) this.metas[m.videoId] = m }
    override suspend fun loadMetas(ids: Collection<String>): Map<String, TrackMeta> = ids.mapNotNull { id -> metas[id]?.let { id to it } }.toMap()

    override suspend fun saveCandidates(list: Collection<Candidate>) { for (c in list) { candidates[c.videoId] = c; metas[c.videoId] = c.meta } }
    override suspend fun loadCandidates(minFetchedAt: Long): List<Candidate> = candidates.values.filter { it.fetchedAt >= minFetchedAt }
    override suspend fun pruneCandidates(olderThan: Long) { candidates.values.removeAll { it.fetchedAt < olderThan } }

    private val edges = LinkedHashMap<String, Pair<Long, List<String>>>()
    override suspend fun saveRadioEdges(lists: Map<String, List<String>>, at: Long) { for ((k, v) in lists) edges[k] = at to v }
    override suspend fun loadRadioEdges(minAt: Long): Map<String, List<String>> = edges.filter { it.value.first >= minAt }.mapValues { it.value.second }
    override suspend fun loadRadioLists(minAt: Long, maxRank: Int): List<Pair<String, List<String>>> =
        edges.entries.filter { it.value.first >= minAt }.sortedBy { it.value.first }.map { it.key to it.value.second.take(maxRank) }
    override suspend fun pruneRadioEdges(olderThan: Long) { edges.values.removeAll { it.first < olderThan } }

    override suspend fun saveSession(s: SessionSnapshot) { lastSession = s }

    override suspend fun loadMoodCategories(): List<StoredMoodCategory> = moods.toList()
    override suspend fun saveMoodCategories(list: List<StoredMoodCategory>) { moods.clear(); moods.addAll(list) }

    override suspend fun getKv(key: String): String? = kv[key]
    override suspend fun setKv(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }
}
