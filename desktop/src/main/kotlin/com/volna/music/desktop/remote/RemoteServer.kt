package com.volna.music.desktop.remote

import com.volna.music.util.replaceFileAtomically
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat

/** Пределы: медленный, молчащий, враждебный или пропавший клиент не должен вредить Lyra. */
internal data class RemoteLimits(
    val clients: Int = 4,
    /** Соединения, ещё не приславшие приветствие. */
    val pending: Int = 8,
    val helloTimeoutMs: Long = 2_000,
    /** Запись в сокет, застрявшая дольше, — клиент не читает: отключаем. */
    val writeStallMs: Long = 10_000,
    val replies: Int = 128,
    val replyBytes: Int = 4 * MAX_SERVER_LINE,
    /** Долгие команды (поиск, обложки, тексты) одного клиента одновременно. */
    val inFlight: Int = 8,
)

internal enum class EventSlot { STATE, QUEUE }

/** Отправка клиенту. Ничего из этого не ждёт сокета, кроме [reply] при заполненной очереди ответов. */
internal interface RemoteLink {
    fun reply(line: String)
    /** Событие: непрочитанное прежнее того же вида заменяется новым, очередь не растёт. */
    fun event(slot: EventSlot, line: String)
}

internal interface RemoteSession {
    /** Вызывается в потоке чтения клиента: пока не вернётся, следующая строка не читается. */
    fun onMessage(message: JsonObject?)
    fun close()
}

internal interface RemoteHandler {
    /** Ответ на приветствие. */
    fun greeting(): String
    fun connected(link: RemoteLink): RemoteSession
}

/**
 * TCP только на loopback, по строке JSON. Порт, токен и pid — в `remote.port` в папке данных.
 * Потоки свои (демоны): ни поток интерфейса, ни плеер здесь не ждут.
 */
