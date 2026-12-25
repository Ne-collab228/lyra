package com.volna.music.desktop.platform

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Минимальный клиент DevTools Protocol к браузерной точке `ws://127.0.0.1:порт/devtools/browser/...`.
 * Заголовок Origin не отправляется (JDK его не добавляет), поэтому проверка источников в браузере остаётся включённой.
 * При входе к вкладкам не подключаемся (только Storage.getCookies, Target.getTargets, Browser.close). Скрытое обновление
 * сохранённого профиля подключается к своей вкладке, чтобы открыть YouTube Music и прочитать признак входа.
 */
internal class CdpClient private constructor(private val socket: WebSocket, private val pending: ConcurrentHashMap<Int, CompletableFuture<JsonObject>>) : AutoCloseable {
    private val ids = AtomicInteger()

    fun call(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 10_000, sessionId: String? = null): JsonObject {
        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonObject>()
        pending[id] = future
        try {
            val msg = buildJsonObject {
                put("id", JsonPrimitive(id)); put("method", JsonPrimitive(method)); put("params", params)
                sessionId?.let { put("sessionId", JsonPrimitive(it)) }
            }
            socket.sendText(msg.toString(), true).get(timeoutMs, TimeUnit.MILLISECONDS)
            val reply = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            reply["error"]?.let { throw IOException("CDP $method: ${it.jsonObject["message"]?.jsonPrimitive?.contentOrNull}") }
            return reply["result"]?.jsonObject ?: JsonObject(emptyMap())
        } catch (e: java.util.concurrent.ExecutionException) {
            throw IOException("CDP $method: ${e.cause?.javaClass?.simpleName}", e.cause)
        } catch (e: java.util.concurrent.TimeoutException) {
            throw IOException("CDP $method: нет ответа")
        } finally {
            pending.remove(id)
        }
    }

    override fun close() {
        runCatching { socket.sendClose(WebSocket.NORMAL_CLOSURE, "").orTimeout(1, TimeUnit.SECONDS) }
        socket.abort()
        pending.values.forEach { it.completeExceptionally(IOException("closed")) }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun connect(url: String, timeoutMs: Long = 5_000): CdpClient {
            val pending = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
            val listener = object : WebSocket.Listener {
                private val buf = StringBuilder()
                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buf.append(data)
                    if (last) {
                        val text = buf.toString(); buf.setLength(0)
                        runCatching {
                            val o = json.parseToJsonElement(text).jsonObject
                            val id = o["id"]?.jsonPrimitive?.int
                            if (id != null) pending[id]?.complete(o)
                        }
                    }
                    webSocket.request(1)
                    return null
                }
                override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? {
                    pending.values.forEach { it.completeExceptionally(IOException("closed")) }
                    return null
                }
                override fun onError(webSocket: WebSocket, error: Throwable) {
                    pending.values.forEach { it.completeExceptionally(error) }
                }
            }
            val http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build()
            val ws = http.newWebSocketBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).buildAsync(URI.create(url), listener).get(timeoutMs + 1000, TimeUnit.MILLISECONDS)
            return CdpClient(ws, pending)
        }
    }
}

internal data class BrowserCookie(
    val name: String, val value: String, val domain: String, val path: String,
    /** Срок действия, секунды Unix; null у сессионной cookie. */
    val expires: Long? = null,
)

internal fun JsonObject.cookies(): List<BrowserCookie> =
    this["cookies"]?.jsonArray.orEmpty().mapNotNull {
        val o = it.jsonObject
        BrowserCookie(
            o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
            o["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
            o["domain"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
            o["path"]?.jsonPrimitive?.contentOrNull ?: "/",
            o["expires"]?.jsonPrimitive?.doubleOrNull?.takeIf { e -> e > 0 }?.toLong(),
        )
    }
