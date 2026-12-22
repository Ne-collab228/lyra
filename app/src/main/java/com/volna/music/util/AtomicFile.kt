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
    try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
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
