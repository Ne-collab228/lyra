package com.volna.music.data.storage

import java.io.File
import java.io.IOException

/**
 * Перенос файлов загрузок между каталогами с прогрессом. Для каждого файла: копия во временный файл → проверка размера →
 * переименование → только потом удаление исходника. В любой момент файл есть хотя бы в одном каталоге, а
 * [com.volna.music.data.download.DownloadStorage.findAudio] ищет по всем корням, поэтому обрыв переноса ничего не теряет,
 * а повторный запуск продолжает с оставшихся файлов.
 */
object DownloadMover {
    /** Файлы к переносу: всё, кроме частичных (.part) и временных (.moving). */
    fun filesToMove(dirs: List<File>): List<File> =
        dirs.flatMap { it.listFiles()?.toList().orEmpty() }.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(MOVING) }

    /**
     * Переносит файлы каталогов [pairs] (from → to). [onProgress] получает (перенесено байт, всего байт).
     * Исходник удаляется только после успешного копирования и сверки размера каждого файла. Перед началом проверяется
     * свободное место ([usableSpace]) по каждому каталогу назначения. При ошибке бросает IOException;
     * уже перенесённые файлы остаются на новом месте — их находит [com.volna.music.data.download.DownloadStorage.findAudio].
     */
    fun move(pairs: List<Pair<File, File>>, usableSpace: (File) -> Long = { dir -> generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: Long.MAX_VALUE }, onProgress: (Long, Long) -> Unit) {
        val items = pairs.flatMap { (from, to) -> filesToMove(listOf(from)).map { it to File(to, it.name) } }
        val total = items.sumOf { it.first.length() }
        items.groupBy { it.second.parentFile!! }.forEach { (dir, list) ->
            // Файл, уже лежащий в цели, будет заменён — его размер не требует места дважды, но запас оставляем.
            val need = list.sumOf { it.first.length() }
            if (need > usableSpace(dir)) throw IOException("Недостаточно места: нужно $need байт")
        }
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
                if (tmp.length() != src.length()) throw IOException("Размер копии ${src.name} не совпал")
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
