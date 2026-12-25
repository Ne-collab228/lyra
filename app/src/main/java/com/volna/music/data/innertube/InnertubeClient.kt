package com.volna.music.data.innertube

import com.volna.music.data.auth.SessionSignals
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.NotLoggedInException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Какой клиент InnerTube изображать. Для метаданных — всегда [WEB_REMIX]; остальные — точечно. */
enum class InnertubeClientKind { WEB_REMIX, ANDROID_MUSIC }

/**
 * HTTP-слой InnerTube: контекст, заголовки (в т. ч. авторизация из [AuthRepository]), ретраи, разбор JSON.
 * Возвращает «сырой» [JsonElement]; доменные модели собирают парсеры из `parse/`.
 */
@Singleton
class InnertubeClient @Inject constructor(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository,
    private val config: InnertubeConfig,
) {
    /**
     * POST `<baseUrl><endpoint>`.
     * @param continuation токен продолжения — передаётся в query (`ctoken` + `continuation`), как делает ytmusicapi.
     * @param personal имя операции для журнала, если ответ имеет смысл только для вошедшего (библиотека, лайк):
     *   тогда «гостевой» ответ — не пустой список, а ошибка, и сбой пишется в журнал (класс и HTTP-код).
     */
    suspend fun post(
        endpoint: String,
        body: JsonObject = JsonObject(emptyMap()),
        continuation: String? = null,
        kind: InnertubeClientKind = InnertubeClientKind.WEB_REMIX,
        extraQuery: Map<String, String> = emptyMap(),
        personal: String? = null,
    ): JsonElement {
        if (personal == null) return request(endpoint, body, continuation, kind, extraQuery, personal = false)
        return try {
            request(endpoint, body, continuation, kind, extraQuery, personal = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = (e as? InnertubeHttpException)?.let { " HTTP ${it.code}" }.orEmpty()
            InnertubeLog.warn("не удалось: $personal, ${e.javaClass.simpleName}$code")
            throw e
        }
    }

    private suspend fun request(
        endpoint: String,
        body: JsonObject,
        continuation: String?,
        kind: InnertubeClientKind,
        extraQuery: Map<String, String>,
        personal: Boolean,
        retried: Boolean = false,
    ): JsonElement {
        // с заведомо просроченными cookie сервер ответит как гостю: сначала ждём их обновления (Windows)
        if (!retried) softlySuspend { auth.awaitFreshCookies() }
        // авторизован ли запрос — фиксируем до отправки (состояние могло смениться за время ответа)
        val authed = auth.state.value is AuthState.LoggedIn
        val sentKey = auth.sessionKey
        val revision = auth.browserRevision
        // пока проверяли вход, cookie обновились из браузера: этот запрос ушёл со старыми
        fun stale() = !retried && sentKey == auth.sessionKey && revision != auth.browserRevision
        val request = buildRequest(endpoint, body, continuation, kind, extraQuery)
        val resp = executeWithRetry(request)
        val (code, text) = resp
        // истечением считаем только 401/403 от WEB_REMIX (ANDROID_MUSIC и лимиты/бот-проверки — не повод), с подтверждением
        if (authed && kind == InnertubeClientKind.WEB_REMIX && SessionSignals.isAuthFailure(code, text)) {
            softlySuspend { auth.verifyAndReportExpired(sentKey) }
            if (stale()) return request(endpoint, body, continuation, kind, extraQuery, personal, retried = true)
            if (personal && auth.state.value !is AuthState.LoggedIn) throw NotLoggedInException()
        }
        if (code !in 200..299) throw InnertubeHttpException(code, text.take(300))
        val parsed = withContext(Dispatchers.Default) {
            try {
                json.parseToJsonElement(text)
            } catch (e: Exception) {
                throw InnertubeParseException("ответ не JSON (${text.take(80)})", e)
            }
        }
        val loggedOut = if (authed && kind == InnertubeClientKind.WEB_REMIX) SessionSignals.loggedOutSignal(parsed) else null
        if (loggedOut != null) {
            InnertubeLog.warn("гостевой ответ на $endpoint, признак: $loggedOut; перепроверяю вход")
            softlySuspend { auth.verifyAndReportExpired(sentKey) }
            if (stale()) return request(endpoint, body, continuation, kind, extraQuery, personal, retried = true)
            if (personal) {
                if (auth.state.value !is AuthState.LoggedIn) throw NotLoggedInException()
                throw InnertubeOperationException("YouTube Music не принял вход. Повторите позже")
            }
        } else if (authed && resp.setCookies.isNotEmpty()) {
            // ротация cookie (__Secure-*PSIDTS и др.); из «гостевого» ответа их не берём; значения не логируем
            softlySuspend { auth.updateCookies(resp.setCookies, sentKey) }
        }
        return parsed
    }

    private suspend inline fun softlySuspend(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            InnertubeLog.warn("AuthRepository: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun buildRequest(
        endpoint: String,
        body: JsonObject,
        continuation: String?,
        kind: InnertubeClientKind,
        extraQuery: Map<String, String>,
    ): Request {
        val visitor = softly { auth.visitorData() }
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it.contains('%')) runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) else it }

        val (name, version, id, ua) = when (kind) {
            InnertubeClientKind.WEB_REMIX -> ClientProfile(config.clientName, config.clientVersion, config.clientId, config.userAgent)
            InnertubeClientKind.ANDROID_MUSIC -> ClientProfile(
                InnertubeConfig.ANDROID_MUSIC_NAME, InnertubeConfig.ANDROID_MUSIC_VERSION,
                InnertubeConfig.ANDROID_MUSIC_ID, InnertubeConfig.ANDROID_MUSIC_UA,
            )
        }
        val full = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", name)
                    put("clientVersion", version)
                    // Пустые hl/gl слать нельзя (HTTP 400) — поэтому только непустые.
                    if (config.hl.isNotBlank()) put("hl", config.hl)
                    if (config.gl.isNotBlank()) put("gl", config.gl)
                    if (visitor != null) put("visitorData", visitor)
                })
            })
            for ((k, v) in body) put(k, v)
        }

        val url = (config.baseUrl + endpoint).toHttpUrl().newBuilder()
            .addQueryParameter("prettyPrint", "false")
            .apply {
                if (continuation != null) {
                    addQueryParameter("ctoken", continuation)
                    addQueryParameter("continuation", continuation)
                }
                extraQuery.forEach { (k, v) -> addQueryParameter(k, v) }
            }
            .build()

        val rb = Request.Builder().url(url)
            .post(json.encodeToString(JsonObject.serializer(), full).toRequestBody(JSON_MEDIA))
            .header("User-Agent", ua)
            .header("Origin", InnertubeConfig.ORIGIN)
            .header("X-Origin", InnertubeConfig.ORIGIN)
            .header("Referer", InnertubeConfig.ORIGIN + "/")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", id)
            .header("X-YouTube-Client-Version", version)
            .header("Accept-Language", "${config.hl}-${config.gl},${config.hl};q=0.9,en;q=0.5")
        if (visitor != null) rb.header("X-Goog-Visitor-Id", visitor)
        // Заголовки авторизации/посетителя от AuthRepository перекрывают значения по умолчанию.
        (softly { auth.authHeaders(InnertubeConfig.ORIGIN) } ?: emptyMap())
            .forEach { (k, v) -> rb.header(k, v) }
        return rb.build()
    }

    private suspend fun executeWithRetry(request: Request): HttpResult {
        var attempt = 0
        var lastIo: IOException? = null
        while (attempt < config.maxAttempts) {
            attempt++
            try {
                val r = execute(request)
                val retryable = r.code == 429 || r.code in 500..599
                if (!retryable || attempt >= config.maxAttempts) return r
                val code = r.code
                InnertubeLog.debug("HTTP $code, повтор $attempt/${config.maxAttempts}")
            } catch (e: IOException) {
                lastIo = e
                if (attempt >= config.maxAttempts) throw InnertubeNetworkException(e)
                InnertubeLog.debug("Сеть: ${e.message}, повтор $attempt/${config.maxAttempts}")
            }
            delay(config.retryBaseDelayMs shl (attempt - 1))
        }
        throw InnertubeNetworkException(lastIo ?: IOException("нет ответа"))
    }

    private suspend fun execute(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val cookies = response.headers("Set-Cookie")
                    val text = response.use { it.body.string() }
                    if (cont.isActive) cont.resume(HttpResult(response.code, text, cookies))
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                } catch (e: CancellationException) {
                    // корутина уже отменена
                }
            }
        })
    }

    /** Сбой получения visitorData/заголовков не должен ломать запрос (уйдёт без них), но отмену пробрасываем. */
    private inline fun <T> softly(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        InnertubeLog.warn("AuthRepository: ${e.message}")
        null
    }

    private data class HttpResult(val code: Int, val text: String, val setCookies: List<String> = emptyList())

    private data class ClientProfile(val name: String, val version: String, val id: String, val userAgent: String)

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

/** Удобный конструктор тела запроса. */
internal fun body(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

internal fun kotlinx.serialization.json.JsonObjectBuilder.putIfNotNull(key: String, value: String?) {
    if (value != null) put(key, JsonPrimitive(value))
}
