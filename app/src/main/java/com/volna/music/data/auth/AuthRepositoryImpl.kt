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
import kotlinx.coroutines.SupervisorJob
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
        generation.incrementAndGet()
    }
    @Volatile private var guestVisitor: String? = null
    private val _expired = MutableStateFlow(false)
    override val sessionExpired: StateFlow<Boolean> = _expired.asStateFlow()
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
                if (s != null) {
                    // вход мог завершиться, пока читали файл — не затираем
                    synchronized(sessionLock) {
                        if (session == null) {
                            session = s.copy(visitorData = s.visitorData?.let(WebRemix::normalizeVisitor))
                            generation.incrementAndGet()
                            _state.value = AuthState.LoggedIn(s.account.toAccount())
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

    /** Ждём восстановления сессии не дольше [LOAD_WAIT_MS]; дальше работаем как гость, повторы идут в фоне. */
    private suspend fun awaitLoad() {
        withTimeoutOrNull(LOAD_WAIT_MS) { loadJob.join() }
    }

    override suspend fun awaitRestored() { awaitLoad() }

    override fun reportSessionExpired() {
        expire(generation.get())
    }

    /** Сбросить сессию, только если её «личность» всё ещё [gen] (запрос мог уйти со старой сессией). */
    private fun expire(gen: Long) {
        synchronized(sessionLock) {
            // во время самого входа (state ещё Guest) 401 не считается протуханием
            if (session == null || _state.value !is AuthState.LoggedIn || generation.get() != gen) return
            Log.w(TAG, "сессия недействительна (401/403/loggedOut)")
            session = null
            generation.incrementAndGet()
            _expired.value = true
            _state.value = AuthState.Guest
        }
        scope.launch(Dispatchers.IO) { storeMutex.withLock { if (session == null) store.clear() } }
    }

    private val probeMutex = Mutex()

    override suspend fun verifyAndReportExpired(sentKey: String?) {
        if (sentKey == null || sentKey != sessionKey) return
        probeMutex.withLock {
            if (sentKey != sessionKey) return
            val gen = generation.get()
            if (probeSessionExpired()) expire(gen)
        }
    }

    /** accounts_list: 401/403 или loggedOut — сессия действительно мертва; сеть/5xx/успех — нет. */
    private suspend fun probeSessionExpired(): Boolean = try {
        val resp = postJson("account/accounts_list", JsonObject(mapOf("context" to WebRemix.context(session?.visitorData))), authed = true, reportExpiry = false)
        SessionSignals.isLoggedOut(resp)
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpStatusException) {
        SessionSignals.isAuthFailure(e.code)
    } catch (e: Exception) {
        false
    }

    private class HttpStatusException(val code: Int, endpoint: String) : java.io.IOException("HTTP $code на $endpoint")

    override suspend fun updateCookies(setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        withContext(Dispatchers.IO) {
            // чтение → слияние → запись целиком под мьютексом; выход/протухание/смена аккаунта не воскресятся
            storeMutex.withLock {
                val s = session ?: return@withLock
                val merged = SessionSignals.mergeSetCookies(s.cookies, setCookieHeaders) ?: return@withLock
                val ns = s.copy(cookies = merged)
                if (!casSession(s, ns)) return@withLock
                runCatchingCancellable { store.save(ns) }
            }
        }
    }

    override suspend fun completeLogin(cookies: String) = completeLogin(cookies, null, null)

    /** [visitorData]/[dataSyncId] — из `ytcfg` страницы music.youtube.com (если WebView смог их прочитать). */
    suspend fun completeLogin(cookies: String, visitorData: String?, dataSyncId: String?) {
        awaitLoad()
        val map = parseCookies(cookies)
        require(SapisidAuth.hasSigningCookie(map)) { "В cookie нет SAPISID — вход не завершён" }
        var s = StoredSession(cookies = cookies, visitorData = visitorData?.takeIf { it.isNotBlank() }?.let(WebRemix::normalizeVisitor), dataSyncId = dataSyncId?.takeIf { it.isNotBlank() })
        setSession(s)
        if (s.visitorData == null) {
            s = s.copy(visitorData = runCatchingCancellable { fetchVisitorData(authed = true) }.getOrNull())
            if (!casSession(session, s)) return
        }
        val accounts = runCatchingCancellable { fetchAccounts() }.getOrDefault(emptyList())
        val chosen = accounts.firstOrNull { it.isSelected } ?: accounts.firstOrNull()
        s = s.copy(account = chosen?.account?.toStored() ?: StoredAccount(name = "Аккаунт YouTube"))
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                // за время запросов могли выйти/войти заново — тогда не затираем
                if (session == null || session?.cookies != s.cookies) return@withLock
                setSession(s)
                store.save(s)
                _expired.value = false
                _state.value = AuthState.LoggedIn(s.account.toAccount())
            }
        }
    }

    override suspend fun logout() {
        awaitLoad()
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                setSession(null)
                _expired.value = false
                store.clear()
                _state.value = AuthState.Guest
            }
        }
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { c -> CookieManager.getInstance().removeAllCookies { c.resume(Unit) } }
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    override suspend fun availableAccounts(): List<Account> {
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
            }
        }
    }

    override suspend fun authHeaders(origin: String): Map<String, String> {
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

    private suspend fun fetchVisitorData(authed: Boolean): String {
        val resp = postJson("visitor_id", JsonObject(mapOf("context" to WebRemix.context())), authed)
        val raw = (resp["responseContext"]?.jsonObject?.get("visitorData") as? JsonPrimitive)?.contentOrNull
            ?: error("visitorData отсутствует в ответе")
        // приходит URL-кодированным (…%3D%3D); во всех запросах используем декодированный вид
        return URLDecoder.decode(raw, "UTF-8")
    }

    private suspend fun fetchAccounts(): List<ParsedAccount> {
        val resp = postJson("account/accounts_list", JsonObject(mapOf("context" to WebRemix.context(session?.visitorData))), authed = true)
        return AccountsParser.parse(resp)
    }

    private suspend fun postJson(endpoint: String, body: JsonObject, authed: Boolean, reportExpiry: Boolean = true): JsonObject = withContext(Dispatchers.IO) {
        val b = Request.Builder()
            .url("${WebRemix.API}$endpoint?prettyPrint=false")
            .header("User-Agent", WebRemix.USER_AGENT)
            .header("Origin", WebRemix.ORIGIN)
            .header("Referer", WebRemix.ORIGIN + "/")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", WebRemix.CLIENT_ID.toString())
            .header("X-YouTube-Client-Version", WebRemix.VERSION)
        val gen = generation.get()
        val s = session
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
                if (reportExpiry && authed && s != null && SessionSignals.isAuthFailure(r.code)) expire(gen)
                throw HttpStatusException(r.code, endpoint)
            }
            json.parseToJsonElement(text).jsonObject
        }
    }

    private fun StoredAccount?.toAccount() = this?.let { Account(it.name, it.email, it.handle, it.avatarUrl, it.pageId) }
        ?: Account(name = "Аккаунт YouTube")

    private fun Account.toStored() = StoredAccount(name, email, handle, avatarUrl, pageId)

    /** Файл сессии по умолчанию. */
    companion object {
        private const val TAG = "VolnaAuth"
        private const val LOAD_RETRIES = 4
        private const val LOAD_RETRY_DELAY_MS = 2_000L
        private const val LOAD_WAIT_MS = 2_000L
        fun defaultStore(context: Context, json: Json) =
            SessionStore(File(context.filesDir, "volna_session.bin"), KeystoreSecretBox(), json)
    }
}
