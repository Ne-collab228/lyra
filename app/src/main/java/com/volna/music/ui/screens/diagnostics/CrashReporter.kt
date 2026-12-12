package com.volna.music.ui.screens.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Сохраняет стек последнего необработанного сбоя в файл приложения (время, версия, поток, стек).
 * Никаких cookie/токенов/личных данных: сообщения исключений проходят через [scrub].
 */
class CrashReporter(private val file: File, private val version: String) {

    /** Ставит глобальный обработчик; предыдущий вызывается всегда, даже если запись не удалась. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun write(threadName: String, error: Throwable, now: Long = System.currentTimeMillis()) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(now))
        val text = buildString {
            appendLine("Время: $time")
            appendLine("Версия: $version")
            appendLine("Поток: $threadName")
            appendLine()
            append(scrub(error.stackTraceToString()))
        }
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    fun read(): String? = runCatching { if (file.exists()) file.readText().takeIf { it.isNotBlank() } else null }.getOrNull()

    fun clear() { runCatching { file.delete() } }

    companion object {
        private val query = Regex("""(https?://[^\s?"')]+)\?[^\s"')]*""")
        private val secret = Regex("""(?i)(cookie|authorization|sapisid\w*|__secure-\w+|token|api[_-]?key|password|passwd)\s*[=:]\s*\S+""")
        private val longToken = Regex("""[A-Za-z0-9_\-./+=]{40,}""")
        private val email = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")

        /** Вычищает из текста стека ссылки с параметрами, токены, cookie и e-mail. */
        fun scrub(text: String): String = text
            .replace(query, "$1?…")
            .replace(secret) { "${it.groupValues[1]}=…" }
            .replace(email, "<email>")
            .lines().joinToString("\n") { line ->
                // строки кадров стека ("at pkg.Class.method(File.kt:1)") не трогаем: они не содержат данных
                if (line.trimStart().startsWith("at ")) line else line.replace(longToken, "<redacted>")
            }
    }
}
