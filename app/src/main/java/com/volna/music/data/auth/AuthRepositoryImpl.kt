package com.volna.music.data.auth

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import com.volna.music.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLDecoder
import kotlin.coroutines.resume

/**
 * Вход через WebView (cookie music.youtube.com), хранение сессии в зашифрованном файле (AES-GCM, ключ в Android Keystore).
 * Реализация [AuthRepository]; экран входа дополнительно вызывает [completeLogin] с visitorData/dataSyncId из ytcfg.
 */
class AuthRepositoryImpl(
    private val context: Context,
    private val http: OkHttpClient,
    private val json: Json,
    private val store: SessionStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Windows: сохранённый профиль браузера, из которого берутся свежие cookie. На Android null. */
    private val browser: SessionBrowser? = null,
    /** Выход, «Забыть вход», новый вход или смена аккаунта: всё сохранённое о прежнем аккаунте пора стереть. */
    private val onAccountDropped: () -> Unit = {},
) : AuthRepository {

    private val _state = MutableStateFlow<AuthState>(AuthState.Guest)
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    @Volatile private var session: StoredSession? = null

    /** Растёт при каждой смене «личности» сессии (вход, выход, протухание, смена аккаунта); ротация cookie её не меняет. */
    private val generation = java.util.concurrent.atomic.AtomicLong(0)
    private val sessionLock = Any()

    override val sessionKey: String? get() = synchronized(sessionLock) { if (session != null) generation.get().toString() else null }

    /** Атомарно заменить сессию, только если она всё ещё [expected] (по ссылке). */
    private fun casSession(expected: StoredSession?, new: StoredSession?, bump: Boolean = false): Boolean = synchronized(sessionLock) {
        if (session !== expected) return false
        session = new
        if (bump) generation.incrementAndGet()
        true
    }

    private fun setSession(new: StoredSession?) = synchronized(sessionLock) {
        session = new
        dormant = null
        generation.incrementAndGet()
    }
    private val _sessionChanges = MutableStateFlow<String?>(null)
    override val sessionChanges: StateFlow<String?> = _sessionChanges.asStateFlow()

    /** Вызывать после изменения [_state]: подписчики перечитывают данные аккаунта. */
    private fun publishSession() { _sessionChanges.value = sessionKey }

    /** Имена cookie из Set-Cookie, уже попавшие в журнал в этом процессе. */
    private val loggedCookieNames = HashSet<String>()
    /** Когда в журнал последний раз писали смену значения этой cookie. */
    private val cookieChangeLoggedAt = HashMap<String, Long>()

    /** Вход, признанный недействительным, но не забытый: свежие cookie из [browser] могут его вернуть. */
    @Volatile private var dormant: StoredSession? = null
    @Volatile private var browserAppliedAt: Long? = null
    @Volatile override var browserRevision: Long = 0
        private set

    private val _recovered = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val cookiesRecovered: kotlinx.coroutines.flow.Flow<Unit> = _recovered
    /** Были запросы с просроченными cookie, не дождавшиеся обновления. */
    @Volatile private var missedFresh = false

    @Volatile private var guestVisitor: String? = null
    private val _expired = MutableStateFlow(false)
    override val sessionExpired: StateFlow<Boolean> = _expired.asStateFlow()
    private val _expiredNotice = MutableStateFlow(false)
    override val sessionExpiredNotice: StateFlow<Boolean> = _expiredNotice.asStateFlow()
    private val _checking = MutableStateFlow(false)
    override val sessionChecking: StateFlow<Boolean> = _checking.asStateFlow()
    private val prefs by lazy { context.getSharedPreferences("volna_auth_guest", Context.MODE_PRIVATE) }
    private val visitorMutex = Mutex()
    private val storeMutex = Mutex()

    /** Keystore, чтение файла сессии и SharedPreferences — на IO, не в конструкторе (его вызывает main). */
    private val loadJob: Job = scope.launch(Dispatchers.IO) {
        try {
            if (guestVisitor == null) guestVisitor = runCatching { prefs.getString("visitorData", null) }.getOrNull()
            var attempt = 0
            while (true) {
                val s = try { store.load() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                if (s?.expiredAt != null) {
                    restoreExpired(s)
                    break
                }
                if (s != null) {
                    // вход мог завершиться, пока читали файл — не затираем
                    synchronized(sessionLock) {
                        if (session == null) {
                            session = s.copy(visitorData = s.visitorData?.let(WebRemix::normalizeVisitor))
                            generation.incrementAndGet()
                            _state.value = AuthState.LoggedIn(s.account.toAccount())
                            publishSession()
                            Log.i(TAG, "сессия восстановлена, ${lifetime(s)}")
                        }
                    }
                    break
                }
                // файл есть, но прочитать не удалось (временный сбой Keystore/IO) — повторим позже
                val exists = try { store.exists() } catch (e: CancellationException) { throw e } catch (e: Exception) { true }
                if (!exists || ++attempt >= LOAD_RETRIES) break
                delay(LOAD_RETRY_DELAY_MS * attempt)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "восстановление сессии: ${e.javaClass.simpleName}")
        }
    }

    /**
     * В файле вход, признанный недействительным: остаёмся гостем. Один раз за запуск спрашиваем YouTube снова: если
     * отказ был временным (например, из-за сети или IP), вход вернётся сам, и пугать сообщением незачем. Сообщаем
     * только после отказа сервера; если ответа нет, через [RESTORE_STATE_MS] показываем состояние без сообщения.
     */
    private fun restoreExpired(s: StoredSession) {
        val gen = synchronized(sessionLock) {
            if (session != null || generation.get() != 0L) return
            dormant = s
            generation.get()
        }
        /** false, если за это время пользователь вошёл или вышел. */
        fun markExpired(notify: Boolean): Boolean = synchronized(sessionLock) {
            if (session != null || generation.get() != gen) return false
            _expired.value = true
            if (notify) _expiredNotice.value = true
            true
        }
        Log.i(TAG, "сохранённый вход ранее признан недействительным, ${lifetime(s, s.expiredAt)}")
        // пока спрашиваем профиль браузера (это долго), экраны не должны показывать обычного гостя
        if (browser?.ownsCookies() == true) _checking.value = true
        scope.launch(Dispatchers.IO) {
          try {
            val slow = launch {
                delay(RESTORE_STATE_MS)
                markExpired(notify = false)
            }
            var rejected = false
            val alive = try {
                val answer = accountsList(s, reportExpiry = false)
                rejected = SessionSignals.loggedOutSignal(answer) != null
                SessionSignals.isLoggedIn(answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rejected = e is HttpStatusException && e.authFailure
                Log.w(TAG, "повторная проверка входа не удалась: ${describe(e)}")
                false
            }
            slow.cancel()
            if (!alive) {
                // сначала спрашиваем сохранённый профиль браузера: при успехе вход уже восстановлен
                if (browser?.ownsCookies() == true && browser.revive() && session != null) return@launch
                markExpired(notify = rejected)
                return@launch
            }
            storeMutex.withLock {
                val restored = s.copy(expiredAt = null)
                synchronized(sessionLock) {
                    // за время проверки пользователь мог войти или выйти
                    if (session != null || generation.get() != gen) return@withLock
                    session = restored
                    generation.incrementAndGet()
                    _expired.value = false
                    _expiredNotice.value = false
                    _state.value = AuthState.LoggedIn(restored.account.toAccount())
                }
                publishSession()
                Log.w(TAG, "вход снова действует: прежний отказ был временным")
                runCatchingCancellable { store.save(restored) }
            }
          } finally {
              _checking.value = false
          }
        }
    }

    private fun lifetime(s: StoredSession, until: Long? = null): String {
        val from = s.loginAt ?: return "время входа неизвестно"
        val minutes = ((until ?: clock()) - from) / 60_000
        return "вход был ${minutes / 60} ч ${minutes % 60} мин назад"
            .let { if (until == null) it else "вход прожил ${minutes / 60} ч ${minutes % 60} мин" }
    }

    /** Только класс и HTTP-код: тексты исключений могут содержать адреса и данные. */
    private fun describe(e: Throwable): String =
        e.javaClass.simpleName + ((e as? HttpStatusException)?.let { " HTTP ${it.code}" } ?: "")

    /** Ждём восстановления сессии не дольше [LOAD_WAIT_MS]; дальше работаем как гость, повторы идут в фоне. */
    private suspend fun awaitLoad() {
        withTimeoutOrNull(LOAD_WAIT_MS) { loadJob.join() }
    }

    override suspend fun awaitRestored() { awaitLoad() }

    override fun reportSessionExpired() {
        expire(generation.get(), "сообщение приложения")
    }

    /** Сбросить сессию, только если её «личность» всё ещё [gen] (запрос мог уйти со старой сессией). */
    private fun expire(gen: Long, signal: String) {
        val dead: StoredSession
        val after: Long
        synchronized(sessionLock) {
            // во время самого входа (state ещё Guest) 401 не считается протуханием
            val s = session
            if (s == null || _state.value !is AuthState.LoggedIn || generation.get() != gen) return
            val now = clock()
            dead = s.copy(expiredAt = now)
            Log.w(TAG, "вход недействителен, признак: $signal; ${lifetime(s, now)}")
            session = null
            dormant = s
            after = generation.incrementAndGet()
            _expired.value = true
            _expiredNotice.value = true
            _state.value = AuthState.Guest
        }
        publishSession()
        // файл не удаляется: после перезапуска пользователь всё равно увидит, что вход потерян, а не окажется гостем молча
        scope.launch(Dispatchers.IO) {
            storeMutex.withLock { if (session == null && generation.get() == after) runCatchingCancellable { store.save(dead) } }
        }
    }

    private val probeMutex = Mutex()
    /** Сессия и время последней проверки, не признавшей вход потерянным (под [probeMutex]). */
    private var probedKey: String? = null
    private var probedAt = 0L
    /** Сессия, по которой сейчас спрашивают браузер (под [probeMutex]). */
    private var suspectKey: String? = null

    override suspend fun awaitFreshCookies() {
        val b = browser ?: return
        awaitLoad()
        if (session == null) return
        val limit = currentCoroutineContext()[CookieWaitLimit]
        // сведения о профиле читаются с диска, а вызывают и из потока интерфейса
        withContext(Dispatchers.IO) {
            if (!b.ownsCookies()) return@withContext
            val fresh = if (limit == null) b.awaitFresh()
            else withTimeoutOrNull(limit.leftMs.coerceAtLeast(1)) { b.awaitFresh() } == true
            // дождаться не удалось (зависший браузер, нет сети): запрос уйдёт со старыми cookie
            if (!fresh) missedFresh = true
        }
    }

    override suspend fun verifyAndReportExpired(sentKey: String?) {
        // с профилем браузера проверка читает его сведения с диска: не в потоке интерфейса
        if (browser == null) verify(sentKey) else withContext(Dispatchers.IO) { verify(sentKey) }
    }

    private suspend fun verify(sentKey: String?) {
        if (sentKey == null || sentKey != sessionKey) return
        // Под замком только проверки: обновление из браузера долгое и идёт без него.
        val askBrowser = probeMutex.withLock {
            if (sentKey != sessionKey || recentlyConfirmed(sentKey)) return
            browser?.freshness()?.let {
                Log.w(TAG, (if (browser.cookiesExpired()) "гостевой ответ при просроченных cookie, обновляю их; " else "подозрение на потерю входа; ") + it)
            }
            if (sentKey == suspectKey && browser?.ownsCookies() == true) true
            else confirmLoss(sentKey, askBrowserFirst = browser?.ownsCookies() == true)
        }
        if (!askBrowser) return
        // копия cookie могла отстать от браузера: обновить из профиля и проверить ещё раз, прежде чем объявлять потерю
        browser?.revive()
        probeMutex.withLock {
            if (sentKey != sessionKey) return
            // другой ожидавший уже подтвердил, что вход жив
            if (suspectKey != sentKey && recentlyConfirmed(sentKey)) return
            suspectKey = null
            confirmLoss(sentKey, askBrowserFirst = false)
        }
    }

    /** «Гостевые» ответы приходят пачками: после «вход жив» или неудачной проверки минуту не переспрашиваем. */
    private fun recentlyConfirmed(sentKey: String) = sentKey == probedKey && clock() - probedAt in 0 until PROBE_REUSE_MS

    /** Только под [probeMutex]. true — вход под вопросом и сначала надо спросить браузер. */
    private suspend fun confirmLoss(sentKey: String, askBrowserFirst: Boolean): Boolean {
        val gen = generation.get()
        // про просроченные cookie всё известно заранее: сразу к браузеру, без лишнего запроса
        if (askBrowserFirst && browser?.cookiesExpired() == true) {
            suspectKey = sentKey
            return true
        }
        val signal = probeSessionExpired()
        if (signal == null) {
            probedKey = sentKey
            probedAt = clock()
            return false
        }
        if (askBrowserFirst) {
            suspectKey = sentKey
            return true
        }
        if (browser?.ownsCookies() == true && browser.cookiesExpired()) {
            // обновить из профиля пока не удалось (сеть, зависший браузер): по старым cookie о входе судить нельзя
            Log.w(TAG, "вход сохранён: cookie просрочены и ещё не обновлены")
            missedFresh = true
            probedKey = sentKey
            probedAt = clock()
            return false
        }
        expire(gen, "$signal (проверка accounts_list)")
        return false
    }

    /**
     * accounts_list: 401, 403 с ответом API или «гостевой» ответ — сессия действительно мертва (вернуть признак);
     * сеть, 5xx, HTML-страница ограничения по IP, успех — нет (null).
     */
    private suspend fun probeSessionExpired(): String? = try {
        val signal = SessionSignals.loggedOutSignal(accountsList(session, reportExpiry = false))
        if (signal == null) Log.i(TAG, "подозрение на потерю входа не подтверждено: accounts_list принял вход")
        signal
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is HttpStatusException && e.authFailure) "HTTP ${e.code}"
        else { Log.w(TAG, "проверить вход не удалось: ${describe(e)}; вход сохранён"); null }
    }

    /** Есть ли вход (в том числе признанный недействительным), который стоит поддерживать. */
    suspend fun hasKeptSession(): Boolean {
        awaitLoad()
        return session != null || dormant != null
    }

    /** Есть ли вообще сохранённый вход: false только если файла сессии нет. */
    suspend fun hasSavedSession(): Boolean {
        if (hasKeptSession()) return true
        return withContext(Dispatchers.IO) { runCatching { store.exists() }.getOrDefault(true) }
    }

    /**
     * Заменяет cookie сессии свежими из профиля браузера. «Личность» сессии не меняется (коллекция не перезагружается).
     * Сначала проверяется, что сервер принимает их и что это тот же аккаунт и канал. Вход, признанный потерянным,
     * при этом восстанавливается.
     */
    suspend fun applyBrowserCookies(cookies: String): CookieRefresh {
        awaitLoad()
        val gen = generation.get()
        val base = session ?: dormant ?: return CookieRefresh.NO_SESSION
        if (!SapisidAuth.hasSigningCookie(parseCookies(cookies))) return CookieRefresh.REJECTED
        val candidate = base.copy(cookies = cookies, expiredAt = null)
        val accounts = try {
            val answer = accountsList(candidate, reportExpiry = false)
            if (SessionSignals.loggedOutSignal(answer) != null) return CookieRefresh.REJECTED
            AccountsParser.parse(answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpStatusException && e.authFailure) return CookieRefresh.REJECTED
            Log.w(TAG, "проверить cookie из браузера не удалось: ${describe(e)}")
            return CookieRefresh.FAILED
        }
        if (accounts.isEmpty()) return CookieRefresh.FAILED
        if (!sameAccount(base, cookies, accounts)) return CookieRefresh.FOREIGN_ACCOUNT
        return withContext(Dispatchers.IO) {
            storeMutex.withLock {
                var revived = false
                val applied = synchronized(sessionLock) {
                    // пока проверяли, могли выйти, войти заново или сменить аккаунт
                    if (generation.get() != gen) return@synchronized null
                    val current = session
                    val next = current?.copy(cookies = cookies) ?: candidate
                    session = next
                    if (current == null) {
                        revived = true
                        dormant = null
                        generation.incrementAndGet()
                        _expired.value = false
                        _expiredNotice.value = false
                        _state.value = AuthState.LoggedIn(next.account.toAccount())
                    }
                    browserAppliedAt = clock()
                    browserRevision++
                    next
                } ?: return@withLock CookieRefresh.NO_SESSION
                if (revived) {
                    publishSession()
                    Log.i(TAG, "вход восстановлен из профиля браузера, ${lifetime(applied)}")
                }
                runCatchingCancellable { store.save(applied) }
                if (missedFresh) {
                    missedFresh = false
                    _recovered.tryEmit(Unit)
                }
                CookieRefresh.APPLIED
            }
        }
    }

    /**
     * Тот же аккаунт и канал: канал бренда опознаётся по pageId; основной — тем же ключом подписи (тот же вход Google)
     * либо совпадением адреса, имени канала или названия. authUser остаётся прежним.
     */
    private fun sameAccount(base: StoredSession, cookies: String, accounts: List<ParsedAccount>): Boolean {
        val stored = base.account
        val pageId = stored?.pageId
        if (pageId != null) return accounts.any { it.account.pageId == pageId }
        val main = accounts.filter { it.account.pageId == null }
        val key = SapisidAuth.signingValue(parseCookies(base.cookies))
        if (main.isNotEmpty() && key != null && key == SapisidAuth.signingValue(parseCookies(cookies))) return true
        if (stored == null) return false
        return main.any { (a, _) ->
            val email = stored.email?.takeIf { '@' in it }
            val otherEmail = a.email?.takeIf { '@' in it }
            when {
                email != null && otherEmail != null -> email == otherEmail
                stored.handle != null && a.handle != null -> stored.handle == a.handle
                else -> stored.name == a.name && stored.name != UNKNOWN_ACCOUNT
            }
        }
    }

    private suspend fun accountsList(s: StoredSession?, reportExpiry: Boolean): JsonObject =
        postJson("account/accounts_list", JsonObject(mapOf("context" to WebRemix.context(s?.visitorData))), authed = true, reportExpiry = reportExpiry, using = s)

    private class HttpStatusException(val code: Int, val authFailure: Boolean, endpoint: String) : java.io.IOException("HTTP $code на $endpoint")

    override suspend fun updateCookies(setCookieHeaders: List<String>, sentKey: String?) {
        if (setCookieHeaders.isEmpty()) return
        withContext(Dispatchers.IO) {
            // чтение → слияние → запись целиком под мьютексом; выход/протухание/смена аккаунта не воскресятся
            storeMutex.withLock {
                val s = session ?: return@withLock
                // ответ на запрос прежней сессии не должен подмешивать свои cookie в новую
                if (sentKey != null && sentKey != sessionKey) return@withLock
                var setCookieHeaders = setCookieHeaders
                if (browser?.ownsCookies() == true) {
                    // Привязанной сессией владеет профиль браузера: значения из ответов Lyra не должны затирать его cookie.
                    // Сразу после обновления пропускаем всё: это могут быть ответы на запросы со старыми cookie.
                    val applied = browserAppliedAt
                    if (applied != null && clock() - applied in 0 until BROWSER_SETTLE_MS) return@withLock
                    setCookieHeaders = setCookieHeaders.filterNot { isBoundCookie(it.substringBefore('=').trim()) }
                    if (setCookieHeaders.isEmpty()) return@withLock
                }
                val seen = SessionSignals.describeSetCookies(s.cookies, setCookieHeaders, clock())
                val fresh = seen.filter { (name, what) -> worthLogging(name, changed = !what.startsWith("без изменений")) }
                if (fresh.isNotEmpty()) Log.i(TAG, "куки от сервера: " + fresh.entries.joinToString("; ") { "${it.key} (${it.value})" })
                val merged = SessionSignals.mergeSetCookies(s.cookies, setCookieHeaders) ?: return@withLock
                val ns = s.copy(cookies = merged)
                if (!casSession(s, ns)) return@withLock
                runCatchingCancellable { store.save(ns) }
            }
        }
    }

    /**
     * Первое появление cookie — всегда; смена значения — не чаще раза в час на имя (SIDCC и *PSIDCC меняются почти
     * в каждом ответе). Смены *PSIDTS и *PSIDRTS пишутся все: по ним видно ротацию сессии.
     */
    private fun worthLogging(name: String, changed: Boolean): Boolean {
        val first = loggedCookieNames.add(name)
        if (!changed) return first
        val now = clock()
        val last = cookieChangeLoggedAt[name]
        val rotation = name.endsWith("PSIDTS") || name.endsWith("PSIDRTS")
        if (!first && !rotation && last != null && now - last in 0 until COOKIE_LOG_EVERY_MS) return false
        cookieChangeLoggedAt[name] = now
        return true
    }

    override suspend fun completeLogin(cookies: String) = completeLogin(cookies, null, null)

    /** [visitorData]/[dataSyncId] — из `ytcfg` страницы music.youtube.com (если WebView смог их прочитать). */
    suspend fun completeLogin(cookies: String, visitorData: String?, dataSyncId: String?) {
        awaitLoad()
        val map = parseCookies(cookies)
        require(SapisidAuth.hasSigningCookie(map)) { "В cookie нет SAPISID — вход не завершён" }
        Log.i(TAG, "вход: получены куки " + map.keys.joinToString(", ") { SessionSignals.safeName(it) })
        var s = StoredSession(cookies = cookies, loginAt = clock(), visitorData = visitorData?.takeIf { it.isNotBlank() }?.let(WebRemix::normalizeVisitor), dataSyncId = dataSyncId?.takeIf { it.isNotBlank() })
        onAccountDropped()
        setSession(s)
        if (s.visitorData == null) {
            s = s.copy(visitorData = runCatchingCancellable { fetchVisitorData(authed = true, reportExpiry = false) }.getOrNull())
            if (!casSession(session, s)) return
        }
        val accounts = runCatchingCancellable { fetchAccounts(reportExpiry = false) }
            .onFailure { Log.w(TAG, "вход: список аккаунтов не получен: ${describe(it)}") }
            .getOrDefault(emptyList())
        val chosen = accounts.firstOrNull { it.isSelected } ?: accounts.firstOrNull()
        s = s.copy(account = chosen?.account?.toStored() ?: StoredAccount(name = UNKNOWN_ACCOUNT))
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                // за время запросов могли выйти/войти заново — тогда не затираем
                if (session == null || session?.cookies != s.cookies) return@withLock
                setSession(s)
                store.save(s)
                _expired.value = false
                _expiredNotice.value = false
                _checking.value = false
                _state.value = AuthState.LoggedIn(s.account.toAccount())
                // пока шёл вход, запросы с новыми cookie ещё числились за прежним аккаунтом: их ответы не должны остаться
                onAccountDropped()
                publishSession()
                Log.i(TAG, "вход выполнен")
            }
        }
    }

    override suspend fun logout() {
        awaitLoad()
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                setSession(null)
                onAccountDropped()
                _expired.value = false
                _expiredNotice.value = false
                store.clear()
                _checking.value = false
                _state.value = AuthState.Guest
                publishSession()
                Log.i(TAG, "выход из аккаунта")
            }
        }
        browser?.let { withContext(NonCancellable) { it.forget() } }
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { c -> CookieManager.getInstance().removeAllCookies { c.resume(Unit) } }
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    override suspend fun availableAccounts(): List<Account> {
        awaitFreshCookies()
        awaitLoad()
        if (session == null) return emptyList()
        return fetchAccounts().map { it.account }
    }

    override suspend fun selectAccount(account: Account) {
        awaitLoad()
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                val s = session ?: return@withLock
                val ns = s.copy(account = account.toStored())
                if (!casSession(s, ns, bump = true)) return@withLock
                store.save(ns)
                _state.value = AuthState.LoggedIn(account)
                onAccountDropped()
                publishSession()
            }
        }
    }

    override suspend fun authHeaders(origin: String): Map<String, String> {
        awaitFreshCookies()
        awaitLoad()
        val vd = visitorData()
        val s = session
        val h = LinkedHashMap<String, String>()
        h["Origin"] = origin
        h["X-Goog-Visitor-Id"] = vd
        if (s == null) return h
        val auth = SapisidAuth.authorization(parseCookies(s.cookies), origin, clock() / 1000)
        h["Cookie"] = s.cookies
        if (auth != null) h["Authorization"] = auth
        h["X-Goog-AuthUser"] = s.authUser.toString()
        s.account?.pageId?.let { h["X-Goog-PageId"] = it }
        return h
    }

    override suspend fun visitorData(): String {
        awaitLoad()
        (session?.visitorData ?: guestVisitor)?.let { return it }
        return visitorMutex.withLock {
            (session?.visitorData ?: guestVisitor)?.let { return@withLock it }
            val vd = fetchVisitorData(authed = false)
            guestVisitor = vd
            withContext(Dispatchers.IO) { prefs.edit().putString("visitorData", vd).apply() }
            vd
        }
    }

    /** Сбросить visitorData (например, после «Sign in to confirm you're not a bot»). */
    suspend fun refreshVisitorData(): String {
        awaitLoad()
        guestVisitor = null
        withContext(Dispatchers.IO) { prefs.edit().remove("visitorData").apply() }
        session?.let { s -> casSession(s, s.copy(visitorData = null)) }
        return visitorData()
    }

    private suspend fun fetchVisitorData(authed: Boolean, reportExpiry: Boolean = true): String {
        val resp = postJson("visitor_id", JsonObject(mapOf("context" to WebRemix.context())), authed, reportExpiry)
        val raw = (resp["responseContext"]?.jsonObject?.get("visitorData") as? JsonPrimitive)?.contentOrNull
            ?: error("visitorData отсутствует в ответе")
        // приходит URL-кодированным (…%3D%3D); во всех запросах используем декодированный вид
        return URLDecoder.decode(raw, "UTF-8")
    }

    private suspend fun fetchAccounts(reportExpiry: Boolean = true): List<ParsedAccount> =
        AccountsParser.parse(accountsList(session, reportExpiry))

    private suspend fun postJson(
        endpoint: String,
        body: JsonObject,
        authed: Boolean,
        reportExpiry: Boolean = true,
        using: StoredSession? = session,
    ): JsonObject = withContext(Dispatchers.IO) {
        val b = Request.Builder()
            .url("${WebRemix.API}$endpoint?prettyPrint=false")
            .header("User-Agent", WebRemix.USER_AGENT)
            .header("Origin", WebRemix.ORIGIN)
            .header("Referer", WebRemix.ORIGIN + "/")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", WebRemix.CLIENT_ID.toString())
            .header("X-YouTube-Client-Version", WebRemix.VERSION)
        val gen = generation.get()
        val s = using
        if (authed && s != null) {
            SapisidAuth.authorization(parseCookies(s.cookies), WebRemix.ORIGIN, clock() / 1000)?.let { b.header("Authorization", it) }
            b.header("Cookie", s.cookies).header("X-Goog-AuthUser", s.authUser.toString())
            s.visitorData?.let { b.header("X-Goog-Visitor-Id", it) }
        }
        b.post(json.encodeToString(JsonElement.serializer(), body).toRequestBody("application/json".toMediaType()))
        http.newCall(b.build()).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                Log.w(TAG, "$endpoint -> HTTP ${r.code}")
                val authFailure = SessionSignals.isAuthFailure(r.code, text)
                if (reportExpiry && authed && s != null && authFailure) {
                    val key = sessionKey
                    // с сохранённым профилем сначала пробуем обновить cookie из него (вне этого запроса)
                    if (browser?.ownsCookies() != true) expire(gen, "HTTP ${r.code} на $endpoint")
                    else if (generation.get() == gen) scope.launch { verifyAndReportExpired(key) }
                }
                throw HttpStatusException(r.code, authFailure, endpoint)
            }
            json.parseToJsonElement(text).jsonObject
        }
    }

    private fun StoredAccount?.toAccount() = this?.let { Account(it.name, it.email, it.handle, it.avatarUrl, it.pageId) }
        ?: Account(name = UNKNOWN_ACCOUNT)

    private fun Account.toStored() = StoredAccount(name, email, handle, avatarUrl, pageId)

    /** Файл сессии по умолчанию. */
    companion object {
        private const val TAG = "VolnaAuth"
        private const val LOAD_RETRIES = 4
        private const val LOAD_RETRY_DELAY_MS = 2_000L
        private const val LOAD_WAIT_MS = 2_000L
        private const val RESTORE_STATE_MS = 4_000L
        private const val PROBE_REUSE_MS = 60_000L
        private const val COOKIE_LOG_EVERY_MS = 3_600_000L
        /** Дольше таймаута запроса: за это время приходят ответы на запросы, отправленные до обновления cookie. */
        private const val BROWSER_SETTLE_MS = 60_000L
        private const val UNKNOWN_ACCOUNT = "Аккаунт YouTube"
        private fun isBoundCookie(name: String) = name.endsWith("PSIDTS") || name.endsWith("PSIDRTS")
        fun defaultStore(context: Context, json: Json) =
            SessionStore(File(context.filesDir, "volna_session.bin"), KeystoreSecretBox(), json)
    }
}
