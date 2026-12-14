package com.volna.music.data.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import coil3.SingletonImageLoader
import com.volna.music.data.download.DownloadDao
import com.volna.music.data.download.DownloadStorage
import com.volna.music.domain.DownloadRepository
import com.volna.music.player.source.StreamCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Смену места хранения нельзя начинать, пока в очереди есть загрузки. */
class ActiveDownloadsException : IllegalStateException("Дождитесь окончания загрузок, чтобы сменить место хранения")

/** Скачанный трек для списка в «Память»: размер — реальный размер файла. */
data class DownloadedFile(
    val videoId: String,
    val title: String,
    val artist: String,
    val quality: String,
    val bytes: Long,
    val addedAt: Long,
    val coverUrl: String?,
)

data class QualityUsage(val quality: String, val count: Int, val bytes: Long)

data class StorageSnapshot(
    val breakdown: StorageBreakdown,
    val downloads: List<DownloadedFile>,
) {
    val byQuality: List<QualityUsage>
        get() = downloads.groupBy { it.quality }.map { (q, l) -> QualityUsage(q, l.size, l.sumOf { it.bytes }) }.sortedByDescending { it.bytes }
}

/** Том для хранения загрузок. [root] == null — внутренняя память. */
data class StorageVolume(val label: String, val root: File?, val freeBytes: Long, val totalBytes: Long, val removable: Boolean)

/**
 * Подсчёт и очистка памяти приложения. Все тяжёлые операции — на Dispatchers.IO; размеры считаются
 * по-настоящему (обход папок, SimpleCache.cacheSpace), а не из записей БД.
 */
