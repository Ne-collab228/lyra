package com.volna.music.data.auth

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/** Константы клиента WEB_REMIX (YouTube Music Web), общие для auth и stream. */
object WebRemix {
    const val ORIGIN = "https://music.youtube.com"
    const val VERSION = "1.20261207.01.00"
    const val CLIENT_ID = 67
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    const val API = "$ORIGIN/youtubei/v1/"

    /** visitorData из ytcfg приходит URL-кодированным (…%3D%3D); во всех запросах нужен декодированный вид. */
    fun normalizeVisitor(v: String): String =
        if (v.contains('%')) runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v) else v

    fun hl(): String = Locale.getDefault().language.ifBlank { "en" }
    fun gl(): String = Locale.getDefault().country.ifBlank { "US" }

    fun context(visitorData: String? = null): JsonObject = JsonObject(
        buildMap {
            put("client", JsonObject(buildMap {
                put("clientName", JsonPrimitive("WEB_REMIX"))
                put("clientVersion", JsonPrimitive(VERSION))
                put("hl", JsonPrimitive(hl()))
                put("gl", JsonPrimitive(gl()))
                if (!visitorData.isNullOrEmpty()) put("visitorData", JsonPrimitive(visitorData))
            }))
        },
    )
}
