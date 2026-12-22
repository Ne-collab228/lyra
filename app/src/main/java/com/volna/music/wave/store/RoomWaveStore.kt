package com.volna.music.wave.store

import androidx.room.withTransaction
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.wave.core.ArtistState
import com.volna.music.wave.core.Candidate
import com.volna.music.wave.core.CandSource
import com.volna.music.wave.core.Cell
import com.volna.music.wave.core.CellKey
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.core.ProfileSnapshot
import com.volna.music.wave.core.TagEntry
import com.volna.music.wave.core.TagHeuristics
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.core.TrackState
import com.volna.music.wave.core.Tags
import com.volna.music.wave.db.*
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomWaveStore @Inject constructor(private val db: WaveDatabase) : WaveStore {
    private val dao get() = db.dao()
    private val json = Json

    override suspend fun loadProfile(): ProfileSnapshot {
        val cells = dao.allAffinity().associate { CellKey(it.key, it.ctxBucket) to Cell(it.pos, it.neg, it.strongNeg, it.lastUpdated, it.events, it.evStamp) }
        val artists = dao.allArtists().associate {
            it.artistId to ArtistState(it.name, it.playCount, it.likedTracks, it.dislikeCount, it.dislikedAt, it.lastPlayedAt, it.libraryImported)
        }
        val tracks = dao.allTrackStats().associate {
            it.videoId to TrackState(it.normKey, it.plays, it.completions, it.skips, it.liked, it.lastPlayedAt, it.imported)
        }
        val bans = dao.allBans().associate { it.key to it.until }
        return ProfileSnapshot(cells, artists, tracks, bans)
    }

    override suspend fun saveProfileDelta(delta: ProfileDelta) {
        if (delta.isEmpty) return
        val now = System.currentTimeMillis()
        db.withTransaction {
            dao.upsertAffinity(delta.cells.map { (k, c) -> AffinityEntity(k.key, k.bucket, c.pos, c.neg, c.strongNeg, c.lastUpdated, c.events, c.evStamp) })
            dao.upsertArtists(delta.artists.map { (id, a) -> ArtistEntity(id, a.name, null, a.plays, a.likedTracks, a.dislikeCount, a.dislikedAt, a.lastPlayedAt, a.libraryImported) })
            dao.upsertTrackStats(delta.tracks.map { (id, t) -> TrackStatEntity(id, t.normKey, t.plays, t.completions, t.skips, t.liked, t.lastPlayedAt, t.imported) })
            dao.upsertBans(delta.bans.map { (k, until) -> BanEntity(k, until, now) })
            if (delta.removedBans.isNotEmpty()) dao.deleteBans(delta.removedBans.toList())
        }
    }

    override suspend fun clearProfile() {
        db.withTransaction {
            dao.clearAffinity(); dao.clearArtists(); dao.clearTrackStats(); dao.clearBans()
            dao.clearEvents(); dao.clearQueue(); dao.clearSessions()
        }
    }

    override suspend fun appendEvent(e: StoredEvent) {
        dao.insertEvent(PlayEventEntity(0, e.videoId, e.artistKey, e.startedAt, e.playedMs, e.durationMs, e.type, e.sessionId, e.source, e.settingsHash, e.ctxBucket, e.skipStreak))
    }

    override suspend fun pruneEvents(olderThan: Long) = dao.pruneEvents(olderThan)

    override suspend fun saveMetas(metas: Collection<TrackMeta>) {
        if (metas.isEmpty()) return
        db.withTransaction {
            for (chunk in metas.chunked(300)) {
                dao.upsertTracks(chunk.map(::toEntity))
                dao.deleteTagsFor(chunk.map { it.videoId })
                dao.insertTags(chunk.flatMap { m -> m.tagEntries.map { TrackTagEntity(m.videoId, it.tag, it.source, it.weight, m.fetchedAt) } })
            }
        }
    }

    override suspend fun loadMetas(ids: Collection<String>): Map<String, TrackMeta> {
        val out = HashMap<String, TrackMeta>()
        for (chunk in ids.distinct().chunked(500)) {
            val tracks = dao.tracks(chunk)
            val tags = dao.tagsFor(chunk).groupBy { it.videoId }
            for (t in tracks) out[t.videoId] = toMeta(t, tags[t.videoId].orEmpty())
        }
        return out
    }

    override suspend fun saveCandidates(list: Collection<Candidate>) {
        if (list.isEmpty()) return
        saveMetas(list.map { it.meta })
        dao.upsertCandidates(list.map { CandidateEntity(it.videoId, it.source.name, it.seedKey, it.fetchedAt, "", it.prior, it.seedOrder) })
    }

    override suspend fun loadCandidates(minFetchedAt: Long): List<Candidate> {
        val rows = dao.candidates(minFetchedAt)
        if (rows.isEmpty()) return emptyList()
        val metas = loadMetas(rows.map { it.videoId })
        return rows.mapNotNull { r ->
            val m = metas[r.videoId] ?: return@mapNotNull null
            val src = runCatching { CandSource.valueOf(r.source) }.getOrNull() ?: return@mapNotNull null
            Candidate(m, src, r.seedKey, r.fetchedAt, r.priorScore, r.seedOrder)
        }
    }

    override suspend fun pruneCandidates(olderThan: Long) {
        dao.pruneCandidates(olderThan)
        dao.pruneTracks(olderThan)
        dao.pruneOrphanTags()
    }

    override suspend fun saveRadioEdges(lists: Map<String, List<String>>, at: Long) {
        if (lists.isEmpty()) return
        db.withTransaction {
            for (chunk in lists.keys.chunked(400)) dao.deleteEdgesOf(chunk)
            dao.insertEdges(lists.flatMap { (seed, ns) -> ns.mapIndexed { i, n -> RadioEdgeEntity(seed, n, i, at) } })
        }
    }

    override suspend fun loadRadioEdges(minAt: Long): Map<String, List<String>> =
        dao.edges(minAt).groupBy({ it.seedId }, { it.neighborId })

    override suspend fun loadRadioLists(minAt: Long, maxRank: Int): List<Pair<String, List<String>>> =
        dao.edgesRecent(minAt, maxRank).groupBy({ it.seedId }, { it.neighborId }).toList()

    override suspend fun pruneRadioEdges(olderThan: Long) = dao.pruneEdges(olderThan)

    override suspend fun saveSession(s: SessionSnapshot) {
        db.withTransaction {
            dao.upsertSession(
                WaveSessionEntity(
                    s.id, s.startedAt, s.activity, s.character, s.mood, s.language, s.seedType, s.seedId,
                    json.encodeToString(MapSerializer(String.serializer(), Float.serializer()), s.sessionVec),
                    json.encodeToString(MapSerializer(String.serializer(), Int.serializer()), s.avoidTags),
                    s.skipStreak, s.temperature,
                    json.encodeToString(MapSerializer(String.serializer(), Double.serializer()), s.srcBoost),
                ),
            )
            dao.clearQueueOf(s.id)
            dao.insertQueue(s.queue.mapIndexed { i, id -> QueueItemEntity(s.id, i, id, "", false, 0f) })
        }
    }

    override suspend fun loadMoodCategories(): List<StoredMoodCategory> =
        dao.moodCategories().map { StoredMoodCategory(it.params, it.browseId, it.title, it.kind, it.tag, it.syncedAt) }

    override suspend fun saveMoodCategories(list: List<StoredMoodCategory>) {
        db.withTransaction {
            dao.clearMoodCategories()
            dao.insertMoodCategories(list.map { MoodCategoryEntity(it.params, it.browseId, it.title, it.kind, it.tag, it.syncedAt) })
        }
    }

    override suspend fun getKv(key: String): String? = dao.kvGet(key)
    override suspend fun setKv(key: String, value: String?) { if (value == null) dao.kvDelete(key) else dao.kvSet(KvEntity(key, value)) }

    // ───── преобразования ─────

    private fun toEntity(m: TrackMeta): TrackEntity {
        val t = m.track
        val lang = m.tags.filterKeys { it.startsWith("lang:") && it != Tags.LANG_FOREIGN }.maxByOrNull { it.value }
        return TrackEntity(
            videoId = t.videoId, title = t.title,
            artistId = t.artists.firstOrNull()?.id, artistName = m.artistName,
            artistsRaw = t.artists.joinToString("\u0002") { (it.id ?: "") + "\u0001" + it.name },
            albumId = t.album?.id, albumName = t.album?.title, durationMs = t.durationMs ?: 0, year = m.year,
            thumbnailUrl = t.thumbnailUrl, isVideo = t.isVideo,
            lang = lang?.key?.removePrefix("lang:"), langConf = lang?.value ?: 0f, instrumental = m.instrumental,
            isRemix = m.isRemix, isLive = m.isLive, explicit = t.isExplicit, normKey = m.normKey, fetchedAt = m.fetchedAt,
        )
    }

    private fun toMeta(e: TrackEntity, tags: List<TrackTagEntity>): TrackMeta {
        val artists = if (e.artistsRaw.isEmpty()) emptyList() else e.artistsRaw.split("\u0002").map {
            val (id, name) = it.split("\u0001", limit = 2).let { p -> p[0] to p.getOrElse(1) { "" } }
            ArtistRef(id.ifEmpty { null }, name)
        }
        val track = Track(
            videoId = e.videoId, title = e.title, artists = artists,
            album = e.albumId?.let { AlbumRef(it, e.albumName ?: "") },
            durationMs = e.durationMs.takeIf { it > 0 }, thumbnailUrl = e.thumbnailUrl, isExplicit = e.explicit, isVideo = e.isVideo,
        )
        return TrackMeta(
            track = track, artistKey = TagHeuristics.artistKeyOf(track), artistName = e.artistName, albumId = e.albumId,
            normKey = e.normKey, year = e.year, tagEntries = tags.map { TagEntry(it.tag, it.source, it.weight) },
            isRemix = e.isRemix, isLive = e.isLive, fetchedAt = e.fetchedAt,
        )
    }
}