@Singleton
class StorageManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamCache: StreamCache,
    private val storage: DownloadStorage,
    private val dao: DownloadDao,
    private val downloads: DownloadRepository,
) {
    private val prefs = StoragePrefs(context)

    private fun imageCacheDir(): File =
        runCatching { SingletonImageLoader.get(context).diskCache?.directory?.toFile() }.getOrNull()
            ?: File(context.cacheDir, "image_cache")

    private fun dataStoreDir() = File(context.filesDir, "datastore")
    private fun databasesDir(): File = context.getDatabasePath("x").parentFile ?: File(context.filesDir.parentFile, "databases")

    fun layout(): StorageLayout {
        val (free, total) = statFs(context.filesDir)
        return StorageLayout(
            downloadDirs = storage.allAudioDirs() + storage.allCoversDirs(),
            imageCacheDir = imageCacheDir(),
            streamCacheDir = streamCache.dir,
            streamCacheBytes = if (streamCache.dir.exists()) ({ runCatching { streamCache.cache.cacheSpace }.getOrDefault(StorageScanner.size(streamCache.dir)) }) else null,
            appDataPaths = listOf(databasesDir(), dataStoreDir()),
            otherRoots = listOfNotNull(context.filesDir, context.cacheDir, context.codeCacheDir),
            freeBytes = free, totalBytes = total,
        )
    }

    suspend fun scan(): StorageSnapshot = withContext(Dispatchers.IO) {
        val breakdown = StorageScanner.scan(layout())
        StorageSnapshot(breakdown, downloadedFiles())
    }

    suspend fun downloadedFiles(): List<DownloadedFile> = withContext(Dispatchers.IO) {
        dao.all().filter { it.status == "DONE" && it.fileName != null }.mapNotNull { e ->
            val f = storage.audioFile(e.fileName!!)
            if (!f.exists()) return@mapNotNull null
            val artists = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(e.artistsJson).let { el ->
                    (el as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
                        (it as? kotlinx.serialization.json.JsonObject)?.get("name")?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    }
                }
            }.getOrNull().orEmpty()
            DownloadedFile(
                e.videoId, e.title, artists.joinToString(", "), e.quality, f.length(), e.addedAt,
                e.coverFileName?.let(storage::coverFile)?.takeIf { it.exists() }?.toURI()?.toString() ?: e.thumbnailUrl,
            )
        }
    }

    /** Очищает кэш-категорию. DOWNLOADS и APP_DATA здесь не трогаем: скачанное удаляется через [deleteDownloads], данные — только сбросом волны. */
    suspend fun clear(category: StorageCategory): Long = withContext(Dispatchers.IO) {
        when (category) {
            StorageCategory.STREAM -> {
                val before = StorageScanner.size(streamCache.dir)
                runCatching { streamCache.cache.let { c -> c.keys.toList().forEach { k -> c.removeResource(k) } } }
                    .onFailure { StorageScanner.clearDir(streamCache.dir) }
                (before - StorageScanner.size(streamCache.dir)).coerceAtLeast(0)
            }
            StorageCategory.IMAGES -> {
                val dir = imageCacheDir()
                val before = StorageScanner.size(dir)
                val loader = SingletonImageLoader.get(context)
                loader.memoryCache?.clear()
                val cache = loader.diskCache
                if (cache != null) runCatching { cache.clear() }.onFailure { StorageScanner.clearDir(dir) } else StorageScanner.clearDir(dir)
                (before - StorageScanner.size(dir)).coerceAtLeast(0)
            }
            StorageCategory.OTHER -> {
                // Только известные подпапки/файлы «прочего», а не весь cacheDir (там могут лежать чужие рабочие файлы).
                val known = listOf("exports", "tmp")
                known.sumOf { StorageScanner.clearDir(File(context.cacheDir, it)) } + StorageScanner.clearDir(context.codeCacheDir)
            }
            StorageCategory.DOWNLOADS, StorageCategory.APP_DATA -> 0L
        }
    }

    /** Удаляет выбранные скачанные треки (файлы, обложки, записи). */
    suspend fun deleteDownloads(videoIds: List<String>) = withContext(Dispatchers.IO) {
        if (videoIds.isNotEmpty()) downloads.remove(videoIds)
    }

    /** Удаляет все скачанные треки, включая недокачанные, и забытые файлы в каталогах загрузок. */
    suspend fun deleteAllDownloads() = withContext(Dispatchers.IO) {
        val ids = dao.all().map { it.videoId }
        if (ids.isNotEmpty()) downloads.remove(ids)
        (storage.allAudioDirs() + storage.allCoversDirs()).forEach { StorageScanner.clearDir(it) }
    }

    // ───── лимиты ─────

    var streamLimitBytes: Long
        get() = prefs.streamLimitBytes
        private set(v) { prefs.streamLimitBytes = v }

    /** Применяется сразу: лишнее вытесняется из кэша без перезапуска. */
    suspend fun setStreamLimit(bytes: Long) = withContext(Dispatchers.IO) {
        streamLimitBytes = bytes
        streamCache.evictor.setMaxBytes(bytes)
    }

    // ───── место хранения ─────

    fun volumes(): List<StorageVolume> {
        val (iFree, iTotal) = statFs(context.filesDir)
        val list = mutableListOf(StorageVolume("Внутренняя память", null, iFree, iTotal, false))
        runCatching { context.getExternalFilesDirs(null) }.getOrNull().orEmpty().filterNotNull().forEach { dir ->
            val removable = runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(false)
            val mounted = runCatching { Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
            if (removable && mounted) {
                val (f, t) = statFs(dir)
                list += StorageVolume("SD-карта", dir, f, t, true)
            }
        }
        return list
    }

    /** Текущий корень загрузок: null — внутренняя память. */
    fun currentRoot(): File? = prefs.downloadRoot?.takeIf { it.isDirectory }

    private val moveLock = Mutex()

    /** Есть ли загрузки в очереди/идут (по записям, которые ведёт WorkManager-воркер). */
    private suspend fun hasActiveDownloads() = dao.all().any { it.status == "QUEUED" || it.status == "DOWNLOADING" }

    /**
     * Переносит скачанные файлы на выбранный том с прогрессом и переключает место для новых загрузок.
     * Отказывает ([ActiveDownloadsException]), если есть незавершённые загрузки; загрузки, поставленные во время
     * переноса, ждут его окончания (воркер смотрит на [DownloadStorage.movingFlow]).
     */
    suspend fun moveDownloads(target: File?, onProgress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        moveLock.withLock {
            if (hasActiveDownloads()) throw ActiveDownloadsException()
            val newRoot = target ?: context.filesDir
            val newAudio = File(newRoot, "downloads/audio")
            val newCovers = File(newRoot, "downloads/covers")
            storage.moving = true
            try {
                // Цель известна поиску файлов с этого момента и до успешного переключения (и после обрыва).
                prefs.pendingRoot = target
                target?.let { prefs.knownRoots = prefs.knownRoots + it.path }
                newAudio.mkdirs(); newCovers.mkdirs()
                val pairs = (storage.allAudioDirs().filter { it != newAudio }.map { it to newAudio } +
                    storage.allCoversDirs().filter { it != newCovers }.map { it to newCovers })
                DownloadMover.move(pairs, onProgress = onProgress)
                prefs.downloadRoot = target
                prefs.pendingRoot = null
                prefs.knownRoots = setOfNotNull(target?.path)
            } finally {
                storage.moving = false
            }
        }
    }

    /** Только новые загрузки пойдут на другой том; уже скачанное остаётся (его находят во всех известных корнях). */
    suspend fun setDownloadRootOnly(target: File?) = withContext(Dispatchers.IO) {
        moveLock.withLock {
            if (hasActiveDownloads()) throw ActiveDownloadsException()
            target?.let {
                File(it, "downloads/audio").mkdirs(); File(it, "downloads/covers").mkdirs()
                prefs.knownRoots = prefs.knownRoots + it.path
            }
            prefs.downloadRoot = target
        }
    }

    private fun statFs(f: File): Pair<Long, Long> = runCatching {
        val s = StatFs(f.path)
        s.availableBytes to s.totalBytes
    }.getOrDefault(0L to 0L)
}
