package com.volna.music.desktop.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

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
    /** Edge остался в фоне без окон: сколько ждать с их исчезновения до принудительного завершения (cookie пишутся на диск раз в ~30 с). */
    val flushWaitMs: Long = 31_000L,
    /** Сколько ждать появления браузера в профиле после выхода запущенного процесса. */
    val appearMs: Long = 8_000L,
    /** Запретить Edge перезапуск из-за слоя совместимости (ключ и удаление __COMPAT_LAYER). Выключается только в тестах. */
    val preventCompatRelaunch: Boolean = true,
    /** Дополнительные переменные окружения браузера (тесты). */
    val environment: Map<String, String> = emptyMap(),
    /** Страница, которую открывает скрытое обновление сохранённого профиля; признак входа — `ytcfg.LOGGED_IN`. */
    val homeUrl: String = "https://music.youtube.com/",
    val pageWaitMs: Long = 30_000L,
    /** Пауза после загрузки страницы, чтобы браузер успел обновить привязанную сессию. */
    val pageSettleMs: Long = 5_000L,
    /** Привязанные cookie уже обновились: сколько ещё дать браузеру перед закрытием, не дожидаясь [pageSettleMs]. */
    val freshSettleMs: Long = 1_500L,
    val refreshTimeoutMs: Long = 90_000L,
    /** Больше этого размера в сохранённом профиле очищаются кэши. */
    val profileLimitBytes: Long = 200L * 1024 * 1024,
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

        /** Edge штатно есть в Windows 10 и 11, поэтому он первый; Chrome — запасной. Путь можно задать переменной LYRA_BROWSER. */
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

/** Следит за случаем «окон нет, а браузер жив». Время — в наносекундах, как у [System.nanoTime]. */
internal class NoWindowWait(private val noticeNs: Long, private val giveUpNs: Long) {
    /** OPEN — окна есть или пропали недавно; GONE — пропали, ждём записи cookie; EXPIRED — ждать больше нечего. */
    enum class State { OPEN, GONE, EXPIRED }

    private var since: Long? = null

    fun update(now: Long, sawWindow: Boolean, windows: Int): State {
        if (noticeNs <= 0 || !sawWindow || windows != 0) { since = null; return State.OPEN }
        val gone = now - (since ?: now.also { since = it })
        return when {
            gone >= maxOf(giveUpNs, noticeNs) -> State.EXPIRED
            gone >= noticeNs -> State.GONE
            else -> State.OPEN
        }
    }
}

private val SIGNING = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

/**
 * Вход в Google в отдельном окне Edge/Chrome с отдельным профилем внутри папки данных Lyra.
 * Профиль обычного браузера пользователя не трогается. Порт отладки: только loopback, выбирается ОС (0),
 * проверка Origin не отключается, браузер закрывается сразу после входа, отмены или сбоя; профиль удаляется,
 * кроме профиля успешного входа при заданном [slots].
 */
