package com.volna.music.wave.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface WaveDao {
    // профиль
    @Query("SELECT * FROM affinity") suspend fun allAffinity(): List<AffinityEntity>
    @Query("SELECT * FROM artist") suspend fun allArtists(): List<ArtistEntity>
    @Query("SELECT * FROM track_stat") suspend fun allTrackStats(): List<TrackStatEntity>
    @Query("SELECT * FROM ban") suspend fun allBans(): List<BanEntity>

    @Upsert suspend fun upsertAffinity(list: List<AffinityEntity>)
    @Upsert suspend fun upsertArtists(list: List<ArtistEntity>)
    @Upsert suspend fun upsertTrackStats(list: List<TrackStatEntity>)
    @Upsert suspend fun upsertBans(list: List<BanEntity>)
    @Query("DELETE FROM ban WHERE `key` IN (:keys)") suspend fun deleteBans(keys: List<String>)

    @Query("DELETE FROM affinity") suspend fun clearAffinity()
    @Query("DELETE FROM artist") suspend fun clearArtists()
    @Query("DELETE FROM track_stat") suspend fun clearTrackStats()
    @Query("DELETE FROM ban") suspend fun clearBans()
    @Query("DELETE FROM play_event") suspend fun clearEvents()
    @Query("DELETE FROM queue_item") suspend fun clearQueue()
    @Query("DELETE FROM wave_session") suspend fun clearSessions()

    // события
    @Insert suspend fun insertEvent(e: PlayEventEntity)
    @Query("DELETE FROM play_event WHERE startedAt < :olderThan") suspend fun pruneEvents(olderThan: Long)

    // треки и теги
    @Upsert suspend fun upsertTracks(list: List<TrackEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertTags(list: List<TrackTagEntity>)
    @Query("DELETE FROM track_tag WHERE videoId IN (:ids)") suspend fun deleteTagsFor(ids: List<String>)
    @Query("SELECT * FROM track WHERE videoId IN (:ids)") suspend fun tracks(ids: List<String>): List<TrackEntity>
    @Query("SELECT * FROM track_tag WHERE videoId IN (:ids)") suspend fun tagsFor(ids: List<String>): List<TrackTagEntity>

    // кандидаты
    @Upsert suspend fun upsertCandidates(list: List<CandidateEntity>)
    @Query("SELECT * FROM candidate WHERE fetchedAt >= :min") suspend fun candidates(min: Long): List<CandidateEntity>
    @Query("DELETE FROM candidate WHERE fetchedAt < :olderThan") suspend fun pruneCandidates(olderThan: Long)
    /** Треки без кандидатов, без статистики и не из радио, которые ещё хранятся (индекс стиля), — мусор. */
    @Query("DELETE FROM track WHERE fetchedAt < :olderThan AND videoId NOT IN (SELECT videoId FROM candidate) AND videoId NOT IN (SELECT videoId FROM track_stat) AND videoId NOT IN (SELECT neighborId FROM radio_edge) AND videoId NOT IN (SELECT seedId FROM radio_edge)")
    suspend fun pruneTracks(olderThan: Long)
    @Query("DELETE FROM track_tag WHERE videoId NOT IN (SELECT videoId FROM track)") suspend fun pruneOrphanTags()

    // граф радио
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertEdges(list: List<RadioEdgeEntity>)
    @Query("DELETE FROM radio_edge WHERE seedId IN (:seeds)") suspend fun deleteEdgesOf(seeds: List<String>)
    @Query("SELECT * FROM radio_edge WHERE fetchedAt >= :min ORDER BY seedId, rank") suspend fun edges(min: Long): List<RadioEdgeEntity>
    /** Радио от старых к новым; у списка все строки с одним fetchedAt, так что списки идут подряд. */
    @Query("SELECT * FROM radio_edge WHERE fetchedAt >= :min AND rank < :maxRank ORDER BY fetchedAt, seedId, rank") suspend fun edgesRecent(min: Long, maxRank: Int): List<RadioEdgeEntity>
    @Query("DELETE FROM radio_edge WHERE fetchedAt < :olderThan") suspend fun pruneEdges(olderThan: Long)

    // сессия
    @Upsert suspend fun upsertSession(s: WaveSessionEntity)
    @Query("DELETE FROM queue_item WHERE sessionId = :id") suspend fun clearQueueOf(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertQueue(list: List<QueueItemEntity>)

    // категории
    @Query("SELECT * FROM mood_category") suspend fun moodCategories(): List<MoodCategoryEntity>
    @Query("DELETE FROM mood_category") suspend fun clearMoodCategories()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMoodCategories(list: List<MoodCategoryEntity>)

    @Query("SELECT value FROM kv WHERE `key` = :key") suspend fun kvGet(key: String): String?
    @Upsert suspend fun kvSet(e: KvEntity)
    @Query("DELETE FROM kv WHERE `key` = :key") suspend fun kvDelete(key: String)
}