internal class RemoteServer(
    private val dataDir: Path,
    private val handler: RemoteHandler,
    private val log: (String) -> Unit,
    private val limits: RemoteLimits = RemoteLimits(),
) : AutoCloseable {
    private val token = HexFormat.of().formatHex(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private val portFile = dataDir.resolve("remote.port")
    private val lock = Any()
    private val connections = HashSet<Connection>()
    private var server: ServerSocket? = null
    @Volatile private var closed = false
    /** Выход мимо обычного закрытия (сигнал, выход из Windows): файл порта всё равно убирается. */
    private val onExit = Thread { removePortFile() }

    val port: Int get() = server?.localPort ?: 0

    fun start() {
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        try { writePortFile(s.localPort) } catch (e: Exception) { s.close(); throw e }
        Runtime.getRuntime().addShutdownHook(onExit)
        daemon("lyra-remote-accept") {
            while (!closed) {
                val socket = try { s.accept() } catch (_: IOException) {
                    if (closed || s.isClosed) break
                    Thread.sleep(200); continue
                }
                accept(socket)
            }
        }
        daemon("lyra-remote-watch") {
            while (!closed) {
                Thread.sleep(minOf(500L, limits.writeStallMs / 2 + 1))
                val now = System.nanoTime()
                synchronized(lock) { connections.toList() }.filter { it.stalled(now) }.forEach { it.close() }
            }
        }
    }

    private fun accept(socket: Socket) {
        val c = synchronized(lock) {
            if (closed || connections.count { !it.authorized } >= limits.pending) null
            else Connection(socket).also { connections.add(it) }
        }
        if (c == null) { runCatching { socket.close() }; return }
        daemon("lyra-remote-read") { c.run() }
    }

    private fun writePortFile(port: Int) {
        Files.createDirectories(dataDir)
        val tmp = dataDir.resolve("remote.port.tmp")
        Files.deleteIfExists(tmp)
        // не на Windows — только владельцу; на Windows права даёт папка %LOCALAPPDATA%
        val posix = tmp.fileSystem.supportedFileAttributeViews().contains("posix")
        if (posix) Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        try {
            Files.writeString(tmp, "$port\n$token\n${ProcessHandle.current().pid()}\n")
            // с повторами: на Windows прежний файл на миг может быть занят читателем или антивирусом
            replaceFileAtomically(tmp.toFile(), portFile.toFile())
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    override fun close() {
        val all = synchronized(lock) { closed = true; connections.toList() }
        runCatching { server?.close() }
        removePortFile()
        runCatching { Runtime.getRuntime().removeShutdownHook(onExit) }
        all.forEach { it.close() }
    }

    private fun removePortFile() {
        runCatching { if (Files.readAllLines(portFile).getOrNull(1) == token) Files.deleteIfExists(portFile) }
    }

    private fun daemon(name: String, block: () -> Unit) {
        Thread({ try { block() } catch (_: InterruptedException) {} }, name).apply { isDaemon = true }.start()
    }

    private class Line(val slot: EventSlot?, val bytes: ByteArray)

    private inner class Connection(private val socket: Socket) : RemoteLink {
        @Volatile var authorized = false
        private val monitor = Object()
        private val replies = ArrayDeque<Line>()
        private var replyBytes = 0
        private val events = arrayOfNulls<ByteArray>(EventSlot.entries.size)
        private var dead = false
        @Volatile private var writeStartedAt = 0L
        private var session: RemoteSession? = null

        fun stalled(now: Long): Boolean {
            val at = writeStartedAt
            return at != 0L && (now - at) / 1_000_000 > limits.writeStallMs
        }

        fun run() {
            try {
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val reader = LineReader(input)
                if (!handshake(reader)) return
                val taken = synchronized(lock) {
                    (!closed && connections.count { it.authorized } < limits.clients).also { if (it) authorized = true }
                }
                if (!taken) return
                socket.soTimeout = 0
                log("Управление из Minecraft: клиент подключился")
                daemon("lyra-remote-write") { write() }
                reply(handler.greeting())
                val s = handler.connected(this)
                // закрывать сессию — только вне monitor: она ждёт замок событий, а рассылка под ним ждёт monitor
                val alive = synchronized(monitor) { if (!dead) session = s; !dead }
                if (!alive) { s.close(); return }
                while (true) {
                    val line = reader.next() ?: break
                    if (line.isBlank()) continue
                    s.onMessage(parseObject(line))
                }
            } catch (_: IOException) {
                // клиент оборвал связь, строка слишком длинная или приветствие не вовремя
            } catch (e: Exception) {
                log("Управление из Minecraft: соединение закрыто из-за ошибки (${e.javaClass.simpleName})")
            } finally {
                close()
            }
        }

        private fun handshake(reader: LineReader): Boolean {
            val deadline = System.nanoTime() + limits.helloTimeoutMs * 1_000_000
            val line = reader.next {
                val left = (deadline - System.nanoTime()) / 1_000_000
                if (left <= 0) throw SocketTimeoutException()
                socket.soTimeout = left.toInt().coerceAtLeast(1)
            } ?: return false
            val hello = parseObject(line) ?: return false
            val got = hello.string("token") ?: return false
            return hello.int("hello") == PROTOCOL_VERSION && MessageDigest.isEqual(got.toByteArray(), token.toByteArray())
        }

        override fun reply(line: String) {
            val bytes = (line + "\n").toByteArray()
            synchronized(monitor) {
                // очередь полна — поток чтения ждёт (обратное давление); не дождался — клиент не читает
                val until = System.nanoTime() + limits.writeStallMs * 1_000_000
                while (!dead && (replies.size >= limits.replies || (replies.isNotEmpty() && replyBytes + bytes.size > limits.replyBytes))) {
                    val left = (until - System.nanoTime()) / 1_000_000
                    if (left <= 0) break
                    monitor.wait(left)
                }
                if (dead) return
                if (replies.size < limits.replies && (replies.isEmpty() || replyBytes + bytes.size <= limits.replyBytes)) {
                    replies.addLast(Line(null, bytes)); replyBytes += bytes.size
                    monitor.notifyAll()
                    return
                }
            }
            close()
        }

        override fun event(slot: EventSlot, line: String) {
            val bytes = (line + "\n").toByteArray()
            if (bytes.size > MAX_SERVER_LINE) return
            synchronized(monitor) {
                if (dead) return
                events[slot.ordinal] = bytes
                monitor.notifyAll()
            }
        }

        private fun write() {
            try {
                val out = socket.getOutputStream()
                var eventTurn = false
                while (true) {
                    val bytes = synchronized(monitor) {
                        while (!dead && replies.isEmpty() && events.all { it == null }) monitor.wait()
                        if (dead) return
                        val slot = events.indexOfFirst { it != null }
                        // приветствие уходит первым; дальше события не должны ждать конца потока ответов
                        if (slot >= 0 && (replies.isEmpty() || eventTurn)) {
                            eventTurn = false
                            events[slot].also { events[slot] = null }!!
                        } else {
                            eventTurn = true
                            val r = replies.removeFirst(); replyBytes -= r.bytes.size
                            monitor.notifyAll()
                            r.bytes
                        }
                    }
                    writeStartedAt = System.nanoTime()
                    out.write(bytes)
                    out.flush()
                    writeStartedAt = 0L
                }
            } catch (_: IOException) {
            } finally {
                close()
            }
        }

        fun close() {
            val s = synchronized(monitor) {
                if (dead) return
                dead = true
                replies.clear(); replyBytes = 0; events.fill(null)
                monitor.notifyAll()
                session.also { session = null }
            }
            runCatching { socket.close() }
            synchronized(lock) { connections.remove(this) }
            runCatching { s?.close() }
        }
    }
}

/** Строки не длиннее [MAX_CLIENT_LINE] байт; более длинная — [IOException], память под неё не растёт. */
internal class LineReader(private val input: InputStream) {
    private val buffer = ByteArray(4096)
    private var from = 0
    private var to = 0

    fun next(beforeRead: () -> Unit = {}): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            if (from == to) {
                beforeRead()
                val n = input.read(buffer)
                if (n < 0) return null
                from = 0; to = n
                continue
            }
            var end = from
            while (end < to && buffer[end] != '\n'.code.toByte()) end++
            if (line.size() + (end - from) > MAX_CLIENT_LINE) throw IOException("строка клиента слишком длинная")
            line.write(buffer, from, end - from)
            if (end < to) { from = end + 1; return line.toString(Charsets.UTF_8).removeSuffix("\r") }
            from = to
        }
    }
}
