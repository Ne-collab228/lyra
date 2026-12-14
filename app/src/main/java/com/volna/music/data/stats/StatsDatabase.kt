package com.volna.music.data.stats

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** Одно прослушивание. Пишется независимо от сети, аккаунта и отправки истории в YouTube. */
@Entity(tableName = "listen", indices = [Index("startedAt"), Index("videoId")])
data class ListenEntity(
    @PrimaryKey val id: String,
    val videoId: String,
    val title: String,
    /** JSON: список [StatsArtist] (все артисты, с id, если известны). */
    val artistsJson: String,
    val albumId: String?,
    val albumTitle: String?,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val startedAt: Long,
    val playedMs: Long,
    /** [StatsSource].name */
    val source: String,
    val offline: Boolean,
    /** [ListenOutcome].name */
    val outcome: String,
    val counted: Boolean,
    /** Теги через пробел: `genre:rock mood:calm`. */
    val tags: String,
    /** false — промежуточная запись (трек ещё играет или процесс был убит до завершения). */
    val finished: Boolean,
)

@Entity(tableName = "wave_event", indices = [Index("at")])
data class WaveEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    /** [WaveEventType].name */
    val type: String,
    val videoId: String,
    val artistKey: String?,
)

/** Исполнители, которых уже слушали (по прослушанным трекам): нужна для «новый исполнитель через волну». */
@Entity(tableName = "artist_seen")
data class ArtistSeenEntity(
    @PrimaryKey val artistKey: String,
    val name: String,
    val firstAt: Long,
    val firstViaWave: Boolean,
)

@Dao
interface StatsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertListen(entity: ListenEntity)

    @Query("SELECT * FROM listen WHERE startedAt >= :from AND startedAt < :to ORDER BY startedAt")
    fun observeListens(from: Long, to: Long): Flow<List<ListenEntity>>

    @Query("SELECT * FROM listen WHERE startedAt >= :from AND startedAt < :to ORDER BY startedAt")
    suspend fun listens(from: Long, to: Long): List<ListenEntity>

    @Query("SELECT * FROM listen ORDER BY startedAt")
    suspend fun allListens(): List<ListenEntity>

    @Query("SELECT MIN(startedAt) FROM listen")
    fun observeEarliest(): Flow<Long?>

    @Query("SELECT COUNT(*) FROM listen")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM listen WHERE videoId = :videoId AND source = 'WAVE'")
    suspend fun waveListens(videoId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWaveEvent(e: WaveEventEntity): Long

    @Query("SELECT * FROM wave_event WHERE at >= :from AND at < :to ORDER BY at")
    fun observeWaveEvents(from: Long, to: Long): Flow<List<WaveEventEntity>>

    @Query("SELECT * FROM wave_event ORDER BY at")
    suspend fun allWaveEvents(): List<WaveEventEntity>

    /** Возвращает -1, если исполнитель уже был. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markArtistSeen(e: ArtistSeenEntity): Long

    @Query("DELETE FROM listen")
    suspend fun clearListens()

    @Query("DELETE FROM wave_event")
    suspend fun clearWaveEvents()

    @Query("DELETE FROM artist_seen")
    suspend fun clearArtistsSeen()
}

@Database(entities = [ListenEntity::class, WaveEventEntity::class, ArtistSeenEntity::class], version = 1, exportSchema = true)
abstract class StatsDatabase : RoomDatabase() {
    abstract fun dao(): StatsDao

    companion object {
        const val NAME = "stats.db"

        /**
         * Миграций пока нет. Автоматической деструктивной миграции при повышении версии НЕТ намеренно: история
         * прослушиваний — данные пользователя. Понижение версии (откат приложения) разрешено деструктивно.
         */
        fun build(context: Context): StatsDatabase =
            Room.databaseBuilder(context, StatsDatabase::class.java, NAME)
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
    }
}
