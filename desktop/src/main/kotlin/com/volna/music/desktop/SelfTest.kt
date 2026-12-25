package com.volna.music.desktop

import com.volna.music.desktop.audio.EngineEvent
import com.volna.music.desktop.audio.EngineTrack
import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.desktop.audio.createAudioEngine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.RandomAccessFile

/**
 * `Lyra.exe --self-test`: проверка установленной копии без окна. Загружает нативные библиотеки FFmpeg из установленной папки
 * и декодирует короткие встроенные образцы Opus (WebM) и AAC (M4A), скопированные в папку данных (в ней могут быть кириллица и пробелы).
 * Звуковое устройство не требуется: без него движок работает через пустой вывод.
 * Код выхода 0 — всё работает, 1 — нет. Подробности пишутся в `self-test.txt` в папке данных.
 */
object SelfTest {
    fun run(): Int {
        // без звукового устройства (CI, виртуальная машина) движок использует пустой вывод: проверяется декодирование, а не звук
        System.setProperty("lyra.audio", "null")
        val report = StringBuilder()
        fun line(s: String) { report.appendLine(s) }
        line("Lyra ${com.volna.music.BuildConfig.VERSION_NAME}, ${System.getProperty("os.name")}, Java ${System.getProperty("java.version")}")
        line("папка данных: ${AppPaths.dataDir}")
        var ok = true
        try {
            val dir = File(AppPaths.dataDir.toFile(), "selftest").apply { mkdirs() }
            for ((file, codec) in listOf("sample.webm" to "opus", "sample.m4a" to "aac")) {
                val target = File(dir, file)
                (SelfTest::class.java.classLoader.getResourceAsStream("selftest/$file") ?: error("нет образца $file в приложении")).use { i -> target.outputStream().use { i.copyTo(it) } }
                val r = decode(target, codec)
                line("$file: ${if (r == null) "OK" else "ОШИБКА: $r"}")
                if (r != null) ok = false
            }
        } catch (t: Throwable) {
            ok = false
            line("ИСКЛЮЧЕНИЕ: ${t.javaClass.name}: ${t.message}")
            line(t.stackTraceToString().lineSequence().take(15).joinToString("\n"))
        }
        line(if (ok) "РЕЗУЛЬТАТ: успех" else "РЕЗУЛЬТАТ: провал")
        runCatching { File(AppPaths.dataDir.toFile(), "self-test.txt").writeText(report.toString()) }
        System.err.println(report)
        return if (ok) 0 else 1
    }

    /** null — файл декодирован до конца, иначе причина. */
    private fun decode(file: File, expectedCodec: String): String? {
        val engine = createAudioEngine { }
        try {
            return runBlocking {
                withTimeout(30_000) {
                    var codec: String? = null
                    val watcher = launch { engine.state.collect { if (it.codec != null) codec = it.codec } }
                    var result: String? = null
                    val done = launch(start = CoroutineStart.UNDISPATCHED) {
                        val e = engine.events.first { it is EngineEvent.Ended || it is EngineEvent.Failed }
                        result = when (e) {
                            is EngineEvent.Failed -> e.message
                            is EngineEvent.Ended -> if (e.playedMs >= 1000) null else "проиграно только ${e.playedMs} мс из ~1500"
                            else -> "?"
                        }
                    }
                    engine.play(EngineTrack(file.name, 1500, 0f) { FileBytes(file) })
                    done.join()
                    watcher.cancel()
                    result ?: if (codec != expectedCodec) "кодек $codec вместо $expectedCodec" else null
                }
            }
        } catch (t: Throwable) {
            return "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { engine.close() }
        }
    }

    private class FileBytes(file: File) : TrackBytes {
        private val raf = RandomAccessFile(file, "r")
        override val length: Long? = raf.length()
        override val mimeType: String? = null
        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int =
            synchronized(raf) { raf.seek(position); raf.read(buffer, offset, count) }
        override fun close() { raf.close() }
    }
}
