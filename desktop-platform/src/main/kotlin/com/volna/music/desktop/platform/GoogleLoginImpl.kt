package com.volna.music.desktop.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Настройки входа. В продакшене — Google/YouTube; тесты подставляют локальный сайт и Chromium из окружения. */
internal class LoginConfig(
    val loginUrl: String,
    /** Хост, для которого собирается заголовок Cookie (как CookieManager.getCookie для music.youtube.com). */
    val cookieHost: String,
    /** Фрагмент адреса страницы, по которому Google сообщает об отказе во входе. */
    val rejectedUrlFragment: String,
    val browsers: () -> List<Path>,
    val extraArgs: List<String> = emptyList(),
    val timeoutMs: Long = 10 * 60_000L,
    val portWaitMs: Long = 20_000L,
    val pollMs: Long = 1_000L,
    val settleMs: Long = 2_500L,
    val mode: LoginMode = LoginMode.CLOSE_THEN_READ,
    /** Через сколько секунд без видимых окон браузера (процесс при этом жив) считать окно закрытым. 0 — не проверять. */
    val noWindowSeconds: Int = 10,
) {
    companion object {
        fun production() = LoginConfig(
            loginUrl = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true" +
                "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F",
            cookieHost = "music.youtube.com",
            rejectedUrlFragment = "/signin/rejected",
            browsers = ::windowsBrowsers,
            mode = if (System.getenv("LYRA_LOGIN_LIVE") == "1") LoginMode.LIVE else LoginMode.CLOSE_THEN_READ,
        )

        /** Edge есть в каждой Windows 11, поэтому он первый; Chrome — запасной. Путь можно задать переменной LYRA_BROWSER. */
        private fun windowsBrowsers(): List<Path> {
            val out = mutableListOf<Path>()
            System.getenv("LYRA_BROWSER")?.takeIf { it.isNotBlank() }?.let { out.add(Path.of(it)) }
            val roots = listOf("ProgramFiles(x86)", "ProgramFiles", "LocalAppData").mapNotNull { System.getenv(it) }
            for (r in roots) out.add(Path.of(r, "Microsoft", "Edge", "Application", "msedge.exe"))
            for (r in roots) out.add(Path.of(r, "Google", "Chrome", "Application", "chrome.exe"))
            return out
        }
    }
}

internal enum class LoginMode {
    /**
     * Основной режим. Окно входа открывается БЕЗ порта отладки: с портом Chromium выставляет navigator.webdriver=true,
     * а Google отказывает во входе браузерам, помеченным как управляемые автоматикой. Пользователь входит и закрывает окно;
     * затем тот же одноразовый профиль открывается невидимо (headless) с портом отладки только чтобы прочитать cookie.
     */
    CLOSE_THEN_READ,
    /** Запасной режим (LYRA_LOGIN_LIVE=1): порт отладки уже во время входа, вход завершается автоматически, без закрытия окна. */
    LIVE,
}

private val SIGNING = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

/**
 * Вход в Google в отдельном окне Edge/Chrome с одноразовым профилем внутри папки данных Lyra.
 * Профиль обычного браузера пользователя не трогается. Порт отладки: только loopback, выбирается ОС (0),
 * проверка Origin не отключается, браузер закрывается и профиль удаляется сразу после входа, отмены или сбоя.
 */
internal class BrowserGoogleLogin(dataDir: Path, private val log: (String) -> Unit, private val cfg: LoginConfig) : GoogleLogin {
    private val profileDir: Path = dataDir.resolve("login-profile")

    /**
     * Безопасно вызывать из потока интерфейса: вся работа (запуск браузера, ожидание, закрытие, удаление профиля) идёт на Dispatchers.IO.
     * [onStatus] вызывается из потока IO.
     */
    override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult = withContext(Dispatchers.IO) { loginOnIo(onStatus) }

    private suspend fun loginOnIo(onStatus: (LoginStatus) -> Unit): LoginResult {
        onStatus(LoginStatus.OpeningBrowser)
        val browser = cfg.browsers().firstOrNull { Files.isRegularFile(it) }
            ?: return LoginResult.Failed("no_browser", "Не найден Microsoft Edge или Google Chrome. Установите один из них или вставьте cookie вручную.")
        // остаток от прошлого запуска, если он оборвался: вторая копия сессии на диске не нужна
        deleteProfile()
        val hook = Thread { deleteProfileQuietly() }
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        val run = Run()
        try {
            withContext(Dispatchers.IO) { Files.createDirectories(profileDir) }
            return when (cfg.mode) {
                LoginMode.LIVE -> liveFlow(browser, run, onStatus)
                LoginMode.CLOSE_THEN_READ -> closeThenReadFlow(browser, run, onStatus)
            }
        } finally {
            withContext(NonCancellable) {
                run.cdp?.let { c -> runCatching { c.call("Browser.close", timeoutMs = 1500) }; c.close() }
                run.process?.let { shutdown(it) }
                deleteProfile()
                runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
            }
        }
    }

