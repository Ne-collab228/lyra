package com.volna.music.desktop.data

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Файлы данных приложения: запись атомарная (временный файл рядом + перенос поверх), повреждённый файл не мешает запуску —
 * он откладывается рядом под именем `<имя>.corrupt-<время>` с записью в журнал, а приложение стартует с пустыми данными.
 */
object SafeFiles {
    /** Записывает [bytes] так, что читатель увидит либо старое, либо новое содержимое целиком. */
    @Throws(IOException::class)
    fun writeAtomic(file: File, bytes: ByteArray) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("нет папки для ${file.name}")
        dir.mkdirs()
        // Один писатель на файл: два одновременных вызова не затрут общий временный файл, а запись идёт по очереди
        synchronized(lockFor(file)) {
            // Уникальное имя временного файла: остатки прежнего сбоя и параллельные процессы не мешают
            val tmp = Files.createTempFile(dir.toPath(), file.name + ".", ".tmp")
            try {
                Files.newByteChannel(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { ch ->
                    ch.write(java.nio.ByteBuffer.wrap(bytes))
                    (ch as? java.nio.channels.FileChannel)?.force(true)
                }
                try {
                    Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                runCatching { Files.deleteIfExists(tmp) }
            }
        }
    }

    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private fun lockFor(file: File): Any = locks.computeIfAbsent(file.absoluteFile.normalize().path) { Any() }

    /** Удаляет остатки временных файлов прошлых сбоев рядом с [file] (старше минуты). */
    fun cleanStaleTemps(file: File) {
        val dir = file.absoluteFile.parentFile ?: return
        val old = System.currentTimeMillis() - 60_000
        dir.listFiles { f -> f.name.startsWith(file.name + ".") && f.name.endsWith(".tmp") && f.lastModified() < old }?.forEach { runCatching { it.delete() } }
    }

    fun writeAtomic(file: File, text: String) = writeAtomic(file, text.toByteArray(Charsets.UTF_8))

    /**
     * Читает файл и проверяет его [parse]. Нет файла — null. Не читается или не разбирается — файл откладывается в сторону
     * ([quarantine]) и возвращается null.
     */
    fun <T> readParsed(file: File, log: (String) -> Unit, parse: (String) -> T): T? {
        if (!file.exists()) return null
        return try {
            parse(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            quarantine(file, log, e)
            null
        }
    }

    /** Откладывает повреждённый файл; ошибки здесь не пробрасываются. */
    fun quarantine(file: File, log: (String) -> Unit, cause: Throwable? = null): File? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        var target = File(file.parentFile, "${file.name}.corrupt-$stamp")
        var n = 1
        while (target.exists()) target = File(file.parentFile, "${file.name}.corrupt-$stamp-${n++}")
        return try {
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            log("файл данных повреждён и отложен: ${file.name} -> ${target.name}" + (cause?.let { " (${it.javaClass.simpleName})" } ?: ""))
            target
        } catch (e: Exception) {
            log("файл данных повреждён, отложить не удалось: ${file.name} (${e.javaClass.simpleName})")
            runCatching { file.delete() }
            null
        }
    }
}
