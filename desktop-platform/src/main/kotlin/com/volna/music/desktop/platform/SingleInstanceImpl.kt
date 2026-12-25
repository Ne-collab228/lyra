package com.volna.music.desktop.platform

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.HexFormat

/**
 * Первый экземпляр держит блокировку файла `instance.lock` (снимается ОС при любом завершении процесса)
 * и слушает loopback-порт. Порт и одноразовый на запуск токен лежат в `instance.port` внутри папки данных пользователя.
 * Второй экземпляр отправляет токен и завершает работу; обработчик [onActivate] вызывается в потоке слушателя.
 */
internal class FileSocketSingleInstance(dataDir: Path, activateRunning: Boolean = true) : SingleInstance {
    private var channel: FileChannel? = null
    private var fileLock: FileLock? = null
    private var server: ServerSocket? = null
    private val token = HexFormat.of().formatHex(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private val portFile = dataDir.resolve("instance.port")
    @Volatile private var handler: (() -> Unit)? = null
    @Volatile private var exitHandler: (() -> Unit)? = null
    @Volatile private var pendingActivation = false
    @Volatile private var pendingExit = false
    override val isPrimary: Boolean

    init {
        Files.createDirectories(dataDir)
        val ch = FileChannel.open(dataDir.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null } catch (_: IOException) { null }
        if (l == null) {
            channel = ch // закрывается в close(): на POSIX закрытие канала снимает блокировки процесса, тест в одной JVM иначе сломался бы
            isPrimary = false
            if (activateRunning) notifyPrimary(dataDir)
        } else {
            channel = ch; fileLock = l
            isPrimary = true
            startServer()
        }
    }

    private fun startServer() {
        val s = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        server = s
        // порт пишется во временный файл и переименовывается: второй экземпляр не прочитает половину
        val tmp = portFile.resolveSibling("instance.port.tmp")
        Files.writeString(tmp, "${s.localPort}\n$token\n${ProcessHandle.current().pid()}\n")
        Files.move(tmp, portFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Thread({
            while (!s.isClosed) {
                try {
                    s.accept().use { c ->
                        c.soTimeout = 2000
                        val got = c.getInputStream().bufferedReader().readLine()
                        when (got) {
                            "ACTIVATE $token" -> fire()
                            "EXIT $token" -> fireExit()
                        }
                    }
                } catch (_: IOException) { /* сокет закрыт или клиент оборвал связь */ } catch (_: RuntimeException) { }
            }
        }, "lyra-single-instance").apply { isDaemon = true }.start()
    }

    private fun fire() {
        val h = handler
        if (h == null) { pendingActivation = true; return }
        runCatching(h)
    }

    private fun fireExit() {
        val h = exitHandler
        if (h == null) { pendingExit = true; return }
        runCatching(h)
    }

    private fun notifyPrimary(dataDir: Path) { sendCommand(dataDir, "ACTIVATE") }

    override fun onActivate(block: () -> Unit) {
        handler = block
        if (pendingActivation) { pendingActivation = false; runCatching(block) }
    }

    override fun onExitRequest(block: () -> Unit) {
        exitHandler = block
        if (pendingExit) { pendingExit = false; runCatching(block) }
    }

    override fun close() {
        runCatching { server?.close() }
        runCatching { if (isPrimary) Files.deleteIfExists(portFile) }
        runCatching { fileLock?.release() }
        runCatching { channel?.close() }
    }

    companion object {
        /** Отправляет команду работающей копии; токен берётся из instance.port (файл доступен только пользователю). */
        fun sendCommand(dataDir: Path, command: String): Boolean {
            val portFile = dataDir.resolve("instance.port")
            // первый экземпляр мог ещё не записать порт: ждём до ~3 с
            repeat(30) {
                val lines = runCatching { Files.readAllLines(portFile) }.getOrNull()
                val port = lines?.getOrNull(0)?.trim()?.toIntOrNull()
                val tok = lines?.getOrNull(1)?.trim()
                if (port != null && tok != null) {
                    // эту копию запустил пользователь, ей Windows разрешает выводить окна вперёд, работающей в фоне — нет:
                    // разрешение передаётся ей до просьбы показаться
                    if (command == "ACTIVATE") lines.getOrNull(2)?.trim()?.toIntOrNull()?.let(::allowForeground)
                    try {
                        Socket(InetAddress.getLoopbackAddress(), port).use { c ->
                            c.getOutputStream().apply { write("$command $tok\n".toByteArray()); flush() }
                        }
                        return true
                    } catch (_: IOException) { /* старый файл от завершившегося процесса */ }
                } else if (!Files.exists(portFile) && command != "ACTIVATE") return false // копии нет: для EXIT не ждём
                Thread.sleep(100)
            }
            return false
        }
    }
}
