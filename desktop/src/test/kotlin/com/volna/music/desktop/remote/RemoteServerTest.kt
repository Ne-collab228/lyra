package com.volna.music.desktop.remote

import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList

/** Соединения, приветствие, файл порта и пределы — без плеера. */
class RemoteServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val logs = CopyOnWriteArrayList<String>()
    private val links = CopyOnWriteArrayList<RemoteLink>()
    private val closedSessions = java.util.concurrent.atomic.AtomicInteger()
    private var server: RemoteServer? = null
    private val dir get() = tmp.root.toPath()

    private val handler = object : RemoteHandler {
        override fun greeting() = """{"hello":1,"app":"t","features":[]}"""
        override fun connected(link: RemoteLink): RemoteSession {
            links += link
            return object : RemoteSession {
                override fun onMessage(message: JsonObject?) {
                    if (message == null) link.reply("""{"ok":false,"error":"bad_request"}""")
                    else link.reply("""{"id":${message["id"]},"ok":true}""")
                }
                override fun close() { closedSessions.incrementAndGet() }
            }
        }
    }

    private fun start(limits: RemoteLimits = RemoteLimits(helloTimeoutMs = 400, writeStallMs = 500)) =
        RemoteServer(dir, handler, { logs += it }, limits).also { server = it; it.start() }

    @After fun tearDown() { server?.close() }

    private fun wait(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError(what); Thread.sleep(10) }
    }

    @Test fun portFileHasPortTokenAndPidAndIsRemovedOnClose() {
        val s = start()
        val file = dir.resolve("remote.port")
        val lines = Files.readAllLines(file)
        assertEquals(s.port, lines[0].toInt())
        assertTrue(lines[1].matches(Regex("[0-9a-f]{32}")))
        assertEquals(ProcessHandle.current().pid(), lines[2].toLong())
        assertFalse(Files.exists(dir.resolve("remote.port.tmp")))
        if (file.fileSystem.supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        }
        s.close()
        assertFalse(Files.exists(file))
    }

    @Test fun listensOnLoopbackOnlyAndTokenChangesEveryRun() {
        val first = start()
        val a = Files.readAllLines(dir.resolve("remote.port"))[1]
        first.close()
        start()
        assertFalse(a == Files.readAllLines(dir.resolve("remote.port"))[1])
        val outside = java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
        if (outside != null) {
            val reached = try { Socket().use { it.connect(java.net.InetSocketAddress(outside, server!!.port), 500); true } } catch (_: IOException) { false }
            assertFalse(reached)
        }
    }

    @Test fun goodHelloIsAnswered() {
        start()
        TestClient(dir).use { c ->
            assertEquals(1, c.read()!!.int("hello"))
            assertEquals(true, c.call("x").boolean("ok"))
        }
    }

    @Test fun wrongTokenWrongVersionAndGarbageCloseWithoutAnswer() {
        start()
        val token = Files.readAllLines(dir.resolve("remote.port"))[1]
        for (hello in listOf(
            """{"hello":1,"token":"${"0".repeat(32)}"}""", """{"hello":2,"token":"$token"}""", """{"hello":1}""",
            """{"token":"$token"}""", "GET / HTTP/1.1", "[1]", "[".repeat(50_000),
        )) {
            TestClient(dir, hello = hello).use { assertNull("$hello".take(40), it.read()) }
        }
        assertTrue(links.isEmpty())
    }

    @Test fun silentAndTricklingHelloAreCutByTheDeadline() {
        start()
        val at = System.currentTimeMillis()
        TestClient(dir, greet = false).use { assertTrue(it.closedByServer()) }
        assertTrue(System.currentTimeMillis() - at < 3_000)
        TestClient(dir, greet = false).use { c ->
            // по байту каждые 100 мс: у каждого чтения свой тайм-аут не спасает, срок общий
            val started = System.currentTimeMillis()
            try { repeat(30) { c.socket.getOutputStream().apply { write('{'.code); flush() }; Thread.sleep(100) } } catch (_: IOException) {}
            assertTrue(c.closedByServer())
            assertTrue(System.currentTimeMillis() - started < 4_000)
        }
    }

    @Test fun tooLongLineClosesTheConnectionAndTheNextClientWorks() {
        start()
        TestClient(dir).use { c ->
            c.read()
            try { c.send("""{"id":1,"do":"${"a".repeat(MAX_CLIENT_LINE)}"}""") } catch (_: IOException) {}
            assertNull(c.read())
        }
        TestClient(dir).use { c ->
            c.read()
            c.send("""{"id":1,"pad":"${"a".repeat(MAX_CLIENT_LINE - 100)}"}""")
            assertEquals(true, c.read()!!.boolean("ok"))
            c.send("not json")
            assertEquals("bad_request", c.read()!!.string("error"))
        }
    }

    @Test fun noMoreThanFourClientsAndSlotsAreFreed() {
        start()
        val four = List(4) { TestClient(dir).also { it.read() } }
        TestClient(dir).use { assertNull(it.read()) }
        four[0].close()
        wait("место освободилось") { closedSessions.get() == 1 }
        TestClient(dir).use { assertEquals(1, it.read()!!.int("hello")) }
        four.forEach { it.close() }
        wait("сессии закрыты") { closedSessions.get() == 5 }
    }

    @Test fun silentConnectionsCannotPileUp() {
        start(RemoteLimits(pending = 3, helloTimeoutMs = 3_000))
        val idle = List(3) { TestClient(dir, greet = false) }
        TestClient(dir, greet = false).use { c -> c.socket.soTimeout = 1_000; assertTrue(c.closedByServer()) }
        idle.forEach { it.close() }
    }

    @Test fun clientThatDoesNotReadIsDroppedWithoutBlockingEventsForOthers() {
        start()
        val deaf = TestClient(dir)
        wait("первый подключён") { links.size == 1 }
        val good = TestClient(dir).also { it.read() }
        wait("второй подключён") { links.size == 2 }
        val big = """{"event":"queue","x":"${"a".repeat(500_000)}"}"""
        val at = System.currentTimeMillis()
        // события не копятся и отправителя не держат
        repeat(200) { links[0].event(EventSlot.QUEUE, big) }
        assertTrue(System.currentTimeMillis() - at < 3_000)
        links[1].event(EventSlot.STATE, """{"event":"state"}""")
        assertEquals("state", good.event("state").string("event"))
        wait("глухой клиент отключён") { closedSessions.get() >= 1 }
        assertEquals(true, good.call("x").boolean("ok"))
        deaf.close(); good.close()
    }

    @Test fun flowOfRepliesToDeafClientEndsInDisconnect() {
        start(RemoteLimits(writeStallMs = 500, replies = 4))
        TestClient(dir).use {
            wait("подключён") { links.size == 1 }
            val line = """{"x":"${"a".repeat(500_000)}"}"""
            val at = System.currentTimeMillis()
            repeat(100) { links[0].reply(line) }
            assertTrue(System.currentTimeMillis() - at < 8_000)
            wait("отключён") { closedSessions.get() == 1 }
        }
    }

    @Test fun closingTheServerDropsClientsAndLogsNeverContainTheToken() {
        val s = start()
        val token = Files.readAllLines(dir.resolve("remote.port"))[1]
        TestClient(dir).use { c ->
            c.read()
            s.close()
            assertNull(c.read())
        }
        assertFalse(logs.any { token in it })
    }

    @Test fun disconnectWhileTheSessionIsBeingSetUpDoesNotDeadlock() {
        val events = Any() // замок событий, как в RemoteEvents
        val held = java.util.concurrent.CountDownLatch(1)
        val closing = java.util.concurrent.CountDownLatch(1)
        val published = java.util.concurrent.CountDownLatch(1)
        val racing = object : RemoteHandler {
            override fun greeting() = "{}"
            override fun connected(link: RemoteLink): RemoteSession {
                Thread {
                    synchronized(events) { held.countDown(); closing.await(); link.event(EventSlot.STATE, "{}") }
                    published.countDown()
                }.apply { isDaemon = true }.start()
                held.await()
                server!!.close() // связь оборвалась раньше, чем сессия вернулась серверу
                return object : RemoteSession {
                    override fun onMessage(message: JsonObject?) {}
                    override fun close() { closing.countDown(); synchronized(events) {} }
                }
            }
        }
        server = RemoteServer(dir, racing, { logs += it }).also { it.start() }
        TestClient(dir).use {
            assertTrue("взаимная блокировка", published.await(3, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test fun portFileBusyForAMomentIsReplacedAnyway() {
        // на Windows занятый читателем или антивирусом файл какое-то время не заменить; здесь то же изображает непустая папка
        val file = dir.resolve("remote.port")
        Files.createDirectories(file.resolve("busy"))
        Thread { Thread.sleep(120); Files.delete(file.resolve("busy")); Files.delete(file) }.start()
        val s = start()
        wait("файл записан") { Files.isRegularFile(file) }
        assertEquals(s.port, Files.readAllLines(file)[0].toInt())
    }

}
