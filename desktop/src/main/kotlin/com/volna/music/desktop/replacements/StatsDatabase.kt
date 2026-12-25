// ДЕСКТОПНАЯ ЗАМЕНА app/.../data/stats/StatsDatabase.kt: те же сущности и контракт StatsDao, хранилище — JSON-файл вместо Room.
// При изменении полей сущностей в оригинале здесь появится ошибка компиляции — тогда синхронизировать.
package com.volna.music.data.stats

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

@Serializable
data class ListenEntity(
    val id: String,
    val videoId: String = "",
    val title: String = "",
    val artistsJson: String = "[]",
    val albumId: String? = null,
    val albumTitle: String? = null,
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null,
    val startedAt: Long = 0L,
    val playedMs: Long = 0L,
    val source: String = "OTHER",
    val offline: Boolean = false,
    val outcome: String = "SILENT",
    val counted: Boolean = false,
    val tags: String = "",
    val finished: Boolean = false,
)

@Serializable
data class WaveEventEntity(
    val id: Long = 0,
    val at: Long = 0L,
    val type: String = "",
    val videoId: String = "",
    val artistKey: String? = null,
)

@Serializable
data class ArtistSeenEntity(
    val artistKey: String,
    val name: String = "",
    val firstAt: Long = 0L,
    val firstViaWave: Boolean = false,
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
) {
    /** Верхняя граница размера: файл переписывается целиком, поэтому самые старые записи уходят. */
    fun capped() = if (listens.size <= MAX_LISTENS && waveEvents.size <= MAX_WAVE_EVENTS) this
        else copy(listens = listens.takeLast(MAX_LISTENS), waveEvents = waveEvents.takeLast(MAX_WAVE_EVENTS))

    companion object { const val MAX_LISTENS = 100_000; const val MAX_WAVE_EVENTS = 50_000 }
}

/**
 * Статистика в одном JSON-файле. Запись атомарная ([com.volna.music.desktop.data.SafeFiles]) и отложенная: изменения
 * копятся не дольше [saveDelayMs] и пишутся в фоне одним потоком; [flush]/[close] дописывают всё сразу.
 * Повреждённый файл откладывается в сторону, статистика начинается заново (запуск не блокируется).
 */
class FileStatsDao(
    private val file: File,
    private val log: (String) -> Unit = {},
    private val saveDelayMs: Long = 1_000L,
) : StatsDao, AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val state = MutableStateFlow(load())
    private var nextEventId = state.value.waveEvents.maxOfOrNull { it.id }?.plus(1) ?: 1L

    private val lock = Any()
    private var dirty = false
    private var closed = false
    private val writer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lyra-stats-writer").apply { isDaemon = true } }
    private var scheduled: java.util.concurrent.ScheduledFuture<*>? = null

    private fun load(): StatsFile {
        com.volna.music.desktop.data.SafeFiles.cleanStaleTemps(file)
        return com.volna.music.desktop.data.SafeFiles.readParsed(file, log) { parseTolerant(it) }?.also { lastBytes = file.length() } ?: StatsFile()
    }

    /** Другая версия формата не повод откладывать файл: неизвестные поля пропускаются, пропавшие берут значения по умолчанию, неразборчивая запись отбрасывается по одной. */
    private fun parseTolerant(text: String): StatsFile {
        val root = json.parseToJsonElement(text).jsonObject
        fun <T> list(key: String, ser: kotlinx.serialization.KSerializer<T>): List<T> =
            (root[key] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { runCatching { json.decodeFromJsonElement(ser, it) }.getOrNull() }.orEmpty()
        return StatsFile(list("listens", ListenEntity.serializer()), list("waveEvents", WaveEventEntity.serializer()), list("artistsSeen", ArtistSeenEntity.serializer()))
    }

    @Volatile private var lastBytes = 0L

    /** Чем больше файл, тем реже его переписываем: 1 с до ~100 КБ, далее +1 с на каждые 100 КБ, не больше 30 с (выход и close() пишут сразу). */
    private fun writeDelayMs(): Long = (saveDelayMs + (lastBytes / 100_000) * 1_000L).coerceAtMost(maxOf(saveDelayMs, 30_000L))

    @Synchronized private fun update(f: (StatsFile) -> StatsFile) {
        state.value = f(state.value).capped()
        synchronized(lock) {
            dirty = true
            if (!closed && scheduled?.isDone != false) scheduled = writer.schedule({ flush() }, writeDelayMs(), java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    /** Записать накопленное прямо сейчас. */
    fun flush() = synchronized(writeLock) { writeNow() }

    /** Один писатель: flush() дожидается уже идущей записи и отменяет отложенную, чтобы та не повторила запись раньше срока. */
    private val writeLock = Any()

    private fun writeNow() {
        val snapshot: StatsFile
        synchronized(lock) { scheduled?.cancel(false); scheduled = null; if (!dirty) return; dirty = false; snapshot = state.value }
        try {
            val text = json.encodeToString(StatsFile.serializer(), snapshot)
            com.volna.music.desktop.data.SafeFiles.writeAtomic(file, text)
            lastBytes = text.length.toLong()
        } catch (e: Exception) {
            synchronized(lock) { dirty = true; if (!closed) scheduled = writer.schedule({ flush() }, 5_000, java.util.concurrent.TimeUnit.MILLISECONDS) }
            log("статистика: не удалось записать файл (${e.javaClass.simpleName}), повторю через 5 с")
        }
    }

    override fun close() {
        synchronized(lock) { closed = true }
        flush()
        writer.shutdown()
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
