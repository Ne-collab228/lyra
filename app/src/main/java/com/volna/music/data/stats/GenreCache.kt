package com.volna.music.data.stats

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** [genre] == null — «не нашлось». */
@Serializable
data class GenreEntry(val genre: String? = null, val at: Long)

/** Кэш жанров на диске: ключ — [ArtistNames.key]. Найденное живёт полгода, «не нашлось» — месяц. */
class GenreCache(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), GenreEntry.serializer())
    private val mutex = Mutex()
    private var loaded = false
    private val state = MutableStateFlow<Map<String, GenreEntry>>(emptyMap())

    /** Всё известное; просроченное тоже показывается, пока не переспросили. */
    val entries: Flow<Map<String, GenreEntry>> = flow { load(); emitAll(state) }.flowOn(Dispatchers.IO)

    private suspend fun load() = mutex.withLock { loadLocked() }

    private suspend fun loadLocked() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            state.value = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyMap())
        }
        loaded = true
    }

    /** Ключи, по которым спрашивать пока незачем. */
    suspend fun fresh(): Set<String> {
        load()
        val now = clock()
        return state.value.filterValues { now - it.at < if (it.genre != null) FOUND_TTL_MS else UNKNOWN_TTL_MS }.keys
    }

    suspend fun put(key: String, genre: String?) = mutex.withLock {
        loadLocked()
        // «не нашлось» при перепроверке не стирает найденное раньше
        val value = genre ?: state.value[key]?.genre
        state.value = state.value + (key to GenreEntry(value, clock()))
        save()
    }

    suspend fun clear() = mutex.withLock {
        loaded = true
        state.value = emptyMap()
        withContext(Dispatchers.IO) { file.delete() }
        Unit
    }

    private suspend fun save() = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, state.value))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        Unit
    }

    companion object {
        private const val DAY_MS = 86_400_000L
        const val FOUND_TTL_MS = 180 * DAY_MS
        const val UNKNOWN_TTL_MS = 30 * DAY_MS
    }
}
