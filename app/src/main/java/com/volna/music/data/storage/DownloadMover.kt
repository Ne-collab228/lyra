package com.volna.music.data.storage

import java.io.File
import java.io.IOException

/** Перенос файлов загрузок между каталогами с прогрессом. Копирует во временный файл и переименовывает — обрыв не оставляет битых файлов. */
object DownloadMover {
    /** Файлы к переносу: всё, кроме частичных (.part) и временных (.moving). */
    fun filesToMove(dirs: List<File>): List<File> =
        dirs.flatMap { it.listFiles()?.toList().orEmpty() }.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(MOVING) }

    /**
     * Переносит файлы каталогов [pairs] (from → to). [onProgress] получает (перенесено байт, всего байт).
     * Исходники удаляются только после успешного копирования каждого файла. При ошибке бросает IOException;
     * уже перенесённые файлы остаются на новом месте — их находит [com.volna.music.data.download.DownloadStorage.audioFile].
     */
    fun move(pairs: List<Pair<File, File>>, onProgress: (Long, Long) -> Unit) {
        val items = pairs.flatMap { (from, to) -> filesToMove(listOf(from)).map { it to File(to, it.name) } }
        val total = items.sumOf { it.first.length() }
        var done = 0L
        onProgress(0, total)
        for ((src, dst) in items) {
            dst.parentFile?.mkdirs()
            val tmp = File(dst.parentFile, dst.name + MOVING)
            try {
                src.inputStream().use { input -> tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                } }
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) throw IOException("Не удалось переименовать ${tmp.name}")
                src.delete()
            } catch (e: Exception) {
                tmp.delete()
                throw if (e is IOException) e else IOException(e)
            }
        }
        onProgress(total, total)
    }

    const val MOVING = ".moving"
}
