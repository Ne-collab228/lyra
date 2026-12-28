package com.volna.music.desktop.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path

/** Клиент протокола для тестов. Всё принятое копится в [received]. */
internal class TestClient(dataDir: Path, token: String? = null, hello: String? = null, greet: Boolean = true) : AutoCloseable {
    val socket: Socket
    private val reader: LineReaderAll
    val received = ArrayList<String>()
    private val events = ArrayList<JsonObject>()
    private var id = 0

    init {
        val lines = Files.readAllLines(dataDir.resolve("remote.port"))
        socket = Socket("127.0.0.1", lines[0].toInt())
        socket.soTimeout = 5_000
        reader = LineReaderAll(socket)
        if (greet) send(hello ?: """{"hello":1,"token":"${token ?: lines[1]}","client":"test"}""")
    }

    fun send(line: String) { socket.getOutputStream().apply { write((line + "\n").toByteArray()); flush() } }

    /** Следующая строка; null — соединение закрыто. */
    fun read(): JsonObject? {
        val line = try { reader.next() } catch (e: SocketTimeoutException) { throw AssertionError("нет ответа за 5 с") } catch (_: IOException) { null }
        if (line == null) return null
        received += line
        return Json.parseToJsonElement(line).jsonObject
    }

    /** Ответ на команду; события, пришедшие раньше, откладываются для [event]. */
    fun call(command: String, fields: String = ""): JsonObject {
        val number = ++id
        send("""{"id":$number,"do":"$command"${if (fields.isEmpty()) "" else ",$fields"}}""")
        return reply(number)
    }

    fun reply(number: Int): JsonObject {
        while (true) {
            val o = read() ?: throw AssertionError("соединение закрыто")
            if (o.string("event") != null) events += o else if (o.int("id") == number) return o
        }
    }

    /** Первое событие [name], подходящее под условие (из отложенных или новых). */
    fun event(name: String, matches: (JsonObject) -> Boolean = { true }): JsonObject {
        val found = events.indexOfFirst { it.string("event") == name && matches(it) }
        if (found >= 0) return events[found].also { events.subList(0, found + 1).clear() }
        // отложенные не подошли: они уже прошлое
        events.clear()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val o = read() ?: throw AssertionError("соединение закрыто")
            if (o.string("event") == name && matches(o)) return o
        }
        throw AssertionError("нет события $name")
    }

    fun forget() { events.clear() }

    /** Все события за [ms]. */
    fun drain(ms: Long): List<JsonObject> {
        val out = ArrayList(events).also { events.clear() }
        val end = System.currentTimeMillis() + ms
        try {
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                socket.soTimeout = left.toInt()
                val line = reader.next() ?: break
                received += line
                out += Json.parseToJsonElement(line).jsonObject
            }
        } catch (_: SocketTimeoutException) {
        } finally {
            socket.soTimeout = 5_000
        }
        return out
    }

    fun closedByServer(): Boolean = try {
        socket.getInputStream().read() < 0
    } catch (e: SocketTimeoutException) { false } catch (_: IOException) { true }

    override fun close() { socket.close() }
}

/** Строки без предела длины (у Lyra он 1 МиБ, а не 64 КиБ). Недочитанное переживает тайм-аут. */
internal class LineReaderAll(socket: Socket) {
    private val input = socket.getInputStream()
    private val partial = java.io.ByteArrayOutputStream()
    private val buffer = ByteArray(65536)
    private var from = 0
    private var to = 0
    fun next(): String? {
        while (true) {
            while (from < to) {
                val b = buffer[from++]
                if (b == '\n'.code.toByte()) return partial.toString(Charsets.UTF_8).also { partial.reset() }
                partial.write(b.toInt())
            }
            val n = input.read(buffer)
            if (n < 0) return null
            from = 0; to = n
        }
    }
}
