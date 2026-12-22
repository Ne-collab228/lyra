package com.volna.music.desktop.platform

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.Base64
import java.util.concurrent.Executors

internal fun createMediaControlsImpl(log: (String) -> Unit): MediaControls {
    if (!isWindows()) return ComposedMediaControls(log, null, null)
    // тот же AppUserModelID, что у ярлыков установщика: панель мультимедиа и панель задач показывают «Lyra» и группируют окна
    runCatching { com.sun.jna.platform.win32.Shell32.INSTANCE.SetCurrentProcessExplicitAppUserModelID(com.sun.jna.WString("Lyra.Desktop")) }
    // любая ошибка загрузки нативных частей: приложение работает без медиа-клавиш
    val keys = runCatching { Win32MediaKeys(log) }.onFailure { log("медиа-клавиши недоступны: ${it.javaClass.simpleName}") }.getOrNull()
    val smtc = runCatching { PowerShellSmtc(log) }.onFailure { log("системная панель мультимедиа недоступна: ${it.javaClass.simpleName}") }.getOrNull()
    return ComposedMediaControls(log, keys, smtc)
}

/** Источник команд: глобальные медиа-клавиши. */
internal interface MediaKeys : AutoCloseable {
    /** Начать/прекратить перехват клавиш (перехват нужен только пока что-то загружено). */
    fun setActive(active: Boolean)
    var onCommand: (MediaCommand) -> Unit
}

/** Системная панель мультимедиа (SMTC): показ трека и кнопки панели. */
internal interface Smtc : AutoCloseable {
    fun publish(now: NowPlaying?)
    var onCommand: (MediaCommand) -> Unit
}

internal class ComposedMediaControls(private val log: (String) -> Unit, private val keys: MediaKeys?, private val smtc: Smtc?) : MediaControls {
    private val flow = MutableSharedFlow<MediaCommand>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val commands: SharedFlow<MediaCommand> = flow.asSharedFlow()
    private var last: MediaCommand? = null
    private var lastAt = 0L
    private val lock = Any()

    init {
        keys?.onCommand = ::emit
        smtc?.onCommand = ::emit
    }

    /** Ту же команду от двух источников в пределах 300 мс считаем одной (ключ + панель). */
    internal fun emit(c: MediaCommand) {
        val t = System.nanoTime() / 1_000_000
        synchronized(lock) {
            if (c == last && t - lastAt < 300) return
            last = c; lastAt = t
        }
        flow.tryEmit(c)
    }

    override fun update(now: NowPlaying?) {
        runCatching { keys?.setActive(now != null) }.onFailure { log("медиа-клавиши: ${it.javaClass.simpleName}") }
        runCatching { smtc?.publish(now) }.onFailure { log("панель мультимедиа: ${it.javaClass.simpleName}") }
    }

    override fun close() {
        runCatching { keys?.close() }
        runCatching { smtc?.close() }
    }
}

/**
 * Глобальные медиа-клавиши через RegisterHotKey (user32, JNA). Отдельный поток с циклом сообщений.
 * Клавиши перехватываются, пока загружен трек, и отпускаются, когда воспроизведение сброшено или приложение закрыто.
 */
internal class Win32MediaKeys(private val log: (String) -> Unit) : MediaKeys {
    override var onCommand: (MediaCommand) -> Unit = {}
    private var thread: Thread? = null
    private var threadId = 0
    private var active = false

    init { com.sun.jna.platform.win32.User32.INSTANCE } // сразу проверим, что библиотека загружается

    @Synchronized
    override fun setActive(active: Boolean) {
        if (active == this.active) return
        this.active = active
        if (active) start() else stop()
    }

    private fun start() {
        val ready = java.util.concurrent.CountDownLatch(1)
        val t = Thread({ loop(ready) }, "lyra-media-keys").apply { isDaemon = true }
        thread = t
        t.start()
        ready.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun loop(ready: java.util.concurrent.CountDownLatch) {
        val u = com.sun.jna.platform.win32.User32.INSTANCE
        val msg = com.sun.jna.platform.win32.WinUser.MSG()
        // PeekMessage создаёт очередь сообщений потока, после этого ей можно отправлять WM_QUIT
        u.PeekMessage(msg, null, 0, 0, 0)
        threadId = com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentThreadId()
        val keys = mapOf(
            VK_MEDIA_PLAY_PAUSE to MediaCommand.TOGGLE, VK_MEDIA_NEXT_TRACK to MediaCommand.NEXT,
            VK_MEDIA_PREV_TRACK to MediaCommand.PREVIOUS, VK_MEDIA_STOP to MediaCommand.STOP,
        )
        val registered = keys.keys.filter { u.RegisterHotKey(null, it, MOD_NOREPEAT, it) }
        if (registered.size != keys.size) log("медиа-клавиши: занято другим приложением ${keys.size - registered.size} из ${keys.size}")
        ready.countDown()
        try {
            while (u.GetMessage(msg, null, 0, 0) > 0) {
                if (msg.message == WM_HOTKEY) keys[msg.wParam.toInt()]?.let { runCatching { onCommand(it) } }
            }
        } finally {
            registered.forEach { u.UnregisterHotKey(null, it) }
        }
    }

    private fun stop() {
        val t = thread ?: return
        thread = null
        runCatching {
            com.sun.jna.platform.win32.User32.INSTANCE.PostThreadMessage(threadId, WM_QUIT, com.sun.jna.platform.win32.WinDef.WPARAM(0), com.sun.jna.platform.win32.WinDef.LPARAM(0))
        }
        t.join(1000)
    }

    override fun close() { setActive(false) }

    companion object {
        const val VK_MEDIA_NEXT_TRACK = 0xB0
        const val VK_MEDIA_PREV_TRACK = 0xB1
        const val VK_MEDIA_STOP = 0xB2
        const val VK_MEDIA_PLAY_PAUSE = 0xB3
        const val MOD_NOREPEAT = 0x4000
        const val WM_HOTKEY = 0x0312
        const val WM_QUIT = 0x0012
    }
}

/**
 * SMTC через WinRT в дочернем процессе Windows PowerShell 5.1 (есть в каждой Windows 11, ничего не скачивается).
 * Падение или зависание помощника не затрагивает приложение; помощник завершается, когда закрывается его stdin.
 * Протокол: в помощник строки base64(JSON), из помощника строки `READY ...`, `UNSUPPORTED ...`, `CMD <имя>`.
 */
internal class PowerShellSmtc(private val log: (String) -> Unit) : Smtc {
    override var onCommand: (MediaCommand) -> Unit = {}
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-smtc").apply { isDaemon = true } }
    private var process: Process? = null
    private var failed = false
    private var lastKey: String? = null
    private var lastPos = 0L
    private var lastAt = 0L

