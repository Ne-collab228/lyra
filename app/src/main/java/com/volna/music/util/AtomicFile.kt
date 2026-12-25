package com.volna.music.util

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Перемещает [tmp] на место [target], заменяя существующий файл за одну операцию.
 * `File.renameTo` на Windows не заменяет существующий файл, а «удалить и переименовать» оставляет миг без файла
 * (сбой в этот момент, например, разлогинивает пользователя). Работает и на Android 26+.
 */
fun replaceFileAtomically(tmp: File, target: File) {
    var last: java.io.IOException? = null
    // На Windows перенос поверх файла, открытого читателем, антивирусом или индексатором, даёт AccessDenied/нарушение совместного доступа:
    // это временно, поэтому несколько коротких попыток (в сумме около секунды); старый файл при этом остаётся целым.
    for (attempt in 0 until REPLACE_ATTEMPTS) {
        try {
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return
        } catch (e: java.io.IOException) {
            last = e
            if (attempt < REPLACE_ATTEMPTS - 1) Thread.sleep(REPLACE_PAUSE_MS * (attempt + 1))
        }
    }
    throw last!!
}

internal const val REPLACE_ATTEMPTS = 12
internal const val REPLACE_PAUSE_MS = 15L

/** Читает файл целиком через NIO: на Windows такой доступ не блокирует замену и удаление файла писателем. */
fun readFileShared(file: File): ByteArray = Files.newByteChannel(file.toPath()).use { ch ->
    val out = java.io.ByteArrayOutputStream(ch.size().coerceIn(0, 1 shl 26).toInt() + 1)
    val buf = java.nio.ByteBuffer.allocate(64 * 1024)
    while (ch.read(buf) >= 0) { out.write(buf.array(), 0, buf.position()); buf.clear() }
    out.toByteArray()
}

/** Записывает [bytes] во временный файл рядом и атомарно заменяет им [target]. */
fun writeFileAtomically(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, target.name + ".tmp")
    try {
        tmp.outputStream().use { out ->
            out.write(bytes)
            out.flush()
            runCatching { (out as java.io.FileOutputStream).fd.sync() }
        }
        replaceFileAtomically(tmp, target)
    } catch (t: Throwable) {
        runCatching { tmp.delete() }
        throw t
    }
}
