package com.volna.music.desktop.log

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Журнал Lyra: файл `lyra.log` в папке logs, ротация (по умолчанию 1 МБ × 3 файла). Каждая строка проходит [LogRedactor].
 * Сюда же попадает всё, что общий код Android-приложения пишет через android.util.Log (подмена в desktop/.../android/util).
 */
object AppLog {
    @Volatile private var sink: RotatingFile? = null
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    /** Папка журнала; null до [init] (тогда строки идут только в stderr). */
    val directory: File? get() = sink?.dir

    fun init(dir: File, maxBytes: Long = 1_000_000, keep: Int = 3) {
        sink = RotatingFile(dir, "lyra.log", maxBytes, keep)
    }

    /** Совместимо с `(String) -> Unit`, который принимают модули audio/platform. */
    val logger: (String) -> Unit = { write("I", "Lyra", it, null) }

    fun write(level: String, tag: String, msg: String, tr: Throwable?): Int {
        val text = buildString {
            append(stamp.format(LocalDateTime.now())).append(' ').append(level).append('/').append(tag).append(": ").append(msg)
            if (tr != null) append(" [").append(tr.javaClass.simpleName).append(": ").append(tr.message ?: "").append(']')
        }
        val line = LogRedactor.redact(text)
        val s = sink
        if (s != null) s.append(line) else System.err.println(line)
        if (tr != null && level == "E") {
            val st = StringWriter().also { tr.printStackTrace(PrintWriter(it)) }.toString().lineSequence().drop(1).take(12).joinToString("\n")
            val red = LogRedactor.redact(st)
            if (s != null) s.append(red) else System.err.println(red)
        }
        return 0
    }

    fun i(tag: String, msg: String) { write("I", tag, msg, null) }
    fun w(tag: String, msg: String, tr: Throwable? = null) { write("W", tag, msg, tr) }
    fun e(tag: String, msg: String, tr: Throwable? = null) { write("E", tag, msg, tr) }
}

/** Файл с ротацией: lyra.log → lyra.log.1 → lyra.log.2 … */
class RotatingFile(val dir: File, private val name: String, private val maxBytes: Long, private val keep: Int) {
    private val lock = Any()
    private var writer: java.io.Writer? = null
    private var size = 0L

    init { dir.mkdirs(); size = File(dir, name).takeIf { it.exists() }?.length() ?: 0 }

    fun append(line: String) = synchronized(lock) {
        try {
            if (size >= maxBytes) rotate()
            val w = writer ?: java.io.OutputStreamWriter(java.io.FileOutputStream(File(dir, name), true), Charsets.UTF_8).also { writer = it }
            w.write(line); w.write("\n"); w.flush()
            size += line.toByteArray(Charsets.UTF_8).size + 1
        } catch (_: Exception) { /* журнал не должен ронять приложение */ }
    }

    private fun rotate() {
        writer?.close(); writer = null
        File(dir, "$name.${keep - 1}").delete()
        for (i in keep - 2 downTo 1) File(dir, "$name.$i").renameTo(File(dir, "$name.${i + 1}"))
        File(dir, name).renameTo(File(dir, "$name.1"))
        size = 0
    }
}