    override fun publish(now: NowPlaying?) {
        io.execute { runCatching { send(now) }.onFailure { disable("запись: ${it.javaClass.simpleName}") } }
    }

    private fun send(now: NowPlaying?) {
        if (failed) return
        if (now == null) {
            if (process == null) return
            write("""{"clear":true}"""); lastKey = null; return
        }
        val key = listOf(now.title, now.artist, now.album, now.coverUrl, now.isPlaying, now.canNext, now.canPrevious, now.durationMs).joinToString("\u0001")
        val t = System.nanoTime() / 1_000_000
        val expected = if (lastKey != null && lastKeyPlaying) lastPos + (t - lastAt) else lastPos
        val seeked = kotlin.math.abs(now.positionMs - expected) > 2500
        if (key == lastKey && !seeked) return
        if (process == null && !startProcess()) return
        lastKey = key; lastPos = now.positionMs; lastAt = t; lastKeyPlaying = now.isPlaying
        write(buildJson(now))
    }
    private var lastKeyPlaying = false

    private fun buildJson(n: NowPlaying): String {
        fun q(s: String?) = if (s == null) "null" else "\"" + buildString { s.forEach { c -> when { c == '"' -> append("\\\""); c == '\\' -> append("\\\\"); c.code < 0x20 -> append("\\u%04x".format(c.code)); else -> append(c) } } } + "\""
        // cover: только http(s), чтобы в панель не попали произвольные схемы
        val cover = n.coverUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        return """{"title":${q(n.title)},"artist":${q(n.artist)},"album":${q(n.album)},"cover":${q(cover)},"playing":${n.isPlaying},"pos":${n.positionMs},"dur":${n.durationMs ?: 0},"next":${n.canNext},"prev":${n.canPrevious}}"""
    }

    private fun write(json: String) {
        val p = process ?: return
        val line = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8)) + "\n"
        p.outputStream.write(line.toByteArray(Charsets.US_ASCII)); p.outputStream.flush()
    }

    private fun startProcess(): Boolean {
        val script = java.nio.file.Files.createTempFile("lyra-smtc-", ".ps1")
        return try {
            java.nio.file.Files.writeString(script, SCRIPT, Charsets.UTF_8)
            val exe = System.getenv("SystemRoot")?.let { "$it\\System32\\WindowsPowerShell\\v1.0\\powershell.exe" } ?: "powershell.exe"
            val p = ProcessBuilder(exe, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.toString())
                .redirectErrorStream(false).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            process = p
            Thread({ readLoop(p) }, "lyra-smtc-reader").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            disable("запуск: ${e.javaClass.simpleName}"); false
        } finally {
            // файл скрипта нужен только до старта PowerShell; удаляем с задержкой в отдельном потоке
            Thread({ Thread.sleep(15_000); runCatching { java.nio.file.Files.deleteIfExists(script) } }, "lyra-smtc-cleanup").apply { isDaemon = true }.start()
        }
    }

    private fun readLoop(p: Process) {
        runCatching {
            p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                when {
                    line.startsWith("CMD ") -> runCatching { MediaCommand.valueOf(line.substring(4).trim().uppercase()) }.getOrNull()?.let { runCatching { onCommand(it) } }
                    line.startsWith("READY") -> log("SMTC: $line")
                    line.startsWith("UNSUPPORTED") -> { log("SMTC: $line"); failed = true }
                }
            }
        }
        if (process === p && !failed) log("SMTC: помощник завершился")
    }

    private fun disable(why: String) {
        if (!failed) log("SMTC отключён ($why)")
        failed = true
        runCatching { process?.destroyForcibly() }
    }

    override fun close() {
        io.execute { runCatching { process?.outputStream?.close() }; runCatching { process?.destroy() } }
        io.shutdown()
    }

    companion object {
        /** Скрипт помощника лежит ресурсом, чтобы его можно было проверять и читать отдельно. */
        val SCRIPT: String by lazy {
            PowerShellSmtc::class.java.getResourceAsStream("/lyra-smtc.ps1")!!.use { String(it.readBytes(), Charsets.UTF_8) }
        }
    }
}
