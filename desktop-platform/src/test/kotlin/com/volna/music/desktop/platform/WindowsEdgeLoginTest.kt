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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Вход настоящим Microsoft Edge на Windows и локальным сайтом. Настоящий Google не используется. */
class WindowsEdgeLoginTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var dataDir: Path
    private val homeHits = AtomicInteger()
    private val logs = CopyOnWriteArrayList<String>()
    private var edge: Path? = null

    private val compat = mapOf("__COMPAT_LAYER" to "DetectorsAppHealth")

    @Before fun setUp() {
        assumeTrue(isWindows())
        edge = listOf("ProgramFiles(x86)", "ProgramFiles").mapNotNull { System.getenv(it) }
            .map { Path.of(it, "Microsoft", "Edge", "Application", "msedge.exe") }.firstOrNull { Files.isRegularFile(it) }
        // на CI пропуск недопустим
        if (System.getenv("CI") != null) assertNotNull("на CI должен быть Microsoft Edge", edge) else assumeTrue(edge != null)
        dataDir = Files.createTempDirectory("lyra edge test")
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { ex ->
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { it.write("<script>setTimeout(function(){location='/signin'},1200)</script>".toByteArray()) }
        }
        server.createContext("/signin") { ex ->
            ex.responseHeaders.add("Set-Cookie", "SAPISID=sapisid-value; Path=/; HttpOnly; Max-Age=3600")
            ex.responseHeaders.add("Set-Cookie", "HSID=hsid-value; Path=/; HttpOnly; Max-Age=3600")
            ex.responseHeaders.add("Location", "/home"); ex.sendResponseHeaders(302, -1); ex.close()
        }
        server.createContext("/home") { ex -> homeHits.incrementAndGet(); ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("ok".toByteArray()) } }
        server.createContext("/never") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("wait".toByteArray()) } }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun tearDown() {
        if (!::server.isInitialized) return
        server.stop(0)
        logs.forEach { println("  журнал: $it") }
        dataDir.toFile().deleteRecursively()
    }

    private fun cfg(path: String, prevent: Boolean = true, browser: Path = edge!!) = LoginConfig(
        loginUrl = base + path, cookieHost = "127.0.0.1", rejectedUrlFragment = "/signin/rejected", browsers = { listOf(browser) },
        timeoutMs = 90_000, pollMs = 500, settleMs = 500, preventCompatRelaunch = prevent, environment = compat,
    )

    /** Сколько процессов msedge.exe работает с профилями внутри [dir]. */
    private fun edgeProcesses(dir: Path): Int {
        val script = "@(Get-CimInstance Win32_Process -Filter \"Name='msedge.exe'\" | Where-Object { \$_.CommandLine -like '*${dir.fileName}*' }).Count"
        val p = ProcessBuilder("powershell", "-NoProfile", "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(60, TimeUnit.SECONDS)
        return out.lines().last().trim().toInt()
    }

    /** Вход на локальном сайте; затем окно закрывается так же, как пользователем (WM_CLOSE). Рядом работает посторонний Edge. */
    private fun signInAndClose(config: LoginConfig) {
        val otherDir = Files.createTempDirectory("lyra other edge")
        val other = ProcessBuilder(edge.toString(), "--user-data-dir=$otherDir", "--no-first-run", "--no-default-browser-check", "--edge-skip-compat-layer-relaunch", "about:blank").start()
        try {
            val others = ProfileBrowser(otherDir)
            runBlocking { withTimeout(30_000) { while (!others.inUse()) delay(200) } }
            val profile = dataDir.resolve("login-profile")
            val statuses = CopyOnWriteArrayList<LoginStatus>()
            val result = runBlocking {
                val job = async(Dispatchers.Default) { BrowserGoogleLogin(dataDir, { logs += it }, config).login { statuses += it } }
                withTimeout(60_000) { while (homeHits.get() == 0 && !job.isCompleted) delay(100) }
                delay(4_000)
                assertFalse("пока окно открыто, вход не должен заканчиваться", job.isCompleted)
                val browser = ProfileBrowser(profile)
                assertNotNull("главный процесс браузера найден по профилю", browser.pid())
                browser.requestClose()
                withTimeout(90_000) { job.await() }
            }
            assertTrue("ожидали Success, получили $result", result is LoginResult.Success)
            val header = (result as LoginResult.Success).cookieHeader
            assertTrue("cookie прочитаны", "SAPISID=sapisid-value" in header && "HSID=hsid-value" in header)
            assertFalse("профиль входа удалён", Files.exists(profile))
            assertEquals("не осталось процессов входа", 0, edgeProcesses(dataDir))
            assertTrue("посторонний Edge не тронут", others.inUse() && edgeProcesses(otherDir) > 0)
        } finally {
            ProfileBrowser(otherDir).processes().forEach { it.destroyForcibly() }
            other.destroyForcibly()
            Thread.sleep(1_000)
            otherDir.toFile().deleteRecursively()
        }
    }

    /** Показывает причину ошибки 0.1.0: под слоем совместимости запущенный msedge.exe выходит, а профиль держит другой процесс. */
    @Test fun diagnostics_oldBehaviourUnderCompatLayer() {
        val profile = dataDir.resolve("old")
        fun start(vararg extra: String) = ProcessBuilder(listOf(edge.toString(), "--user-data-dir=$profile", "--no-first-run", "--no-default-browser-check", "--disable-background-mode") + extra)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).also { it.environment().putAll(compat) }.start()
        val first = start("$base/never")
        try {
            val exited = first.waitFor(10, TimeUnit.SECONDS)
            Thread.sleep(2_000)
            val held = ProfileBrowser(profile).inUse()
            println("ДИАГНОСТИКА: повышенные права=${isElevated()}, Edge ${browserVersion(edge!!)}: запущенный процесс вышел=$exited, код=${if (exited) first.exitValue() else "-"}, профиль занят=$held")
            if (!exited || !held) { println("ДИАГНОСТИКА: перезапуск на этой машине не воспроизвёлся; поведение проверяется заглушкой"); return }
            // дальше старый код запускал на том же профиле headless-копию для чтения cookie
            val reader = start("--remote-debugging-port=0", "--headless=new", "about:blank")
            val readerExited = reader.waitFor(15, TimeUnit.SECONDS)
            val port = Files.exists(profile.resolve("DevToolsActivePort"))
            println("ДИАГНОСТИКА (старое поведение): headless вышел=$readerExited, порт отладки=$port")
            reader.destroyForcibly()
            assertTrue("старое поведение должно было не получить порт отладки", !port)
        } finally {
            ProfileBrowser(profile).processes().forEach { it.destroyForcibly() }
            first.destroyForcibly()
            Thread.sleep(1_000)
        }
    }

    @Test fun signIn_asShipped_underCompatLayer() = signInAndClose(cfg("/login"))

    @Test fun signIn_withoutSwitchAndVariableRemoval() = signInAndClose(cfg("/login", prevent = false))

    /** Запускалка, которая сразу выходит с кодом 0, а настоящий Edge живёт отдельно. */
    @Test fun signIn_throughLauncherThatExitsAtOnce() {
        val stub = dataDir.resolve("launcher.cmd")
        Files.writeString(stub, "@start \"\" \"$edge\" %*\r\n@exit /b 0\r\n")
        signInAndClose(cfg("/login", browser = stub))
    }

    @Test fun closingWithoutSignIn_isCancelled() {
        val statuses = CopyOnWriteArrayList<LoginStatus>()
        val profile = dataDir.resolve("login-profile")
        val result = runBlocking {
            val job = async(Dispatchers.Default) { BrowserGoogleLogin(dataDir, { logs += it }, cfg("/never")).login { statuses += it } }
            withTimeout(30_000) { while (LoginStatus.WaitingForUser !in statuses) delay(100) }
            delay(5_000)
            ProfileBrowser(profile).requestClose()
            withTimeout(90_000) { job.await() }
        }
        assertEquals(LoginResult.Cancelled, result)
        assertFalse(Files.exists(profile))
        assertEquals(0, edgeProcesses(dataDir))
    }
}
