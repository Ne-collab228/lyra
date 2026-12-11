package com.volna.music.data.download

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** Скачанный (или скачиваемый) трек. Метаданные хранятся здесь, чтобы офлайн ничего не запрашивать у сети. */
@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    /** JSON: список ArtistDto. */
    val artistsJson: String,
    val albumId: String?,
    val albumTitle: String?,
    val durationMs: Long?,
    /** Исходный (сетевой) URL обложки. */
    val thumbnailUrl: String?,
    val isExplicit: Boolean,
    val isVideo: Boolean,
    /** AudioQuality.name, выбранное для скачивания. */
    val quality: String,
    /** DownloadStatus.name (PAUSED вычисляется на лету по сети и настройкам). */
    val status: String,
    val bytes: Long = 0,
    val totalBytes: Long = 0,
    /** itag частичного/готового файла. */
    val itag: Int = 0,
    val mimeType: String? = null,
    /** Имя итогового файла в каталоге загрузок. */
    val fileName: String? = null,
    val coverFileName: String? = null,
    val loudnessDb: Float? = null,
    val error: String? = null,
    val addedAt: Long,
    val updatedAt: Long,
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads")
    suspend fun all(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE videoId = :id")
    suspend fun get(id: String): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, error = :error, updatedAt = :now WHERE videoId = :id")
    suspend fun setStatus(id: String, status: String, error: String?, now: Long)

    @Query("UPDATE downloads SET status = 'DOWNLOADING', bytes = :bytes, totalBytes = :total, itag = :itag, error = NULL, updatedAt = :now WHERE videoId = :id")
    suspend fun setProgress(id: String, bytes: Long, total: Long, itag: Int, now: Long)

    @Query(
        "UPDATE downloads SET status = 'DONE', bytes = :bytes, totalBytes = :bytes, itag = :itag, mimeType = :mime, " +
            "fileName = :fileName, coverFileName = :cover, loudnessDb = :loudness, error = NULL, updatedAt = :now WHERE videoId = :id",
    )
    suspend fun markDone(id: String, bytes: Long, itag: Int, mime: String?, fileName: String, cover: String?, loudness: Float?, now: Long)

    @Query("DELETE FROM downloads WHERE videoId IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT COALESCE(SUM(bytes), 0) FROM downloads")
    suspend fun sumBytes(): Long
}

@Database(entities = [DownloadEntity::class], version = 1, exportSchema = true)
abstract class DownloadsDatabase : RoomDatabase() {
    abstract fun dao(): DownloadDao
}
