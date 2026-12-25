package com.volna.music.desktop.platform

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** Вход проверяется настоящим Chromium и локальным сайтом, который сам ставит cookie. Настоящий Google не используется. */
class GoogleLoginTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var dataDir: Path
    private val reports = CopyOnWriteArrayList<String>()
    private val logs = CopyOnWriteArrayList<String>()
    private val homeHits = java.util.concurrent.atomic.AtomicInteger()

    private val browser: Path? = (System.getProperty("lyra.test.browser")?.takeIf { it.isNotBlank() } ?: "/opt/pw-browsers/chromium-1243/chrome-linux64/chrome")
        .let { Path.of(it) }.takeIf { Files.isExecutable(it) }

    @Before fun setUp() {
        dataDir = Files.createTempDirectory("lyra-login-test")
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { ex ->
            val html = "<html><body>вход<script>fetch('/report?webdriver='+navigator.webdriver);setTimeout(function(){location='/signin'},1200)</script></body></html>"
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { it.write(html.toByteArray()) }
        }
        server.createContext("/signin") { ex ->
            ex.responseHeaders.add("Set-Cookie", "SAPISID=sapisid-value; Path=/; HttpOnly; Max-Age=3600")
            ex.responseHeaders.add("Set-Cookie", "HSID=hsid-value; Path=/; HttpOnly; Max-Age=3600")
            ex.responseHeaders.add("Set-Cookie", "VISITOR=v1; Path=/; Max-Age=3600")
            ex.responseHeaders.add("Set-Cookie", "SCOPED=x; Path=/other; Max-Age=3600")
            ex.responseHeaders.add("Location", "/home"); ex.sendResponseHeaders(302, -1); ex.close()
        }
        server.createContext("/home") { ex -> homeHits.incrementAndGet(); ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("ok".toByteArray()) } }
        server.createContext("/never") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("ждём".toByteArray()) } }
        server.createContext("/reject") { ex -> ex.responseHeaders.add("Location", "/v3/signin/rejected"); ex.sendResponseHeaders(302, -1); ex.close() }
        server.createContext("/v3/signin/rejected") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("Не удалось войти".toByteArray()) } }
        server.createContext("/report") { ex -> reports += ex.requestURI.query.orEmpty(); ex.sendResponseHeaders(204, -1); ex.close() }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun tearDown() { server.stop(0); dataDir.toFile().deleteRecursively() }

    private fun cfg(path: String, browsers: () -> List<Path> = { listOfNotNull(browser) }, timeoutMs: Long = 60_000, portWaitMs: Long = 20_000, mode: LoginMode = LoginMode.CLOSE_THEN_READ) = LoginConfig(
        loginUrl = base + path, cookieHost = "127.0.0.1", rejectedUrlFragment = "/signin/rejected", browsers = browsers,
        extraArgs = listOf("--headless=new", "--no-sandbox", "--disable-gpu", "--password-store=basic"),
        timeoutMs = timeoutMs, portWaitMs = portWaitMs, pollMs = 300, settleMs = 500, mode = mode, noWindowSeconds = 0, appearMs = 2_000,
    )

    private fun login(c: LoginConfig, statuses: MutableList<LoginStatus> = mutableListOf()) =
        runBlocking { withTimeout(90_000) { BrowserGoogleLogin(dataDir, { logs += it }, c).login { statuses += it } } }

    /** «Пользователь закрыл окно»: штатное завершение главного процесса (SIGTERM), как закрытие окна — cookie успевают сброситься на диск. */
    private fun closeWindow() {
        val main = ProcessHandle.allProcesses().filter { val c = it.info().commandLine().orElse(""); dataDir.toString() in c && "--type=" !in c && "--remote-debugging-port" !in c }.findFirst().get()
        main.destroy()
    }

    private fun profileGone() = assertFalse("профиль входа должен быть удалён", Files.exists(dataDir.resolve("login-profile")))

    private fun assertNoBrowserLeft() {
        val left = ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains(dataDir.toString()) }.count()
        assertEquals("процессы браузера должны завершиться", 0L, left)
    }

    @Test fun success_signInThenCloseWindow_readsOnlyMatchingCookies_deletesProfile() {
        assumeTrue(browser != null)
        val statuses = CopyOnWriteArrayList<LoginStatus>()
        val r = runBlocking {
            val job = async(Dispatchers.Default) { BrowserGoogleLogin(dataDir, { logs += it }, cfg("/login")).login { statuses += it } }
            withTimeout(30_000) { while (homeHits.get() == 0) delay(100) } // сайт выдал cookie и перенаправил на /home
            delay(3000); closeWindow()
            withTimeout(60_000) { job.await() }
        }
        assertSuccess(r, statuses)
    }

    @Test fun liveMode_success_finishesWithoutClosingWindow() {
        assumeTrue(browser != null)
        val statuses = mutableListOf<LoginStatus>()
        assertSuccess(login(cfg("/login", mode = LoginMode.LIVE), statuses), statuses)
        println("navigator.webdriver в режиме LIVE (порт отладки при входе): $reports")
    }

    private fun assertSuccess(r: LoginResult, statuses: List<LoginStatus>) {
        assertTrue("ожидали Success, получили $r", r is LoginResult.Success)
        val header = (r as LoginResult.Success).cookieHeader
        assertTrue(header, "SAPISID=sapisid-value" in header && "HSID=hsid-value" in header && "VISITOR=v1" in header)
        assertFalse("cookie с чужим путём не берём", "SCOPED" in header)
        assertEquals(listOf(LoginStatus.OpeningBrowser, LoginStatus.WaitingForUser, LoginStatus.ReadingSession), statuses)
        profileGone(); assertNoBrowserLeft()
        assertTrue("в журнал не должны попасть cookie", logs.none { "sapisid-value" in it || "hsid-value" in it })
    }

    @Test fun closingWindow_isCancelled_andProfileDeleted() {
        assumeTrue(browser != null)
        val statuses = CopyOnWriteArrayList<LoginStatus>()
        val result = runBlocking {
            val job = async(Dispatchers.Default) { BrowserGoogleLogin(dataDir, { logs += it }, cfg("/never")).login { statuses += it } }
            withTimeout(30_000) { while (LoginStatus.WaitingForUser !in statuses) delay(100) }
            delay(500); closeWindow()
            withTimeout(60_000) { job.await() }
        }
        assertEquals(LoginResult.Cancelled, result)
        profileGone(); assertNoBrowserLeft()
    }

    @Test fun timeout_isFailedWithRussianMessage() {
        assumeTrue(browser != null)
        val r = login(cfg("/never", timeoutMs = 3_000))
        assertTrue("$r", r is LoginResult.Failed && r.reason == "timeout" && "истекло" in r.userMessage)
        profileGone(); assertNoBrowserLeft()
    }

    @Test fun liveMode_googleRejection_isFailed() {
        assumeTrue(browser != null)
        val r = login(cfg("/reject", mode = LoginMode.LIVE))
        assertTrue("$r", r is LoginResult.Failed && r.reason == "rejected" && "Google отказал" in r.userMessage)
        profileGone(); assertNoBrowserLeft()
    }

    @Test fun coroutineCancellation_closesBrowserAndDeletesProfile() {
        assumeTrue(browser != null)
        val statuses = CopyOnWriteArrayList<LoginStatus>()
        runBlocking {
            val job = launch(Dispatchers.Default, start = CoroutineStart.DEFAULT) { BrowserGoogleLogin(dataDir, { logs += it }, cfg("/never")).login { statuses += it } }
            withTimeout(30_000) { while (LoginStatus.WaitingForUser !in statuses) delay(100) }
            job.cancelAndJoin()
        }
        profileGone(); assertNoBrowserLeft()
    }

    @Test fun noBrowser_isFailed() {
        val r = login(cfg("/login", browsers = { listOf(dataDir.resolve("missing-browser.exe")) }))
        assertTrue("$r", r is LoginResult.Failed && r.reason == "no_browser" && "Edge" in r.userMessage)
    }

    @Test fun portNeverOpens_isFailed() {
        assumeTrue(!isWindows())
        val fake = dataDir.resolve("fake-browser.sh")
        Files.writeString(fake, "#!/bin/sh\nsleep 30\n"); fake.toFile().setExecutable(true)
        val r = login(cfg("/login", browsers = { listOf(fake) }, portWaitMs = 1_500, mode = LoginMode.LIVE))
        assertTrue("$r", r is LoginResult.Failed && r.reason == "port_timeout" && "не ответил" in r.userMessage)
        profileGone()
    }

    @Test fun browserExitsAtOnce_isFailed() {
        assumeTrue(!isWindows())
        val fake = dataDir.resolve("fake-exit.sh")
        Files.writeString(fake, "#!/bin/sh\nexit 3\n"); fake.toFile().setExecutable(true)
        val r = login(cfg("/login", browsers = { listOf(fake) }))
        assertTrue("$r", r is LoginResult.Failed && r.reason == "window_exited")
        profileGone()
    }

    @Test fun launcherThatExitsAtOnce_isNotTreatedAsClosedWindow() {
        assumeTrue(browser != null && !isWindows())
        val stub = dataDir.resolve("relaunch.sh")
        Files.writeString(stub, "#!/bin/sh\n'$browser' \"$@\" >/dev/null 2>&1 &\nexit 0\n"); stub.toFile().setExecutable(true)
        homeHits.set(0)
        val statuses = CopyOnWriteArrayList<LoginStatus>()
        val r = runBlocking {
            val job = async(Dispatchers.Default) { BrowserGoogleLogin(dataDir, { logs += it }, cfg("/login", browsers = { listOf(stub) })).login { statuses += it } }
            withTimeout(30_000) { while (homeHits.get() == 0) delay(100) }
            delay(3000)
            assertFalse("окно ещё открыто, вход не должен заканчиваться", job.isCompleted)
            closeWindow()
            withTimeout(60_000) { job.await() }
        }
        assertSuccess(r, statuses)
    }

    /** Подтверждение, что защита DevTools осталась включённой: подключение с чужим Origin отвергается, без Origin работает. */
    @Test fun devToolsPort_isLoopbackOnly_andChecksOrigin() {
        assumeTrue(browser != null)
        val profile = Files.createTempDirectory("lyra-origin-test")
        val p = ProcessBuilder(browser.toString(), "--user-data-dir=$profile", "--remote-debugging-port=0", "--no-first-run", "--headless=new", "--no-sandbox", "--disable-gpu", "about:blank")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val file = profile.resolve("DevToolsActivePort")
            val t0 = System.currentTimeMillis()
            while (!Files.exists(file) && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(100)
            Thread.sleep(300)
            val lines = Files.readAllLines(file)
            val url = "ws://127.0.0.1:${lines[0].trim()}${lines[1].trim()}"
            CdpClient.connect(url).use { assertNotNull(it.call("Browser.getVersion")["product"]) }
            val http = java.net.http.HttpClient.newHttpClient()
            val denied = runCatching {
                http.newWebSocketBuilder().header("Origin", "http://evil.example").buildAsync(java.net.URI.create(url), object : java.net.http.WebSocket.Listener {}).get(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            assertTrue("подключение с чужим Origin должно быть отвергнуто", denied.isFailure)
            // слушает только loopback
            val listeners = Files.readAllLines(Path.of("/proc/net/tcp")).drop(1).map { it.trim().split(Regex("\\s+")) }
                .filter { it[3] == "0A" && it[1].substringAfter(':').toInt(16) == lines[0].trim().toInt() }
            assertTrue(listeners.isNotEmpty() && listeners.all { it[1].startsWith("0100007F") })
        } finally {
            p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly(); p.waitFor()
            profile.toFile().deleteRecursively()
        }
    }
}
