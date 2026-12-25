package com.volna.music.desktop.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.util.Properties

/** Что вернуло скрытое обновление сохранённого профиля. */
sealed interface BrowserRefresh {
    /** Свежий заголовок Cookie; страница подтвердила вход. */
    class Cookies(val cookieHeader: String, /** Срок самой короткой cookie *PSIDRTS, мс (для журнала). */ val shortLivedExpiresAt: Long? = null) : BrowserRefresh
    /** Браузер в этом профиле больше не вошёл. */
    data object SignedOut : BrowserRefresh
    /** Узнать не удалось (сеть, браузер не запустился и т. п.). [reason] — короткий код для журнала, без данных. */
    data class Failed(val reason: String) : BrowserRefresh
}

/**
 * Отдельный профиль Edge/Chrome, который Lyra хранит после входа. Браузер сам держит сессию живой (привязка
 * Device Bound Session Credentials обновляется только им); Lyra время от времени открывает профиль скрыто и читает cookie.
 */
interface KeptBrowser {
    fun hasProfile(): Boolean
    /**
     * Скрыто открыть профиль, загрузить YouTube Music, прочитать cookie, закрыть браузер. Как только короткие cookie
     * заменены, они отдаются в [onFresh], а браузер дорабатывает свою паузу; итог — прочитанное перед закрытием.
     */
    suspend fun refresh(onFresh: (BrowserRefresh.Cookies) -> Unit = {}): BrowserRefresh
    /** Когда cookie из профиля в последний раз приняты (мс); null — неизвестно. */
    fun lastRefreshAt(): Long?
    /** Срок самой короткой cookie *PSIDRTS на тот момент (мс); null — неизвестен. Только для журнала. */
    fun cookieExpiresAt(): Long?
    fun markRefreshed(at: Long, cookieExpiresAt: Long?)
    /** Профиль только что выполненного входа становится основным, прежний удаляется. false — такого профиля нет. */
    suspend fun adopt(): Boolean
    /** Вход не принят приложением: удалить его профиль. Основной не трогается. */
    suspend fun discardPending()
    /** Закрыть браузер и удалить все сохранённые профили. */
    suspend fun forget()
    /** Приложение закрывается: завершить свой скрытый браузер не дольше чем за [budgetMs]. */
    fun stopNow(budgetMs: Long)
}

/** Флаги любого запуска браузера с профилем Lyra. Привязка сессии, шифрование и прочие защиты не отключаются. */
internal val PROFILE_ARGS = listOf(
    "--no-first-run", "--no-default-browser-check", "--disable-background-mode",
    // Edge сам входит в новый профиль учётной записью Microsoft из Windows; проверено на Edge 159: с этим флагом не входит
    "--disable-features=msImplicitSignin",
    "--disable-sync", "--disable-extensions",
    "--disk-cache-size=33554432", "--media-cache-size=8388608",
)

/** Дополнительно для скрытых запусков: без звука, без картинок, без видеокарты. */
internal val HIDDEN_ARGS = listOf(
    "--headless=new", "--remote-debugging-port=0", "--mute-audio", "--autoplay-policy=user-gesture-required",
    "--blink-settings=imagesEnabled=false", "--disable-gpu",
)

internal data class KeptState(val slot: String, val browser: Path, val refreshedAt: Long?, val expiresAt: Long? = null)

/**
 * Папка `browser` внутри данных Lyra: два места под профиль (`p1`, `p2`) и файл `state.properties`, называющий основной.
 * Новый вход идёт в свободное место, поэтому отменённый вход не портит прежний, а профиль никогда не переносится.
 */
internal class ProfileSlots(dataDir: Path, private val log: (String) -> Unit) {
    val root: Path = dataDir.resolve("browser")
    private val file = root.resolve("state.properties")
    private val slots = listOf("p1", "p2")

    /** Профиль принятого браузером входа, который приложение ещё не подтвердило. */
    @Volatile var pending: KeptState? = null

    fun dir(slot: String): Path = root.resolve(slot)

