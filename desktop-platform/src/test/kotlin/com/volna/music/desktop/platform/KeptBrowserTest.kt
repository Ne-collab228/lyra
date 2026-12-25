package com.volna.music.desktop.platform

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private val edge: Path? = listOf("ProgramFiles(x86)", "ProgramFiles").mapNotNull { System.getenv(it) }
    .map { Path.of(it, "Microsoft", "Edge", "Application", "msedge.exe") }.firstOrNull { Files.isRegularFile(it) }

/** Мест под профиль два, основной не трогается: без браузера. */
class ProfileSlotsTest {
    private val dir = Files.createTempDirectory("lyra-slots")
    private val slots = ProfileSlots(dir) {}

    @After fun tearDown() { dir.toFile().deleteRecursively() }

    private fun fill(p: Path) { Files.createDirectories(p); Files.writeString(p.resolve("x"), "1") }

    @Test(timeout = 240_000) fun newLoginNeverUsesTheActiveSlotAndStartupKeepsIt() {
        assertNull(slots.active())
        val first = slots.freeSlot()
        fill(first)
        slots.write(KeptState(first.fileName.toString(), Path.of("msedge.exe"), 5))
        assertEquals(5L, slots.active()?.refreshedAt)
        val second = slots.freeSlot()
        assertFalse(first == second)
        fill(second)
        cleanupLoginLeftovers(dir) {}
        assertTrue(Files.exists(first.resolve("x")))
        assertFalse(Files.exists(second))
        slots.removeAll()
        assertNull(slots.active())
        assertFalse(Files.exists(slots.root))
    }

    @Test(timeout = 240_000) fun unreadableStateDeletesNoProfile() {
        fill(slots.dir("p1")); fill(slots.dir("p2"))
        Files.writeString(slots.root.resolve("state.properties"), "мусор")
        assertTrue(slots.unreadable())
        cleanupLoginLeftovers(dir) {}
        assertTrue(Files.exists(slots.dir("p1").resolve("x")) && Files.exists(slots.dir("p2").resolve("x")))
        slots.removeAll()
        assertFalse(Files.exists(slots.root))
    }

    @Test(timeout = 240_000) fun shortestCookieTermIsTaken() {
        val c = listOf(
            BrowserCookie("__Secure-1PSIDRTS", "v", ".youtube.com", "/", 200),
            BrowserCookie("__Secure-3PSIDRTS", "v", ".youtube.com", "/", 100),
            BrowserCookie("__Secure-1PSIDRTS", "v", ".google.com", "/", 50),
            BrowserCookie("__Secure-1PSIDTS", "v", ".youtube.com", "/", 10),
        )
        assertEquals(100_000L, shortLivedExpiry(c, "music.youtube.com"))
        assertNull(shortLivedExpiry(c.takeLast(1), "music.youtube.com"))
    }

    @Test(timeout = 240_000) fun refreshIsDoneOnlyWhenEveryShortCookieIsReplaced() {
        val host = "music.youtube.com"
        fun c(name: String, value: String, domain: String = ".youtube.com") = BrowserCookie(name, value, domain, "/")
        val before = mapOf("__Secure-1PSIDRTS@.youtube.com" to "a", "__Secure-3PSIDRTS@.youtube.com" to "b")
        assertTrue(shortLivedRotated(before, listOf(c("__Secure-1PSIDRTS", "a2"), c("__Secure-3PSIDRTS", "b2")), host))
        assertFalse(shortLivedRotated(before, listOf(c("__Secure-1PSIDRTS", "a2"), c("__Secure-3PSIDRTS", "b")), host))
        assertTrue("появилась вместо истёкшей и стёртой", shortLivedRotated(emptyMap(), listOf(c("__Secure-1PSIDRTS", "n")), host))
        assertFalse("без коротких cookie судить не по чему", shortLivedRotated(before, listOf(c("__Secure-1PSIDTS", "x")), host))
        assertFalse(shortLivedRotated(before, listOf(c("__Secure-1PSIDRTS", "a2", ".google.com")), host))
    }

    @Test(timeout = 240_000) fun closingJobKillsTheProcess() {
        assumeTrue(isWindows())
        val p = ProcessBuilder("ping", "-n", "60", "127.0.0.1").redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val job = KillOnCloseJob.attach(p) { println(it) }
            assertNotNull(job)
            assertTrue(p.isAlive)
            job!!.close()
            assertTrue(p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            p.destroyForcibly()
        }
    }

    @Test(timeout = 240_000) fun onlyCachesArePruned() {
        val p = dir.resolve("profile")
        fill(p.resolve("Default/Cache")); fill(p.resolve("Default/Network"))
        assertFalse(pruneProfile(p, 1_000))
        assertTrue(pruneProfile(p, 0))
        assertFalse(Files.exists(p.resolve("Default/Cache")))
        assertTrue(Files.exists(p.resolve("Default/Network/x")))
    }
}

