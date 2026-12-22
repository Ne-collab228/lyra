// ДЕСКТОПНАЯ ЗАМЕНА app/.../data/stats/StatsDatabase.kt: те же сущности и контракт StatsDao, хранилище — JSON-файл вместо Room.
// При изменении полей сущностей в оригинале здесь появится ошибка компиляции — тогда синхронизировать.
package com.volna.music.data.stats

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class ListenEntity(
    val id: String,
    val videoId: String,
    val title: String,
    val artistsJson: String,
    val albumId: String?,
    val albumTitle: String?,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val startedAt: Long,
    val playedMs: Long,
    val source: String,
    val offline: Boolean,
    val outcome: String,
    val counted: Boolean,
    val tags: String,
    val finished: Boolean,
)

@Serializable
data class WaveEventEntity(
    val id: Long = 0,
    val at: Long,
    val type: String,
    val videoId: String,
    val artistKey: String?,
)

@Serializable
data class ArtistSeenEntity(
    val artistKey: String,
    val name: String,
    val firstAt: Long,
    val firstViaWave: Boolean,
)

interface StatsDao {
    suspend fun upsertListen(entity: ListenEntity)
    fun observeListens(from: Long, to: Long): Flow<List<ListenEntity>>
    suspend fun listens(from: Long, to: Long): List<ListenEntity>
    suspend fun allListens(): List<ListenEntity>
    fun observeEarliest(): Flow<Long?>
    fun observeCount(): Flow<Int>
    suspend fun waveListens(videoId: String): Int
    suspend fun insertWaveEvent(e: WaveEventEntity): Long
    fun observeWaveEvents(from: Long, to: Long): Flow<List<WaveEventEntity>>
    suspend fun allWaveEvents(): List<WaveEventEntity>
    /** Возвращает -1, если исполнитель уже был. */
    suspend fun markArtistSeen(e: ArtistSeenEntity): Long
    suspend fun clearListens()
    suspend fun clearWaveEvents()
    suspend fun clearArtistsSeen()
}

@Serializable
private data class StatsFile(
    val listens: List<ListenEntity> = emptyList(),
    val waveEvents: List<WaveEventEntity> = emptyList(),
    val artistsSeen: List<ArtistSeenEntity> = emptyList(),
)

/** Статистика в одном JSON-файле (запись целиком через временный файл). Для десятков тысяч прослушиваний этого достаточно. */
class FileStatsDao(private val file: File) : StatsDao {
    private val json = Json { ignoreUnknownKeys = true }
    private val state = MutableStateFlow(load())
    private var nextEventId = state.value.waveEvents.maxOfOrNull { it.id }?.plus(1) ?: 1L

    private fun load(): StatsFile = try {
        if (file.exists()) json.decodeFromString(StatsFile.serializer(), file.readText()) else StatsFile()
    } catch (e: Exception) { StatsFile() }

    @Synchronized private fun update(f: (StatsFile) -> StatsFile) {
        val next = f(state.value)
        state.value = next
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(StatsFile.serializer(), next))
        tmp.copyTo(file, overwrite = true); tmp.delete()
    }

    override suspend fun upsertListen(entity: ListenEntity) = update { s -> s.copy(listens = (s.listens.filter { it.id != entity.id } + entity)) }
    override fun observeListens(from: Long, to: Long) = state.map { s -> s.listens.filter { it.startedAt in from until to }.sortedBy { it.startedAt } }
    override suspend fun listens(from: Long, to: Long) = state.value.listens.filter { it.startedAt in from until to }.sortedBy { it.startedAt }
    override suspend fun allListens() = state.value.listens.sortedBy { it.startedAt }
    override fun observeEarliest() = state.map { s -> s.listens.minOfOrNull { it.startedAt } }
    override fun observeCount() = state.map { it.listens.size }
    override suspend fun waveListens(videoId: String) = state.value.listens.count { it.videoId == videoId && it.source == "WAVE" }
    override suspend fun insertWaveEvent(e: WaveEventEntity): Long {
        val id = synchronized(this) { nextEventId++ }
        update { s -> s.copy(waveEvents = s.waveEvents + e.copy(id = id)) }
        return id
    }
    override fun observeWaveEvents(from: Long, to: Long) = state.map { s -> s.waveEvents.filter { it.at in from until to }.sortedBy { it.at } }
    override suspend fun allWaveEvents() = state.value.waveEvents.sortedBy { it.at }
    override suspend fun markArtistSeen(e: ArtistSeenEntity): Long {
        var added = false
        update { s -> if (s.artistsSeen.any { it.artistKey == e.artistKey }) s else { added = true; s.copy(artistsSeen = s.artistsSeen + e) } }
        return if (added) 1 else -1
    }
    override suspend fun clearListens() = update { it.copy(listens = emptyList()) }
    override suspend fun clearWaveEvents() = update { it.copy(waveEvents = emptyList()) }
    override suspend fun clearArtistsSeen() = update { it.copy(artistsSeen = emptyList()) }
}