    @Synchronized fun active(): KeptState? {
        val p = Properties()
        try { Files.newBufferedReader(file).use { p.load(it) } } catch (_: IOException) { return null } catch (_: IllegalArgumentException) { return null }
        val slot = p.getProperty("slot")?.takeIf { it in slots } ?: return null
        val browser = p.getProperty("browser")?.let { runCatching { Path.of(it) }.getOrNull() } ?: return null
        if (!Files.isDirectory(dir(slot))) return null
        return KeptState(slot, browser, p.getProperty("refreshedAt")?.toLongOrNull(), p.getProperty("expiresAt")?.toLongOrNull())
    }

    /** Файл состояния есть, но прочитать его не удалось: какой профиль основной, неизвестно. */
    fun unreadable(): Boolean = Files.exists(file) && active() == null

    @Synchronized fun write(state: KeptState) {
        Files.createDirectories(root)
        val p = Properties()
        p.setProperty("slot", state.slot)
        p.setProperty("browser", state.browser.toString())
        state.refreshedAt?.let { p.setProperty("refreshedAt", it.toString()) }
        state.expiresAt?.let { p.setProperty("expiresAt", it.toString()) }
        val tmp = Files.createTempFile(root, "state", ".tmp")
        try {
            Files.newBufferedWriter(tmp).use { p.store(it, null) }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** Место для нового входа: не то, где лежит основной профиль. Папка `browser` закрывается для других пользователей. */
    fun freeSlot(): Path {
        Files.createDirectories(root)
        restrictToCurrentUser(root, log)
        // основной неизвестен: свободное место, а если заняты оба — то, что дольше не менялось
        if (unreadable()) return slots.map { dir(it) }.minBy { if (Files.exists(it)) it.toFile().lastModified() else 0L }
        val used = active()?.slot
        return dir(slots.first { it != used })
    }

    /** Убрать всё, кроме основного профиля: процессы этих профилей завершаются, папки удаляются. */
    fun removeUnused() {
        if (unreadable()) return log("состояние профилей не читается, профили не трогаю")
        val keep = active()?.slot
        slots.filter { it != keep }.forEach { deleteProfile(dir(it)) }
    }

    fun removeAll() {
        pending = null
        // сначала пометка: даже если файлы заняты, профиль больше не считается сохранённым
        synchronized(this) { runCatching { Files.deleteIfExists(file) } }
        slots.forEach { deleteProfile(dir(it)) }
        runCatching { if (Files.isDirectory(root)) Files.delete(root) }
    }

    /** Завершить процессы этого и только этого профиля (ProcessHandle не тронет повторно использованный PID). */
    fun killProcesses(dir: Path) {
        ProfileBrowser(dir).processes().forEach { runCatching { it.destroyForcibly() } }
    }

    fun deleteProfile(dir: Path) {
        if (!Files.exists(dir)) return
        killProcesses(dir)
        repeat(10) {
            runCatching { dir.toFile().deleteRecursively() }
            if (!Files.exists(dir)) return
            Thread.sleep(300)
        }
        log("профиль браузера не удалён полностью; повторю при следующем запуске")
    }
}

/** Доступ к папке только у текущего пользователя и системы. Не Windows или ошибка: остаются права родительской папки. */
internal fun restrictToCurrentUser(dir: Path, log: (String) -> Unit) {
    if (!isWindows()) return
    try {
        val view = Files.getFileAttributeView(dir, AclFileAttributeView::class.java) ?: return
        val lookup = dir.fileSystem.userPrincipalLookupService
        val user = lookup.lookupPrincipalByName(com.sun.jna.platform.win32.Advapi32Util.getUserName())
        val entries = mutableListOf(user)
        // имя системной учётной записи зависит от языка Windows, поэтому по SID
        runCatching { lookup.lookupPrincipalByName(com.sun.jna.platform.win32.Advapi32Util.getAccountBySid("S-1-5-18").fqn) }
            .getOrNull()?.let { entries += it }
        view.acl = entries.map {
            AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(it)
                .setPermissions(*AclEntryPermission.values())
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build()
        }
    } catch (e: Exception) {
        log("права на папку профиля не сужены: ${e.javaClass.simpleName}")
    }
}

private val CACHE_DIRS = listOf(
    "Default/Cache", "Default/Code Cache", "Default/Service Worker", "Default/GPUCache", "Default/DawnCache",
    "Default/DawnGraphiteCache", "Default/DawnWebGPUCache", "GrShaderCache", "GraphiteDawnCache", "ShaderCache", "component_crx_cache",
)

/** Профиль разросся: удалить только кэши (cookie, база привязки и настройки не затрагиваются). Браузер должен быть закрыт. */
internal fun pruneProfile(dir: Path, limitBytes: Long): Boolean {
    val size = runCatching { dir.toFile().walkBottomUp().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
    if (size <= limitBytes) return false
    CACHE_DIRS.forEach { runCatching { dir.resolve(it).toFile().deleteRecursively() } }
    return true
}

private fun BrowserCookie.sentTo(host: String): Boolean =
    domain.trimStart('.').lowercase().let { host == it || host.endsWith(".$it") }

/** Ближайший срок cookie *PSIDRTS, применимых к [host], мс; null — таких нет или они сессионные. */
internal fun shortLivedExpiry(cookies: List<BrowserCookie>, host: String): Long? =
    cookies.filter { it.name.endsWith("PSIDRTS") && it.sentTo(host) }.mapNotNull { it.expires }.minOrNull()?.times(1_000)

/**
 * Все короткие cookie *PSIDRTS для [host] заменены по сравнению с [before] («имя@домен» → значение): обновление
 * привязки завершилось. Если таких cookie нет, ответ «нет» — тогда страницу ждём полный срок.
 */
internal fun shortLivedRotated(before: Map<String, String>, now: List<BrowserCookie>, host: String): Boolean {
    val short = now.filter { it.name.endsWith("PSIDRTS") && it.sentTo(host) }
    return short.isNotEmpty() && short.all { before["${it.name}@${it.domain}"] != it.value }
}

private val JOURNAL_NAMES = Regex("(__Secure-[13])?(PSID|PSIDTS|PSIDRTS|PSIDCC|PAPISID)|SID|SAPISID|SIDCC|LOGIN_INFO")

internal class KeptEdge(private val slots: ProfileSlots, private val log: (String) -> Unit, private val cfg: LoginConfig) : KeptBrowser {
    /** Все действия с профилями по одному. */
    private val gate = Mutex()
    private class Running(val dir: Path) {
        /** Этапы запуска для журнала: «что» → сколько заняло. */
        val phases = StringBuilder()
        var mark = System.nanoTime()
        @Volatile var process: Process? = null
        @Volatile var cdp: CdpClient? = null
        @Volatile var job: KillOnCloseJob? = null
    }
    @Volatile private var running: Running? = null
    @Volatile private var stopped = false

    override fun hasProfile(): Boolean = slots.active() != null

    override fun lastRefreshAt(): Long? = slots.active()?.refreshedAt

    override fun cookieExpiresAt(): Long? = slots.active()?.expiresAt

    override fun markRefreshed(at: Long, cookieExpiresAt: Long?) {
        val s = slots.active() ?: return
        runCatching { slots.write(s.copy(refreshedAt = at, expiresAt = cookieExpiresAt)) }.onFailure { log("отметка об обновлении не записана: ${it.javaClass.simpleName}") }
    }

    override suspend fun adopt(): Boolean = withContext(Dispatchers.IO) {
        gate.withLock {
            val p = slots.pending ?: return@withLock false
            slots.pending = null
            slots.write(p)
            slots.removeUnused()
            log("профиль браузера сохранён")
            true
        }
    }

    override suspend fun discardPending() = withContext(Dispatchers.IO) {
        gate.withLock {
            val p = slots.pending ?: return@withLock
            slots.pending = null
            if (p.slot != slots.active()?.slot) slots.deleteProfile(slots.dir(p.slot))
        }
    }

    override suspend fun forget() = withContext(Dispatchers.IO) {
        // профиль всё равно удаляется: идущий запуск не закрываем вежливо, а обрываем, чтобы не ждать
        running?.let { r -> r.job?.close(); slots.killProcesses(r.dir); r.process?.destroyForcibly() }
        gate.withLock {
            val had = Files.exists(slots.root)
            slots.removeAll()
            if (had) log("сохранённый профиль браузера удалён")
        }
    }

    override fun stopNow(budgetMs: Long) {
        stopped = true
        val r = running ?: return
        val deadline = System.nanoTime() + budgetMs * 1_000_000
        val presence = ProfileBrowser(r.dir)
        val all = LinkedHashSet<ProcessHandle>(presence.processes())
        r.process?.takeIf { it.isAlive }?.let { all += it.toHandle(); all += it.descendants().toList() }
        // вежливо, чтобы браузер записал обновлённые cookie и привязку
        runCatching { r.cdp?.call("Browser.close", timeoutMs = budgetMs / 3) }
        while (System.nanoTime() < deadline - budgetMs * 1_000_000 / 4) {
            if (!presence.inUse() && all.none { it.isAlive }) return
            Thread.sleep(50)
        }
        all += presence.processes()
        r.process?.takeIf { it.isAlive }?.let { all += it.toHandle(); all += it.descendants().toList() }
        all.forEach { runCatching { it.destroyForcibly() } }
        r.job?.close()
    }

    override suspend fun refresh(onFresh: (BrowserRefresh.Cookies) -> Unit): BrowserRefresh = withContext(Dispatchers.IO) {
        gate.withLock {
            val state = slots.active() ?: return@withLock BrowserRefresh.Failed("no_profile")
            if (!Files.isRegularFile(state.browser)) return@withLock BrowserRefresh.Failed("no_browser")
            if (stopped) return@withLock BrowserRefresh.Failed("closing")
            val run = Running(slots.dir(state.slot))
            val presence = ProfileBrowser(run.dir)
            if (presence.inUse()) {
                log("остался скрытый браузер этого профиля, завершаю его")
                slots.killProcesses(run.dir)
                if (!waitFree(presence, emptyList(), 5_000)) return@withLock BrowserRefresh.Failed("profile_busy")
            }
            running = run
            val hook = Thread { stopNow(2_000) }
            runCatching { Runtime.getRuntime().addShutdownHook(hook) }
            val started = System.nanoTime()
            run.mark = started
            try {
                kotlinx.coroutines.withTimeoutOrNull(cfg.refreshTimeoutMs) { open(state.browser, run, onFresh) }
                    ?: BrowserRefresh.Failed("timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BrowserRefresh.Failed(e.javaClass.simpleName)
            } finally {
                withContext(NonCancellable) {
                    run.mark = System.nanoTime()
                    close(run, presence)
                    run.phase("закрытие")
                    log("скрытый запуск браузера занял ${(System.nanoTime() - started) / 1_000_000} мс (${run.phases})")
                    running = null
                    runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
                    if (!presence.inUse() && pruneProfile(run.dir, cfg.profileLimitBytes)) log("профиль браузера разросся, кэш очищен")
                }
            }
        }
    }

    private suspend fun waitFree(presence: ProfileBrowser, known: Collection<ProcessHandle>, ms: Long): Boolean {
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) {
            if (!presence.inUse() && known.none { it.isAlive }) return true
            delay(100)
        }
        return false
    }

    private suspend fun close(run: Running, presence: ProfileBrowser) {
        val all = LinkedHashSet<ProcessHandle>()
        fun collect() {
            all += presence.processes()
            run.process?.takeIf { it.isAlive }?.let { all += it.toHandle(); all += it.descendants().toList() }
        }
        collect()
        run.cdp?.let { c -> runCatching { c.call("Browser.close", timeoutMs = 2_000) }; c.close() }
        run.cdp = null
        if (!waitFree(presence, all, 10_000)) {
            log("скрытый браузер не закрылся сам, завершаю процессы этого профиля")
            collect()
            all.forEach { runCatching { it.destroyForcibly() } }
            waitFree(presence, all, 5_000)
        }
        run.job?.close()
    }

    private fun Running.phase(name: String) {
        val now = System.nanoTime()
        if (phases.isNotEmpty()) phases.append(", ")
        phases.append(name).append(' ').append((now - mark) / 1_000_000)
        mark = now
    }

    private suspend fun open(browser: Path, run: Running, onFresh: (BrowserRefresh.Cookies) -> Unit): BrowserRefresh {
        fun phase(name: String) = run.phase(name)
        val portFile = run.dir.resolve("DevToolsActivePort")
        Files.deleteIfExists(portFile)
        val cmd = mutableListOf(browser.toString(), "--user-data-dir=${run.dir}")
        cmd += PROFILE_ARGS
        cmd += HIDDEN_ARGS
        if (cfg.preventCompatRelaunch) cmd += "--edge-skip-compat-layer-relaunch"
        cmd += cfg.extraArgs
        cmd += "about:blank"
        val builder = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        builder.environment().putAll(cfg.environment)
        if (cfg.preventCompatRelaunch) builder.environment().keys.removeIf { it.equals("__COMPAT_LAYER", ignoreCase = true) }
        if (stopped) return BrowserRefresh.Failed("closing")
        val started = try { builder.start() } catch (_: IOException) { return BrowserRefresh.Failed("launch_failed") }
        run.process = started
        // скрытый браузер не переживает Lyra, даже если её завершили принудительно
        run.job = KillOnCloseJob.attach(started, log)

        val portDeadline = System.nanoTime() + cfg.portWaitMs * 1_000_000
        var ws: String? = null
        while (ws == null) {
            if (System.nanoTime() > portDeadline) return BrowserRefresh.Failed("no_debug_port")
            val lines = runCatching { Files.readAllLines(portFile) }.getOrNull()
            val port = lines?.getOrNull(0)?.trim()?.toIntOrNull()
            val path = lines?.getOrNull(1)?.trim()
            if (port != null && path != null && path.startsWith("/devtools/browser/")) ws = "ws://127.0.0.1:$port$path" else delay(150)
        }
        val cdp = runInterruptible(Dispatchers.IO) { CdpClient.connect(ws) }
        run.cdp = cdp
        phase("запуск")

        suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap()), session: String? = null, timeoutMs: Long = 10_000) =
            runInterruptible(Dispatchers.IO) { cdp.call(method, params, timeoutMs, session) }

        fun args(vararg pairs: Pair<String, Any>) = buildJsonObject {
            for ((k, v) in pairs) put(k, if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()))
        }

        val pages = call("Target.getTargets")["targetInfos"]?.jsonArray.orEmpty().map { it.jsonObject }
            .filter { it["type"]?.jsonPrimitive?.content == "page" }
        val target = pages.firstOrNull()?.get("targetId")?.jsonPrimitive?.content
            ?: call("Target.createTarget", args("url" to "about:blank"))["targetId"]!!.jsonPrimitive.content
        val session = call("Target.attachToTarget", args("targetId" to target, "flatten" to true))["sessionId"]!!.jsonPrimitive.content

        suspend fun evaluate(expression: String): JsonPrimitive? = runCatchingIo {
            call("Runtime.evaluate", args("expression" to expression, "returnByValue" to true), session)["result"]
                ?.jsonObject?.get("value") as? JsonPrimitive
        }

        /** Значения привязанных cookie: только для сравнения «обновились ли», никуда не пишутся. */
        suspend fun bound() = call("Storage.getCookies").cookies()
            .filter { it.name.endsWith("PSIDTS") || it.name.endsWith("PSIDRTS") }
            .associate { "${it.name}@${it.domain}" to it.value }

        suspend fun loggedInNow() =
            evaluate("window.ytcfg && ytcfg.get && typeof ytcfg.get('LOGGED_IN') === 'boolean' ? ytcfg.get('LOGGED_IN') : null")
                ?.takeIf { it !is JsonNull }?.booleanOrNull

        val before = bound()

        var replacedAt = 0L

        /** Короткие cookie уже заменены и страница подтверждает вход: отдать их сразу, один раз. */
        suspend fun offerFresh() {
            if (replacedAt != 0L) return
            runCatchingIo {
                val cookies = call("Storage.getCookies").cookies()
                if (!shortLivedRotated(before, cookies, cfg.cookieHost)) return@runCatchingIo null
                if (evaluate("location.hostname")?.contentOrNull != cfg.cookieHost || loggedInNow() != true) return@runCatchingIo null
                val header = buildCookieHeader(cookies, cfg.cookieHost) ?: return@runCatchingIo null
                replacedAt = System.nanoTime()
                phase("cookie заменены")
                onFresh(BrowserRefresh.Cookies(header, shortLivedExpiry(cookies, cfg.cookieHost)))
            }
        }

        /**
         * Ждёт, пока новый документ загрузится целиком (прежний помечен и ещё не считается), и даёт браузеру время
         * обновить привязку: [LoginConfig.pageSettleMs] после загрузки и не меньше [LoginConfig.freshSettleMs] после
         * замены коротких cookie. false — страница не загрузилась.
         */
        suspend fun awaitPage(): Boolean {
            val until = System.nanoTime() + cfg.pageWaitMs * 1_000_000
            while (true) {
                val state = evaluate("window.__lyraOld || location.href === 'about:blank' ? '' : document.readyState")?.contentOrNull.orEmpty()
                if (state.isNotEmpty()) offerFresh()
                if (state == "complete") break
                if (System.nanoTime() > until) return false
                delay(200)
            }
            phase("страница")
            val settled = System.nanoTime() + cfg.pageSettleMs * 1_000_000
            while (true) {
                offerFresh()
                val end = if (replacedAt == 0L) settled else maxOf(settled, replacedAt + cfg.freshSettleMs * 1_000_000)
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                delay(minOf(left, 250))
            }
            phase("пауза")
            return true
        }

        val nav = call("Page.navigate", args("url" to cfg.homeUrl), session, cfg.pageWaitMs)
        if (nav["errorText"] != null) return BrowserRefresh.Failed("page_not_opened")
        if (!awaitPage()) return BrowserRefresh.Failed("page_timeout")
        // вторая загрузка нужна, только если cookie не обновились или вход не подтверждён: тогда мимо кэша и
        // service worker, чтобы признак входа был из свежего ответа сервера
        if (loggedInNow() != true || bound().none { (name, value) -> before[name] != value }) {
            evaluate("window.__lyraOld = true")
            call("Page.reload", args("ignoreCache" to true), session, cfg.pageWaitMs)
            if (!awaitPage()) return BrowserRefresh.Failed("page_timeout")
        }

        val host = evaluate("location.hostname")?.contentOrNull
        val loggedIn = loggedInNow()
        val cookies = call("Storage.getCookies").cookies()
        val header = buildCookieHeader(cookies, cfg.cookieHost)
        log("куки профиля: " + describeCookies(cookies.filter { JOURNAL_NAMES.matches(it.name) }, cfg.cookieHost).ifEmpty { "нет" })
        log(describeSessionBinding(run.dir))
        return when {
            host == "accounts.google.com" || (host == cfg.cookieHost && loggedIn == false) || header == null -> BrowserRefresh.SignedOut
            host == cfg.cookieHost && loggedIn == true -> BrowserRefresh.Cookies(header, shortLivedExpiry(cookies, cfg.cookieHost))
            else -> BrowserRefresh.Failed("unknown_page")
        }
    }

    private suspend fun <T> runCatchingIo(block: suspend () -> T?): T? =
        try { block() } catch (e: IOException) { null }
}
