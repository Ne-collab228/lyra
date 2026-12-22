package com.volna.music.wave.store

import com.volna.music.wave.core.Candidate
import com.volna.music.wave.core.ProfileDelta
import com.volna.music.wave.core.ProfileSnapshot
import com.volna.music.wave.core.TrackMeta

data class StoredEvent(
    val videoId: String,
    val artistKey: String?,
    val startedAt: Long,
    val playedMs: Long,
    val durationMs: Long,
    /** COMPLETE | SKIP | LIKE | UNLIKE | DISLIKE | ADD_PL | START */
    val type: String,
    val sessionId: String,
    val source: String,
    val settingsHash: Int,
    val ctxBucket: Int,
    val skipStreak: Int,
)

data class SessionSnapshot(
    val id: String,
    val startedAt: Long,
    val activity: String?, val character: String?, val mood: String?, val language: String?,
    val seedType: String?, val seedId: String?,
    val sessionVec: Map<String, Float>,
    val avoidTags: Map<String, Int>,
    val skipStreak: Int,
    val temperature: Float,
    val srcBoost: Map<String, Double>,
    val queue: List<String>,
)

data class StoredMoodCategory(val params: String, val browseId: String, val title: String, val kind: String, val tag: String, val syncedAt: Long)

/**
 * Хранилище волны. Основная реализация — Room ([RoomWaveStore]); для тестов и симуляции — [InMemoryWaveStore].
 * Все данные, кроме профиля, восстановимы из сети.
 */
interface WaveStore {
    suspend fun loadProfile(): ProfileSnapshot
    suspend fun saveProfileDelta(delta: ProfileDelta)
    /** Сбросить профиль: аффинити, артисты, статистика треков, баны, события, сессии. */
    suspend fun clearProfile()

    suspend fun appendEvent(e: StoredEvent)
    suspend fun pruneEvents(olderThan: Long)

    suspend fun saveMetas(metas: Collection<TrackMeta>)
    suspend fun loadMetas(ids: Collection<String>): Map<String, TrackMeta>

    suspend fun saveCandidates(list: Collection<Candidate>)
    suspend fun loadCandidates(minFetchedAt: Long): List<Candidate>
    suspend fun pruneCandidates(olderThan: Long)

    /** Граф радио: seedId → соседи в порядке выдачи. */
    suspend fun saveRadioEdges(lists: Map<String, List<String>>, at: Long)
    suspend fun loadRadioEdges(minAt: Long): Map<String, List<String>>
    /**
     * Радио не старше [minAt], от старых к новым (по времени загрузки), в каждом не больше [maxRank] первых треков:
     * для индекса стиля — при нехватке места уходят самые старые, а запуск не читает хвосты длинных продолжений.
     */
    suspend fun loadRadioLists(minAt: Long, maxRank: Int): List<Pair<String, List<String>>>
    suspend fun pruneRadioEdges(olderThan: Long)

    suspend fun saveSession(s: SessionSnapshot)

    suspend fun loadMoodCategories(): List<StoredMoodCategory>
    suspend fun saveMoodCategories(list: List<StoredMoodCategory>)

    suspend fun getKv(key: String): String?
    suspend fun setKv(key: String, value: String?)
}
