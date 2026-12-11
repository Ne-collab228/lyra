package com.volna.music.data.stream

import com.volna.music.data.auth.WebRemix
import com.volna.music.domain.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class PlayerCallResult(val http: Int, val parsed: ParsedPlayer?, val error: String?)

fun interface PlayerFetcher {
    suspend fun fetch(variant: ClientVariant, videoId: String): PlayerCallResult
}

/** Вызов /youtubei/v1/player от имени одного клиента. */
class PlayerApi(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository,
    private val poTokens: PoTokenProvider,
    private val js: JsPlayer = NoJsPlayer,
) : PlayerFetcher {
    override suspend fun fetch(variant: ClientVariant, videoId: String): PlayerCallResult = withContext(Dispatchers.IO) {
        val spec = variant.spec
        val visitor = runCatching { auth.visitorData() }.getOrNull()
        val body = LinkedHashMap<String, JsonElement>()
        body["context"] = JsonObject(
            buildMap {
                put("client", spec.context(WebRemix.hl(), WebRemix.gl(), visitor))
                put("user", JsonObject(mapOf("lockedSafetyMode" to JsonPrimitive(false))))
                if (spec.embedUrl != null) put("thirdParty", JsonObject(mapOf("embedUrl" to JsonPrimitive(spec.embedUrl))))
            },
        )
        body["videoId"] = JsonPrimitive(videoId)
        body["contentCheckOk"] = JsonPrimitive(true)
        body["racyCheckOk"] = JsonPrimitive(true)
        val sts = if (spec.needsSts) js.signatureTimestamp(videoId) else null
        body["playbackContext"] = JsonObject(
            mapOf(
                "contentPlaybackContext" to JsonObject(
                    buildMap {
                        put("html5Preference", JsonPrimitive("HTML5_PREF_WANTS"))
                        if (sts != null) put("signatureTimestamp", JsonPrimitive(sts))
                    },
                ),
            ),
        )
        if (spec.acceptsPoToken && visitor != null) {
            runCatching { poTokens.playerToken(videoId, visitor) }.getOrNull()?.let {
                body["serviceIntegrityDimensions"] = JsonObject(mapOf("poToken" to JsonPrimitive(it)))
            }
        }
        val payload = json.encodeToString(JsonElement.serializer(), JsonObject(body))
        val authed = variant.withAuth && spec.supportsAuth
        var r = send(spec, payload, visitor, authed, minimalAuth = false)
        if (authed && r.http == 400) {
            // 400 на запрос с cookie: пробуем облегчённый вариант (только SAPISIDHASH, без visitorData сессии)
            val r2 = send(spec, payload.replace(Regex(",\"visitorData\":\"[^\"]*\""), ""), null, true, minimalAuth = true)
            if (r2.parsed != null) return@withContext r2
            r = PlayerCallResult(r.http, null, r.error + " | retry: " + r2.error)
        }
        r
    }

    private suspend fun send(spec: ClientSpec, payload: String, visitor: String?, authed: Boolean, minimalAuth: Boolean): PlayerCallResult {
        val rb = Request.Builder()
            .url("https://${spec.host}/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", spec.userAgent)
            .header("Origin", spec.origin)
            .header("X-YouTube-Client-Name", spec.clientId.toString())
            .header("X-YouTube-Client-Version", spec.version)
        if (spec.host.startsWith("music.")) rb.header("Referer", spec.origin + "/")
        if (authed) {
            for ((k, v) in auth.authHeaders(spec.origin)) {
                if (minimalAuth && k == "X-Goog-Visitor-Id") continue
                rb.header(k, if (minimalAuth && k == "Authorization") v.substringBefore(" SAPISID1PHASH").substringBefore(" SAPISID3PHASH") else v)
            }
            rb.header("X-Youtube-Bootstrap-Logged-In", "true")
        } else if (visitor != null) {
            rb.header("X-Goog-Visitor-Id", visitor)
        }
        rb.post(payload.toRequestBody("application/json".toMediaType()))
        return try {
            http.newCall(rb.build()).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) return@use PlayerCallResult(r.code, null, "HTTP ${r.code}: " + text.replace(Regex("\\s+"), " ").take(160))
                PlayerCallResult(r.code, PlayerResponseParser.parse(text), null)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            PlayerCallResult(0, null, e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }
}
