package com.volna.music.data.storage

import java.io.File

/** Категории раздела «Память». Порядок — порядок на полосе и в легенде. */
enum class StorageCategory(val title: String) {
    DOWNLOADS("Скачанные треки"),
    STREAM("Кэш стриминга"),
    IMAGES("Обложки и картинки"),
    APP_DATA("Данные приложения"),
    OTHER("Прочее"),
}

/** Где что лежит. Всё — файлы, поэтому подсчёт проверяется на обычных временных папках. */
data class StorageLayout(
    /** Каталоги аудио и обложек скачанного (в т.ч. частичные файлы). */
    val downloadDirs: List<File>,
    val imageCacheDir: File,
    val streamCacheDir: File,
    /** Размер кэша стриминга из SimpleCache.cacheSpace (точнее обхода папки); null — считать по файлам. */
    val streamCacheBytes: (() -> Long)? = null,
    /** Базы Room и DataStore. */
    val appDataPaths: List<File>,
    /** Корни, всё не учтённое выше внутри которых — «Прочее» (filesDir, cacheDir, code_cache…). */
    val otherRoots: List<File>,
    val freeBytes: Long,
    val totalBytes: Long,
)

data class StorageBreakdown(
    val bytes: Map<StorageCategory, Long>,
    val freeBytes: Long,
    val totalBytes: Long,
) {
    fun of(c: StorageCategory): Long = bytes[c] ?: 0L
    val appBytes: Long get() = bytes.values.sum()
}

object StorageScanner {
    /** Рекурсивный размер; симлинки не разворачиваются, исключённые пути пропускаются. Не бросает на отсутствующих папках. */
    fun size(root: File, exclude: Set<File> = emptySet()): Long {
        if (!root.exists()) return 0L
        if (root.isFile) return root.length()
        if (exclude.isNotEmpty() && root.canonicalOrSelf() in exclude) return 0L
        var total = 0L
        val stack = ArrayDeque<File>().apply { add(root) }
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (f in children) {
                when {
                    exclude.isNotEmpty() && f.canonicalOrSelf() in exclude -> Unit
                    f.isDirectory -> if (!isLink(f)) stack.add(f)
                    else -> total += f.length()
                }
            }
        }
        return total
    }

    fun scan(layout: StorageLayout): StorageBreakdown {
        val downloads = layout.downloadDirs.sumOf { size(it) }
        val images = size(layout.imageCacheDir)
        val stream = layout.streamCacheBytes?.invoke() ?: size(layout.streamCacheDir)
        val appData = layout.appDataPaths.sumOf { size(it) }
        val claimed = (layout.downloadDirs + layout.imageCacheDir + layout.streamCacheDir + layout.appDataPaths)
            .map { it.canonicalOrSelf() }.toSet()
        val other = layout.otherRoots.sumOf { size(it, claimed) }
        return StorageBreakdown(
            bytes = mapOf(
                StorageCategory.DOWNLOADS to downloads, StorageCategory.STREAM to stream, StorageCategory.IMAGES to images,
                StorageCategory.APP_DATA to appData, StorageCategory.OTHER to other,
            ),
            freeBytes = layout.freeBytes, totalBytes = layout.totalBytes,
        )
    }

    /** Удаляет содержимое каталога (сам каталог остаётся), кроме [keep]. Возвращает число освобождённых байт. */
    fun clearDir(dir: File, keep: Set<File> = emptySet()): Long {
        val kept = keep.map { it.canonicalOrSelf() }.toSet()
        var freed = 0L
        dir.listFiles()?.forEach { f ->
            if (f.canonicalOrSelf() in kept) return@forEach
            freed += size(f)
            f.deleteRecursively()
        }
        return freed
    }

    private fun File.canonicalOrSelf(): File = runCatching { canonicalFile }.getOrDefault(this)
    private fun isLink(f: File) = runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
}