    private class Run { var process: Process? = null; var cdp: CdpClient? = null }

    private val failedToTalk = LoginResult.Failed("cdp_connect", "Не удалось связаться с браузером. Попробуйте ещё раз или вставьте cookie вручную.")

    private suspend fun launch(browser: Path, run: Run, url: String, debug: Boolean, headless: Boolean): Process? {
        val cmd = mutableListOf(browser.toString(), "--user-data-dir=$profileDir", "--no-first-run", "--no-default-browser-check", "--disable-background-mode")
        if (debug) cmd += "--remote-debugging-port=0"
        if (headless) cmd += "--headless=new" else cmd += "--window-size=560,820"
        // для тестов: дополнительные флаги (--no-sandbox и т. п.); в продакшене пусто
        cmd += cfg.extraArgs.filter { !(headless && it.startsWith("--headless")) }
        cmd += url
        return try {
            withContext(Dispatchers.IO) { ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }
                .also { run.process = it; log("вход: запущен ${browser.fileName} (отладка=$debug, скрыто=$headless)") }
        } catch (e: IOException) {
            log("браузер не запустился: ${e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun openDevTools(p: Process, run: Run): LoginResult.Failed? {
        val wsUrl = waitForDevToolsPort(p) ?: return if (!p.isAlive) {
            LoginResult.Failed("browser_exited", "Браузер закрылся сразу после запуска. Попробуйте ещё раз или вставьте cookie вручную.")
        } else {
            LoginResult.Failed("port_timeout", "Браузер запустился, но не ответил приложению. Закройте окно и попробуйте снова или вставьте cookie вручную.")
        }
        try {
            run.cdp = runInterruptible(Dispatchers.IO) { CdpClient.connect(wsUrl) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("CDP: ${e.javaClass.simpleName}")
            return failedToTalk
        }
        return null
    }

    private suspend fun liveFlow(browser: Path, run: Run, onStatus: (LoginStatus) -> Unit): LoginResult {
        val p = launch(browser, run, cfg.loginUrl, debug = true, headless = false)
            ?: return LoginResult.Failed("launch_failed", "Не удалось запустить ${browser.fileName}. Вставьте cookie вручную.")
        openDevTools(p, run)?.let { return it }
        onStatus(LoginStatus.WaitingForUser)
        return waitForSession(p, run.cdp!!, onStatus)
    }

    private suspend fun closeThenReadFlow(browser: Path, run: Run, onStatus: (LoginStatus) -> Unit): LoginResult {
        val p = launch(browser, run, cfg.loginUrl, debug = false, headless = false)
            ?: return LoginResult.Failed("launch_failed", "Не удалось запустить ${browser.fileName}. Вставьте cookie вручную.")
        onStatus(LoginStatus.WaitingForUser)
        val started = System.nanoTime()
        val deadline = started + cfg.timeoutMs * 1_000_000
        var sawWindow = false
        var noWindowTicks = 0
        while (p.isAlive) {
            if (System.nanoTime() > deadline) {
                return LoginResult.Failed("timeout", "Время ожидания входа истекло. Попробуйте ещё раз или вставьте cookie вручную.")
            }
            // Edge может остаться жить в фоне после закрытия окна: тогда ориентируемся на отсутствие видимых окон
            if (cfg.noWindowSeconds > 0) {
                val windows = visibleWindowCount((listOf(p.toHandle()) + p.descendants().toList()).map { it.pid() }.toSet())
                if (windows > 0) { sawWindow = true; noWindowTicks = 0 } else if (windows == 0 && sawWindow) noWindowTicks++
                if (noWindowTicks * 0.5 >= cfg.noWindowSeconds) break
            }
            delay(500)
        }
        val quick = (System.nanoTime() - started) < 3_000_000_000L
        if (!p.isAlive && quick && p.exitValue() != 0) {
            return LoginResult.Failed("browser_exited", "Браузер закрылся сразу после запуска. Попробуйте ещё раз или вставьте cookie вручную.")
        }
        onStatus(LoginStatus.ReadingSession)
        shutdown(p) // дождаться выхода всех процессов окна: cookie сбрасываются на диск при закрытии
        run.process = null
        val reader = launch(browser, run, "about:blank", debug = true, headless = true)
            ?: return LoginResult.Failed("launch_failed", "Не удалось запустить ${browser.fileName}. Вставьте cookie вручную.")
        openDevTools(reader, run)?.let { return it }
        val header = try {
            readHeader(run.cdp!!)
        } catch (e: IOException) {
            log("чтение cookie: ${e.javaClass.simpleName}")
            return failedToTalk
        }
        // окно закрыли, а входа не было
        return if (header == null) LoginResult.Cancelled else LoginResult.Success(header)
    }

    private suspend fun waitForDevToolsPort(p: Process): String? {
        val file = profileDir.resolve("DevToolsActivePort")
        val deadline = System.nanoTime() + cfg.portWaitMs * 1_000_000
        while (System.nanoTime() < deadline) {
            val lines = runCatching { Files.readAllLines(file) }.getOrNull()
            if (lines != null && lines.size >= 2) {
                val port = lines[0].trim().toIntOrNull()
                if (port != null && port in 1..65535 && lines[1].startsWith("/devtools/browser/")) return "ws://127.0.0.1:$port${lines[1].trim()}"
            }
            if (!p.isAlive) return null
            delay(150)
        }
        return null
    }

    private suspend fun waitForSession(p: Process, cdp: CdpClient, onStatus: (LoginStatus) -> Unit): LoginResult {
        val deadline = System.nanoTime() + cfg.timeoutMs * 1_000_000
        var failures = 0
        var noPages = 0
        while (System.nanoTime() < deadline) {
            if (!p.isAlive) return LoginResult.Cancelled
            try {
                val header = readHeader(cdp)
                if (header != null) {
                    onStatus(LoginStatus.ReadingSession)
                    delay(cfg.settleMs) // остальные cookie дописываются после перехода на music.youtube.com
                    return LoginResult.Success(readHeader(cdp) ?: header)
                }
                val urls = pageUrls(cdp)
                if (urls.any { cfg.rejectedUrlFragment in it }) {
                    return LoginResult.Failed("rejected", "Google отказал во входе из этого браузера. Попробуйте ещё раз или вставьте cookie вручную.")
                }
                // окно закрыли, а процесс остался в фоне (Edge может продолжать работу): вкладок больше нет — это отмена
                noPages = if (urls.isEmpty()) noPages + 1 else 0
                if (noPages >= 3) return LoginResult.Cancelled
                failures = 0
            } catch (e: IOException) {
                if (!p.isAlive) return LoginResult.Cancelled
                if (++failures >= 5) return LoginResult.Failed("cdp_lost", "Связь с браузером потеряна. Попробуйте ещё раз или вставьте cookie вручную.")
            }
            delay(cfg.pollMs)
        }
        return LoginResult.Failed("timeout", "Время ожидания входа истекло. Попробуйте ещё раз или вставьте cookie вручную.")
    }

    /** Заголовок Cookie для [LoginConfig.cookieHost] или null, пока ключа подписи нет. */
    private suspend fun readHeader(cdp: CdpClient): String? {
        val cookies = runInterruptible(Dispatchers.IO) { cdp.call("Storage.getCookies").cookies() }
        return buildCookieHeader(cookies, cfg.cookieHost)
    }

    private suspend fun pageUrls(cdp: CdpClient): List<String> =
        runInterruptible(Dispatchers.IO) {
            cdp.call("Target.getTargets")["targetInfos"]?.jsonArray.orEmpty().map { it.jsonObject }
                .filter { it["type"]?.jsonPrimitive?.content == "page" }
                .map { it["url"]?.jsonPrimitive?.content.orEmpty() }
        }

    private fun shutdown(p: Process) {
        val tree = p.descendants().toList()
        runCatching { p.waitFor(3, TimeUnit.SECONDS) }
        tree.forEach { runCatching { it.destroyForcibly() } }
        runCatching { p.destroyForcibly() }
        runCatching { p.waitFor(3, TimeUnit.SECONDS) }
        tree.forEach { h -> runCatching { h.onExit().get(3, TimeUnit.SECONDS) } }
    }

    private fun deleteProfileQuietly() { runCatching { profileDir.toFile().deleteRecursively() } }

    /** Файлы профиля освобождаются не сразу после выхода процессов (Windows, антивирус): несколько попыток. */
    private suspend fun deleteProfile() {
        repeat(15) {
            if (!Files.exists(profileDir)) return
            runCatching { profileDir.toFile().deleteRecursively() }
            if (!Files.exists(profileDir)) return
            delay(300)
        }
        log("профиль входа не удалён полностью; будет удалён при следующем запуске")
    }
}

/** Собирает `имя=значение; ...` как браузер для запроса к [host]; null, если нет ни одного ключа подписи. */
internal fun buildCookieHeader(cookies: List<BrowserCookie>, host: String): String? {
    val applicable = cookies.filter { c ->
        val d = c.domain.trimStart('.').lowercase()
        c.path == "/" && (host == d || host.endsWith(".$d"))
    }.sortedByDescending { it.domain.length } // узкий домен раньше, как в запросе браузера
    val byName = LinkedHashMap<String, String>()
    for (c in applicable) byName.putIfAbsent(c.name, c.value)
    if (SIGNING.none { !byName[it].isNullOrEmpty() }) return null
    return byName.entries.joinToString("; ") { "${it.key}=${it.value}" }
}