/**
 * Настоящий Microsoft Edge, но только скрытый (окна не появляются), и локальная поддельная страница.
 * «Вход» идёт запасным режимом с портом отладки и `--headless=new`; видимое окно проверяет [WindowsEdgeLoginTest].
 */
class KeptEdgeHeadlessTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var dataDir: Path
    private val logs = CopyOnWriteArrayList<String>()
    private val rotation = AtomicInteger()
    private val homeHits = AtomicInteger()
    private val signedOut = AtomicBoolean()
    private val hang = AtomicBoolean()
    private val shortCookie = AtomicBoolean()
    private val lateCookie = AtomicBoolean()

    @Before fun setUp() {
        assumeTrue(isWindows() && edge != null)
        dataDir = Files.createTempDirectory("lyra kept test")
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/login") { ex ->
            ex.responseHeaders.add("Set-Cookie", "SAPISID=sapisid-secret; Path=/; HttpOnly; Max-Age=3600")
            ex.responseHeaders.add("Set-Cookie", "PSIDTS=rot-0; Path=/; Max-Age=3600")
            ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("ok".toByteArray()) }
        }
        server.createContext("/home") { ex ->
            homeHits.incrementAndGet()
            if (hang.get()) Thread.sleep(30_000)
            val signed = !signedOut.get() && "SAPISID=sapisid-secret" in ex.requestHeaders.getFirst("Cookie").orEmpty()
            if (signed) ex.responseHeaders.add("Set-Cookie", "PSIDTS=rot-${rotation.incrementAndGet()}; Path=/; Max-Age=3600")
            if (signed && shortCookie.get()) ex.responseHeaders.add("Set-Cookie", "PSIDRTS=rts-${rotation.get()}; Path=/; Max-Age=600")
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, 0)
            val late = if (lateCookie.get()) "setTimeout(function(){document.cookie='LATE=1; path=/'},1500);" else ""
            ex.responseBody.use { it.write("<script>var ytcfg={get:function(k){return k==='LOGGED_IN'?$signed:null}};$late</script>".toByteArray()) }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun tearDown() {
        if (!::server.isInitialized) return
        server.stop(0)
        val slots = ProfileSlots(dataDir) {}
        listOf("p1", "p2").forEach { slots.killProcesses(slots.dir(it)) }
        logs.forEach { println("  журнал: $it") }
        Thread.sleep(500)
        dataDir.toFile().deleteRecursively()
    }

    private fun cfg(pageSettleMs: Long = 500) = LoginConfig(
        loginUrl = "$base/login", cookieHost = "127.0.0.1", rejectedUrlFragment = "/signin/rejected", browsers = { listOf(edge!!) },
        extraArgs = listOf("--headless=new"), mode = LoginMode.LIVE, pollMs = 300, settleMs = 300, noWindowSeconds = 0,
        homeUrl = "$base/home", pageSettleMs = pageSettleMs, freshSettleMs = pageSettleMs, pageWaitMs = 15_000,
    )

    private fun leftProcesses() = ProcessHandle.allProcesses().filter { p ->
        ProfileBrowser(dataDir.resolve("browser/p1")).pid() == p.pid() || ProfileBrowser(dataDir.resolve("browser/p2")).pid() == p.pid()
    }.count()

    @Test(timeout = 240_000) fun loginKeepsProfileAndHiddenRefreshReadsNewCookies() = runBlocking {
        val cfg = cfg()
        val slots = ProfileSlots(dataDir) { logs += it }
        val login = BrowserGoogleLogin(dataDir, { logs += it }, cfg, slots)
        val kept = KeptEdge(slots, { logs += it }, cfg)

        val result = withTimeout(90_000) { login.login {} }
        assertTrue("$result", result is LoginResult.Success)
        assertFalse("пока приложение не приняло вход, профиль не основной", kept.hasProfile())
        assertTrue(kept.adopt())
        assertTrue(kept.hasProfile())
        val profile = dataDir.resolve("browser/p1")
        assertTrue("профиль сохранён", Files.isDirectory(profile))

        repeat(2) {
            val before = rotation.get()
            val hits = homeHits.get()
            val r = withTimeout(90_000) { kept.refresh() }
            assertTrue("$r", r is BrowserRefresh.Cookies)
            val header = (r as BrowserRefresh.Cookies).cookieHeader
            assertTrue("cookie из сохранённого профиля", "SAPISID=sapisid-secret" in header)
            assertTrue("значение обновлено браузером", rotation.get() > before && "PSIDTS=rot-${rotation.get()}" in header)
            assertEquals("скрытый браузер закрыт", 0L, leftProcesses())
            assertEquals("cookie обновились с первой загрузки: второй не нужно", 1, homeHits.get() - hits)
        }
        assertTrue("профиль остаётся", Files.isDirectory(profile))

        // права: только текущий пользователь и система
        val owners = Files.getFileAttributeView(dataDir.resolve("browser"), AclFileAttributeView::class.java).acl.map { it.principal().name }.toSet()
        assertTrue("$owners", owners.size <= 2 && owners.any { it.endsWith("\\" + System.getProperty("user.name"), ignoreCase = true) })
        // в профиле нет учётной записи Microsoft, под которой Edge входит сам
        val prefs = Files.readString(profile.resolve("Default/Preferences"))
        assertFalse(Regex("\"account_info\":\\[\\{").containsMatchIn(prefs))

        assertNotNull(logs.firstOrNull { "PSIDTS (127.0.0.1, до " in it })
        assertTrue("в журнале нет значений", logs.none { "sapisid-secret" in it || "rot-" in it })
        println("размер профиля: ${profile.toFile().walkBottomUp().filter { it.isFile }.sumOf { it.length() } / 1024} КБ")

        signedOut.set(true)
        val loads = homeHits.get()
        assertEquals(BrowserRefresh.SignedOut, withTimeout(90_000) { kept.refresh() })
        assertEquals("без обновления cookie — вторая загрузка мимо кэша", 2, homeHits.get() - loads)

        // выход: всё удаляется
        kept.forget()
        assertFalse(kept.hasProfile())
        assertFalse(Files.exists(dataDir.resolve("browser")))
    }

    @Test(timeout = 240_000) fun replacedCookiesAreHandedOverWhileBrowserKeepsRunning() = runBlocking {
        shortCookie.set(true)
        val cfg = cfg(pageSettleMs = 4_000)
        val slots = ProfileSlots(dataDir) { logs += it }
        val login = BrowserGoogleLogin(dataDir, { logs += it }, cfg, slots)
        val kept = KeptEdge(slots, { logs += it }, cfg)
        assertTrue(withTimeout(90_000) { login.login {} } is LoginResult.Success)
        kept.adopt()
        lateCookie.set(true)
        val before = rotation.get()
        val hits = homeHits.get()
        var early: BrowserRefresh.Cookies? = null
        var earlyAt = 0L
        val r = withTimeout(90_000) { kept.refresh { early = it; earlyAt = System.nanoTime() } }
        val after = (System.nanoTime() - earlyAt) / 1_000_000
        println("браузер прожил после отдачи cookie: $after мс")
        val first = checkNotNull(early) { "cookie не отданы до закрытия" }
        assertTrue("PSIDRTS=rts-${rotation.get()}" in first.cookieHeader && rotation.get() > before)
        assertFalse("LATE=1" in first.cookieHeader)
        assertTrue("$r", r is BrowserRefresh.Cookies)
        assertTrue("перед закрытием cookie прочитаны ещё раз", "LATE=1" in (r as BrowserRefresh.Cookies).cookieHeader)
        assertTrue("пауза после замены сохранена: $after", after >= 3_900)
        assertEquals(1, homeHits.get() - hits)
        assertEquals(0L, leftProcesses())
    }

    @Test(timeout = 240_000) fun forgetAndStopDuringRefreshLeaveNoBrowser() = runBlocking {
        val cfg = cfg()
        val slots = ProfileSlots(dataDir) { logs += it }
        val login = BrowserGoogleLogin(dataDir, { logs += it }, cfg, slots)
        val kept = KeptEdge(slots, { logs += it }, cfg)
        assertTrue(withTimeout(90_000) { login.login {} } is LoginResult.Success)
        kept.adopt()
        hang.set(true)
        val cancelled = async(Dispatchers.Default) { kept.refresh() }
        withTimeout(30_000) { while (leftProcesses() == 0L) delay(100) }
        delay(1_500)
        cancelled.cancel()
        withTimeout(30_000) { cancelled.join() }
        assertEquals("отмена закрывает браузер", 0L, leftProcesses())

        val closing = async(Dispatchers.Default) { kept.refresh() }
        withTimeout(30_000) { while (leftProcesses() == 0L) delay(100) }
        delay(1_500)
        val started = System.nanoTime()
        kept.stopNow(1_200)
        val ms = (System.nanoTime() - started) / 1_000_000
        println("остановка при закрытии: $ms мс")
        assertTrue("$ms", ms < 2_500)
        withTimeout(30_000) { closing.await() }
        assertEquals(0L, leftProcesses())
        assertTrue("профиль при закрытии остаётся", kept.hasProfile())
    }
}
