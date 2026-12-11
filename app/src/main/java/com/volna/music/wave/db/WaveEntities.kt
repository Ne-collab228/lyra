package com.volna.music.wave.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Схема Room — docs/research/wave.md 2.9 (с отклонениями, описанными в docs/wave-simulation.md). */

@Entity(tableName = "track", indices = [Index("normKey"), Index("fetchedAt")])
data class TrackEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artistId: String?,
    val artistName: String,
    /** Все артисты: "id\u0001name" через \u0002. */
    val artistsRaw: String,
    val albumId: String?,
    val albumName: String?,
    val durationMs: Long,
    val year: Int?,
    val thumbnailUrl: String?,
    val isVideo: Boolean,
    val lang: String?,
    val langConf: Float,
    val instrumental: Float,
    val isRemix: Boolean,
    val isLive: Boolean,
    val explicit: Boolean,
    val normKey: String,
    val fetchedAt: Long,
)

@Entity(tableName = "track_tag", primaryKeys = ["videoId", "tag", "source"], indices = [Index("videoId")])
data class TrackTagEntity(
    val videoId: String,
    val tag: String,
    /** MOOD_PL | KEYWORD | RADIO_PROP | SCRIPT | ARTIST_LANG */
    val source: String,
    val weight: Float,
    val updatedAt: Long,
)

@Entity(tableName = "artist")
data class ArtistEntity(
    @PrimaryKey val artistId: String,
    val name: String,
    val lang: String?,
    val playCount: Int,
    val likedTracks: Int,
    val dislikeCount: Int,
    val dislikedAt: Long?,
    val lastPlayedAt: Long?,
    val libraryImported: Boolean,
)

/** Статистика трека (в спецификации — часть Affinity/TrackEntity; вынесена отдельно). */
@Entity(tableName = "track_stat", indices = [Index("normKey")])
data class TrackStatEntity(
    @PrimaryKey val videoId: String,
    val normKey: String,
    val plays: Int,
    val completions: Int,
    val skips: Int,
    val liked: Boolean,
    val lastPlayedAt: Long?,
    val imported: Boolean,
)

@Entity(tableName = "play_event", indices = [Index("startedAt"), Index("videoId"), Index("sessionId", "startedAt")])
data class PlayEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val artistId: String?,
    val startedAt: Long,
    val playedMs: Long,
    val durationMs: Long,
    /** START | COMPLETE | SKIP | LIKE | UNLIKE | DISLIKE | ADD_PL */
    val type: String,
    val sessionId: String,
    val source: String,
    val settingsHash: Int,
    val ctxBucket: Int,
    val skipStreak: Int,
)

/**
 * key = "a:<artistId>" | "t:<videoId>" | "g:<tag>" | "m:events". ctxBucket: 0 — глобальная, 1..8 — контекст.
 * Отклонение от спецификации: вместо одного score — три части (pos, neg, strongNeg) с разным затуханием.
 */
@Entity(tableName = "affinity", primaryKeys = ["key", "ctxBucket"], indices = [Index("key")])
data class AffinityEntity(
    val key: String,
    val ctxBucket: Int,
    val pos: Double,
    val neg: Double,
    val strongNeg: Double,
    val lastUpdated: Long,
    val events: Int,
    /** Счётчик событий профиля на момент lastUpdated (затухание по событиям); −1 — не задан (строки до версии 2). */
    @ColumnInfo(defaultValue = "-1") val evStamp: Int = -1,
)

/** Граф радио (версия 2): соседи сида в порядке выдачи. rank — позиция в радио (0 — ближайший). */
@Entity(tableName = "radio_edge", primaryKeys = ["seedId", "neighborId"], indices = [Index("seedId"), Index("fetchedAt")])
data class RadioEdgeEntity(
    val seedId: String,
    val neighborId: String,
    val rank: Int,
    val fetchedAt: Long,
)

/** key = "t:<videoId>" | "n:<normKey>" | "a:<artistId>". until == null — навсегда. */
@Entity(tableName = "ban")
data class BanEntity(@PrimaryKey val key: String, val until: Long?, val createdAt: Long)

@Entity(tableName = "queue_item", primaryKeys = ["sessionId", "pos"])
data class QueueItemEntity(
    val sessionId: String,
    val pos: Int,
    val videoId: String,
    val source: String,
    val locked: Boolean,
    val score: Float,
)

@Entity(tableName = "wave_session")
data class WaveSessionEntity(
    @PrimaryKey val id: String,
    val startedAt: Long,
    val activity: String?,
    val character: String?,
    val mood: String?,
    val language: String?,
    val seedType: String?,
    val seedId: String?,
    /** JSON tag -> float */
    val sessionVec: String,
    /** JSON tag -> ttl */
    val avoidTags: String,
    val skipStreak: Int,
    val temperature: Float,
    /** JSON source -> boost */
    val srcBoost: String,
)

@Entity(tableName = "candidate", primaryKeys = ["videoId", "source"], indices = [Index("fetchedAt")])
data class CandidateEntity(
    val videoId: String,
    val source: String,
    val seedKey: String?,
    val fetchedAt: Long,
    val slotType: String,
    val priorScore: Float,
    val seedOrder: Int,
)

@Entity(tableName = "mood_category")
data class MoodCategoryEntity(
    @PrimaryKey val params: String,
    val browseId: String,
    val title: String,
    /** mood | genre | activity | other */
    val kind: String,
    val tag: String,
    val syncedAt: Long,
)

@Entity(tableName = "kv")
data class KvEntity(@PrimaryKey val key: String, val value: String)