internal class BrowserGoogleLogin(
    private val dataDir: Path,
    private val log: (String) -> Unit,
    private val cfg: LoginConfig,
    /** Если задано, профиль успешного входа не удаляется, а остаётся ждать подтверждения приложением ([KeptBrowser.adopt]). */
    private val slots: ProfileSlots? = null,
) : GoogleLogin {
    @Volatile private var profileDir: Path = dataDir.resolve("login-profile")

    /**
     * Безопасно вызывать из потока интерфейса: вся работа (запуск браузера, ожидание, закрытие, удаление профиля) идёт на Dispatchers.IO.
     * [onStatus] вызывается из потока IO.
     */
    override suspend fun login(onStatus: (LoginStatus) -> Unit): LoginResult =
        // профиль один: повторный вход ждёт, пока прошлый (отменённый) закроет свой браузер и уберёт за собой
        withContext(Dispatchers.IO) { mutex.withLock { loginOnIo(onStatus) } }

    private val mutex = Mutex()
    @Volatile private var presence = ProfileBrowser(profileDir)

    /** Последний запущенный нами процесс (окно входа или скрытая копия): для уборки при закрытии приложения. */
    @Volatile private var launched: Process? = null
    @Volatile private var shuttingDown = false

    /**
     * Уборка из shutdown hook: завершить браузер входа и удалить профиль. Всё укладывается в [budgetMs]:
     * сторож выхода приложения убивает процесс через 3 с.
     */
    internal fun emergencyCleanup(budgetMs: Long = 2_000L) {
        shuttingDown = true
        val deadline = System.nanoTime() + budgetMs * 1_000_000
        val all = LinkedHashSet<ProcessHandle>()
        do {
            all += presence.processes()
            launched?.takeIf { it.isAlive }?.let { p -> all += p.descendants().toList(); all += p.toHandle() }
            all.forEach { it.destroyForcibly() }
            if (all.none { it.isAlive }) {
                deleteProfileQuietly()
                if (!Files.exists(profileDir)) return
            }
            Thread.sleep(100)
        } while (System.nanoTime() < deadline)
        deleteProfileQuietly()
    }

    private suspend fun loginOnIo(onStatus: (LoginStatus) -> Unit): LoginResult {
        onStatus(LoginStatus.OpeningBrowser)
        val browsers = cfg.browsers().filter { Files.isRegularFile(it) }.distinct()
        if (browsers.isEmpty()) {
            return LoginResult.Failed("no_browser", "Не найден Microsoft Edge или Google Chrome. Установите один из них или вставьте cookie вручную.")
        }
        if (slots != null) {
            slots.pending = null
            profileDir = slots.freeSlot()
            presence = ProfileBrowser(profileDir)
        }
        // остаток от прошлого запуска, если он оборвался: вторая копия сессии на диске не нужна
        shutdown(null)
        deleteProfile()
        shuttingDown = false
        val hook = Thread { emergencyCleanup() }
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        try {
            var result: LoginResult = windowExited
            for (browser in browsers) {
                result = attempt(browser, onStatus)
                // окно не появилось вовсе: пользователь ещё ничего не вводил, можно молча взять следующий браузер
                if ((result as? LoginResult.Failed)?.reason !in setOf("window_exited", "launch_failed")) break
            }
            return result
        } finally {
            withContext(NonCancellable) { runCatching { Runtime.getRuntime().removeShutdownHook(hook) } }
        }
    }

    private suspend fun attempt(browser: Path, onStatus: (LoginStatus) -> Unit): LoginResult {
        val run = Run()
        var keep = false
        try {
            Files.createDirectories(profileDir)
            log("вход: браузер ${browser.fileName} ${browserVersion(browser)}, повышенные права=${isElevated()}")
            val result = when (cfg.mode) {
                LoginMode.LIVE -> liveFlow(browser, run, onStatus)
                LoginMode.CLOSE_THEN_READ -> closeThenReadFlow(browser, run, onStatus)
            }
            if (slots != null && result is LoginResult.Success) {
                slots.pending = KeptState(profileDir.fileName.toString(), browser, null)
                keep = true
            }
            return result
        } finally {
            withContext(NonCancellable) {
                stop(run)
                if (!keep) deleteProfile()
            }
        }
    }

    private class Run { var process: Process? = null; var cdp: CdpClient? = null }

    private val failedToTalk = LoginResult.Failed("cdp_connect", "Не удалось связаться с браузером. Попробуйте ещё раз или вставьте cookie вручную.")
    private val windowExited = LoginResult.Failed("window_exited", "Окно входа не открылось: браузер сразу завершился. Попробуйте ещё раз или вставьте cookie вручную.")
    private fun launchFailed(browser: Path) = LoginResult.Failed("launch_failed", "Не удалось запустить ${browser.fileName}. Вставьте cookie вручную.")

    private suspend fun launch(browser: Path, run: Run, url: String, debug: Boolean, headless: Boolean): Process? {
        val cmd = mutableListOf(browser.toString(), "--user-data-dir=$profileDir")
        cmd += PROFILE_ARGS
        if (cfg.preventCompatRelaunch) cmd += "--edge-skip-compat-layer-relaunch"
        if (headless) cmd += HIDDEN_ARGS
        else {
            if (debug) cmd += "--remote-debugging-port=0"
            cmd += "--window-size=560,820"
        }
        // для тестов: дополнительные флаги (--no-sandbox и т. п.); в продакшене пусто
        cmd += cfg.extraArgs.filter { !(headless && it.startsWith("--headless")) }
        cmd += url
        if (shuttingDown) return null // приложение закрывается: новых процессов не заводим
        return try {
            val builder = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            builder.environment().putAll(cfg.environment)
            if (cfg.preventCompatRelaunch) builder.environment().keys.removeIf { it.equals("__COMPAT_LAYER", ignoreCase = true) }
            builder.start().also { run.process = it; launched = it; log("вход: запущен ${browser.fileName} (отладка=$debug, скрыто=$headless)") }
        } catch (e: IOException) {
            log("браузер не запустился: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun windowCount(p: Process): Int {
        val own = presence.processes().map { it.pid() }
        val launched = if (p.isAlive) listOf(p.pid()) + p.descendants().toList().map { it.pid() } else emptyList()
        return visibleWindowCount((own + launched).toSet())
    }

    private fun describe(phase: String, p: Process, startedAt: Long, windows: Int) {
        val exit = if (p.isAlive) "жив" else p.exitValue().toString()
        log("вход[$phase]: запущенный процесс=$exit, прошло ${(System.nanoTime() - startedAt) / 1_000_000} мс, профиль занят=${presence.inUse()}, окон=$windows")
    }

    /** Ждёт DevToolsActivePort. Выход запущенного процесса не считается концом, пока профиль занят (перезапуск браузера). */
    private suspend fun waitForDevToolsPort(p: Process): String? {
        val file = profileDir.resolve("DevToolsActivePort")
        val deadline = System.nanoTime() + cfg.portWaitMs * 1_000_000
        var goneSince = 0L
        while (System.nanoTime() < deadline) {
            val lines = runCatching { Files.readAllLines(file) }.getOrNull()
            if (lines != null && lines.size >= 2) {
                val port = lines[0].trim().toIntOrNull()
                if (port != null && port in 1..65535 && lines[1].startsWith("/devtools/browser/")) return "ws://127.0.0.1:$port${lines[1].trim()}"
            }
            if (p.isAlive || presence.inUse()) goneSince = 0L
            else if (goneSince == 0L) goneSince = System.nanoTime()
            else if (System.nanoTime() - goneSince > cfg.appearMs * 1_000_000) return null
            delay(150)
        }
        return null
    }

    /** null при успехе; иначе причина: браузер завершился ([exited]) или не ответил ([timeout]). */
    private suspend fun openDevTools(p: Process, run: Run, exited: LoginResult.Failed, timeout: LoginResult.Failed): LoginResult.Failed? {
        val startedAt = System.nanoTime()
        val wsUrl = waitForDevToolsPort(p)
        if (wsUrl == null) {
            describe("отладка", p, startedAt, windowCount(p))
            return if (p.isAlive || presence.inUse()) timeout else exited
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
        val p = launch(browser, run, cfg.loginUrl, debug = true, headless = false) ?: return launchFailed(browser)
        openDevTools(
            p, run, windowExited,
            LoginResult.Failed("port_timeout", "Браузер запустился, но не ответил приложению. Закройте окно и попробуйте снова или вставьте cookie вручную."),
        )?.let { return it }
        onStatus(LoginStatus.WaitingForUser)
        return waitForSession(p, run.cdp!!, onStatus)
    }

    private suspend fun closeThenReadFlow(browser: Path, run: Run, onStatus: (LoginStatus) -> Unit): LoginResult {
        val p = launch(browser, run, cfg.loginUrl, debug = false, headless = false) ?: return launchFailed(browser)
        onStatus(LoginStatus.WaitingForUser)
        val started = System.nanoTime()
        val deadline = started + cfg.timeoutMs * 1_000_000
        var seenInUse = false
        var sawWindow = false
        var windows = -1
        val noWindow = NoWindowWait(cfg.noWindowSeconds * 1_000_000_000L, cfg.flushWaitMs * 1_000_000)
        var flushing = false // окон нет, браузер в фоне: ждём, пока он запишет cookie
        var goneSince = 0L
        // Процессы профиля запоминаем, пока он занят: после освобождения профиля найти их уже не по чему,
        // а дописывать cookie они ещё могут. Перед вторым запуском дожидаемся выхода всех.
        val seen = HashSet<ProcessHandle>()
        // пока профиль занят, окно не считается закрытым, даже если запущенный нами процесс уже вышел
        while (true) {
            val now = System.nanoTime()
            if (now > deadline) {
                return LoginResult.Failed("timeout", "Время ожидания входа истекло. Попробуйте ещё раз или вставьте cookie вручную.")
            }
            val inUse = presence.inUse()
            if (inUse) seenInUse = true
            seen += presence.processes()
            windows = windowCount(p)
            if (windows > 0) sawWindow = true
            if (inUse || (!seenInUse && p.isAlive)) goneSince = 0L
            else {
                if (goneSince == 0L) goneSince = now
                // профиль уже был занят и освободился: браузер закрыт; не был: даём перезапуску время появиться
                if (now - goneSince > (if (seenInUse) 1_500L else cfg.appearMs) * 1_000_000) break
            }
            // Edge может остаться жить в фоне после закрытия окна: тогда ориентируемся на отсутствие видимых окон
            // но вежливо закрыть его тогда нечем, а принудительно — только после того, как cookie попадут на диск
            val state = noWindow.update(now, sawWindow, windows)
            if (state == NoWindowWait.State.EXPIRED) break
            if (state == NoWindowWait.State.GONE && !flushing) {
                flushing = true
                onStatus(LoginStatus.ReadingSession)
            } else if (flushing && windows > 0) {
                flushing = false // окно вернулось: вход продолжается
                onStatus(LoginStatus.WaitingForUser)
            }
            delay(300)
        }
        describe("окно", p, started, windows)
        val lived = (if (goneSince != 0L) goneSince else System.nanoTime()) - started
        // Windows: окна проверяемы (не -1); исчезнуть за 3 с, не показав окна, мог только сбой запуска
        if (!sawWindow && (!seenInUse || (windows >= 0 && lived < 3_000_000_000L))) return windowExited

        if (!flushing) onStatus(LoginStatus.ReadingSession)
        stop(run, seen) // дождаться выхода браузера: cookie сбрасываются на диск при закрытии
        log("вход: " + describeSessionBinding(profileDir))
        if (presence.inUse()) {
            return LoginResult.Failed("browser_still_running", "Окно входа закрыто, но браузер не завершил работу. Попробуйте ещё раз или вставьте cookie вручную.")
        }
        return readSession(browser, run)
    }

    /** Второй этап: тот же профиль невидимо, только чтобы прочитать cookie. Одна повторная попытка. */
    private suspend fun readSession(browser: Path, run: Run): LoginResult {
        var failure = LoginResult.Failed("reader_exited", "Вход в окне выполнен, но прочитать его не удалось: служебный запуск браузера сразу завершился. Попробуйте ещё раз или вставьте cookie вручную.")
        repeat(2) {
            Files.deleteIfExists(profileDir.resolve("DevToolsActivePort"))
            val reader = launch(browser, run, "about:blank", debug = true, headless = true) ?: return launchFailed(browser)
            val error = openDevTools(
                reader, run, failure,
                LoginResult.Failed("reader_timeout", "Вход в окне выполнен, но прочитать его не удалось: браузер не ответил приложению. Попробуйте ещё раз или вставьте cookie вручную."),
            )
            if (error == null) {
                val header = try {
                    readHeader(run.cdp!!, describe = true)
                } catch (e: IOException) {
                    log("чтение cookie: ${e.javaClass.simpleName}")
                    return failedToTalk
                }
                // окно закрыли, а входа не было
                return if (header == null) LoginResult.Cancelled else LoginResult.Success(header)
            }
            failure = error
            stop(run)
        }
        return failure
    }

    private suspend fun waitForSession(p: Process, cdp: CdpClient, onStatus: (LoginStatus) -> Unit): LoginResult {
        val deadline = System.nanoTime() + cfg.timeoutMs * 1_000_000
        var failures = 0
        var noPages = 0
        while (System.nanoTime() < deadline) {
            if (!p.isAlive && !presence.inUse()) return LoginResult.Cancelled
            try {
                val header = readHeader(cdp)
                if (header != null) {
                    onStatus(LoginStatus.ReadingSession)
                    delay(cfg.settleMs) // остальные cookie дописываются после перехода на music.youtube.com
                    return LoginResult.Success(readHeader(cdp, describe = true) ?: header)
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
                if (!p.isAlive && !presence.inUse()) return LoginResult.Cancelled
                if (++failures >= 5) return LoginResult.Failed("cdp_lost", "Связь с браузером потеряна. Попробуйте ещё раз или вставьте cookie вручную.")
            }
            delay(cfg.pollMs)
        }
        return LoginResult.Failed("timeout", "Время ожидания входа истекло. Попробуйте ещё раз или вставьте cookie вручную.")
    }

    /** Заголовок Cookie для [LoginConfig.cookieHost] или null, пока ключа подписи нет. */
    private suspend fun readHeader(cdp: CdpClient, describe: Boolean = false): String? {
        val cookies = runInterruptible(Dispatchers.IO) { cdp.call("Storage.getCookies").cookies() }
        val header = buildCookieHeader(cookies, cfg.cookieHost)
        if (describe && header != null) log("вход: куки браузера: " + describeCookies(cookies, cfg.cookieHost))
        return header
    }

    private suspend fun pageUrls(cdp: CdpClient): List<String> =
        runInterruptible(Dispatchers.IO) {
            cdp.call("Target.getTargets")["targetInfos"]?.jsonArray.orEmpty().map { it.jsonObject }
                .filter { it["type"]?.jsonPrimitive?.content == "page" }
                .map { it["url"]?.jsonPrimitive?.content.orEmpty() }
        }

    private suspend fun stop(run: Run, known: Collection<ProcessHandle> = emptyList()) {
        // процессы профиля запоминаем до Browser.close: после него главного окна уже нет и по профилю их не найти,
        // а перезапустившийся браузер не потомок запущенного нами — остался бы процесс без присмотра
        val seen = LinkedHashSet<ProcessHandle>(known)
        seen += presence.processes()
        run.process?.takeIf { it.isAlive }?.let { seen += it.toHandle(); seen += it.descendants().toList() }
        run.cdp?.let { c -> runCatching { c.call("Browser.close", timeoutMs = 1500) }; c.close() }
        run.cdp = null
        shutdown(run.process, seen)
        run.process = null
    }

    /** Закрывает браузер нашего профиля (и запущенный нами процесс): сначала вежливо, потом принудительно. */
    private suspend fun shutdown(p: Process?, known: Collection<ProcessHandle> = emptyList()) {
        val all = LinkedHashSet<ProcessHandle>(known)
        fun collect() {
            all += presence.processes()
            if (p != null && p.isAlive) { all += p.toHandle(); all += p.descendants().toList() }
        }
        collect()
        if (presence.inUse()) presence.requestClose()
        suspend fun waitGone(ms: Long): Boolean {
            val until = System.nanoTime() + ms * 1_000_000
            while (System.nanoTime() < until) {
                if (!presence.inUse() && all.none { it.isAlive }) return true
                delay(100)
            }
            return false
        }
        if (waitGone(6_000)) return
        collect()
        all.forEach { runCatching { it.destroyForcibly() } }
        waitGone(5_000)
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

/**
 * Для журнала: имена, домены и сроки cookie YouTube и Google (и хоста входа), без значений.
 * «передаётся» — cookie попадает в заголовок, который сохраняет Lyra.
 */
internal fun describeCookies(cookies: List<BrowserCookie>, host: String): String {
    val date = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm'Z'").withZone(java.time.ZoneOffset.UTC)
    return cookies.mapNotNull { c ->
        val d = c.domain.trimStart('.').lowercase()
        val applicable = c.path == "/" && (host == d || host.endsWith(".$d"))
        if (!applicable && !d.endsWith("youtube.com") && !d.endsWith("google.com")) return@mapNotNull null
        val name = c.name.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(39)
        val term = c.expires?.let { "до " + date.format(java.time.Instant.ofEpochSecond(it)) } ?: "сессионная"
        "$name ($d, $term${if (applicable) ", передаётся" else ""})"
    }.joinToString("; ")
}

/**
 * След привязки сессии к устройству (Device Bound Session Credentials) в одноразовом профиле входа: есть ли база
 * привязок и упомянуты ли в ней google.com и youtube.com. Только да/нет и размер, содержимое не выводится.
 */
internal fun describeSessionBinding(profileDir: Path): String {
    val file = listOf("Default/Network/Device Bound Sessions", "Default/Device Bound Sessions")
        .map { profileDir.resolve(it) }.firstOrNull { Files.isRegularFile(it) }
        ?: return "базы привязки сессии к устройству (DBSC) в профиле нет"
    return try {
        val text = String(Files.readAllBytes(file), Charsets.ISO_8859_1)
        val sites = listOf("google.com", "youtube.com").filter { it in text }
        "база привязки сессии к устройству (DBSC): ${Files.size(file)} байт, в ней " +
            if (sites.isEmpty()) "нет google.com и youtube.com" else "есть " + sites.joinToString(" и ")
    } catch (e: IOException) {
        "базу привязки сессии к устройству (DBSC) прочитать не удалось: ${e.javaClass.simpleName}"
    }
}
