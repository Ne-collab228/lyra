package com.volna.music.data.auth

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.model.Account
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
) : AuthRepository {

    private val _state = MutableStateFlow<AuthState>(AuthState.Guest)
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    @Volatile private var session: StoredSession? = null
    @Volatile private var guestVisitor: String? = null
    private val prefs = context.getSharedPreferences("volna_auth_guest", Context.MODE_PRIVATE)
    private val visitorMutex = Mutex()

    init {
        guestVisitor = prefs.getString("visitorData", null)
        store.load()?.let { s ->
            session = s.copy(visitorData = s.visitorData?.let(WebRemix::normalizeVisitor))
            _state.value = AuthState.LoggedIn(s.account.toAccount())
        }
    }

    override suspend fun completeLogin(cookies: String) = completeLogin(cookies, null, null)

    /** [visitorData]/[dataSyncId] — из `ytcfg` страницы music.youtube.com (если WebView смог их прочитать). */
    suspend fun completeLogin(cookies: String, visitorData: String?, dataSyncId: String?) {
        val map = parseCookies(cookies)
        require(SapisidAuth.hasSigningCookie(map)) { "В cookie нет SAPISID — вход не завершён" }
        var s = StoredSession(cookies = cookies, visitorData = visitorData?.takeIf { it.isNotBlank() }?.let(WebRemix::normalizeVisitor), dataSyncId = dataSyncId?.takeIf { it.isNotBlank() })
        session = s
        if (s.visitorData == null) {
            s = s.copy(visitorData = runCatching { fetchVisitorData(authed = true) }.getOrNull())
            session = s
        }
        val accounts = runCatching { fetchAccounts() }.getOrDefault(emptyList())
        val chosen = accounts.firstOrNull { it.isSelected } ?: accounts.firstOrNull()
        s = s.copy(account = chosen?.account?.toStored() ?: StoredAccount(name = "Аккаунт YouTube"))
        session = s
        store.save(s)
        _state.value = AuthState.LoggedIn(s.account.toAccount())
    }

    override suspend fun logout() {
        session = null
        store.clear()
        _state.value = AuthState.Guest
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { c -> CookieManager.getInstance().removeAllCookies { c.resume(Unit) } }
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    override suspend fun availableAccounts(): List<Account> {
        if (session == null) return emptyList()
        return fetchAccounts().map { it.account }
    }

    override suspend fun selectAccount(account: Account) {
        val s = session ?: return
        val ns = s.copy(account = account.toStored())
        session = ns
        store.save(ns)
        _state.value = AuthState.LoggedIn(account)
    }

    override suspend fun authHeaders(origin: String): Map<String, String> {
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
        (session?.visitorData ?: guestVisitor)?.let { return it }
        return visitorMutex.withLock {
            (session?.visitorData ?: guestVisitor)?.let { return@withLock it }
            val vd = fetchVisitorData(authed = false)
            guestVisitor = vd
            prefs.edit().putString("visitorData", vd).apply()
            vd
        }
    }

    /** Сбросить visitorData (например, после «Sign in to confirm you're not a bot»). */
    suspend fun refreshVisitorData(): String {
        guestVisitor = null
        prefs.edit().remove("visitorData").apply()
        session = session?.copy(visitorData = null)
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

    private suspend fun postJson(endpoint: String, body: JsonObject, authed: Boolean): JsonObject = withContext(Dispatchers.IO) {
        val b = Request.Builder()
            .url("${WebRemix.API}$endpoint?prettyPrint=false")
            .header("User-Agent", WebRemix.USER_AGENT)
            .header("Origin", WebRemix.ORIGIN)
            .header("Referer", WebRemix.ORIGIN + "/")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", WebRemix.CLIENT_ID.toString())
            .header("X-YouTube-Client-Version", WebRemix.VERSION)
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
                throw java.io.IOException("HTTP ${r.code} на $endpoint")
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
        fun defaultStore(context: Context, json: Json) =
            SessionStore(File(context.filesDir, "volna_session.bin"), KeystoreSecretBox(), json)
    }
}
