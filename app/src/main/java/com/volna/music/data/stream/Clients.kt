package com.volna.music.data.stream

import com.volna.music.data.auth.WebRemix
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Описание клиента InnerTube для /player (значения — из yt-dlp/InnerTubeX, см. docs/research/youtube.md §1.3, §3). */
data class ClientSpec(
    /** Внутреннее имя (для статистики и диагностики). */
    val key: String,
    val clientName: String,
    val clientId: Int,
    val version: String,
    val host: String,
    val userAgent: String,
    val extra: Map<String, Any> = emptyMap(),
    val embedUrl: String? = null,
    /** Можно ли слать cookie/SAPISIDHASH (иначе всегда гостевой запрос). */
    val supportsAuth: Boolean = false,
    /** ANDROID_VR: первый Range проходит, второй даёт 403 — проверять оба до отдачи URL. */
    val needsSecondRangeCheck: Boolean = false,
    /** Умеет принимать PO Token (WEB_REMIX). */
    val acceptsPoToken: Boolean = false,
    /** Без signatureTimestamp в playbackContext отвечает «Необходимо перезагрузить страницу». */
    val needsSts: Boolean = false,
) {
    val origin: String get() = "https://$host"

    fun context(hl: String, gl: String, visitorData: String?): JsonObject {
        val m = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        m["clientName"] = JsonPrimitive(clientName)
        m["clientVersion"] = JsonPrimitive(version)
        for ((k, v) in extra) m[k] = when (v) {
            is Int -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }
        m["userAgent"] = JsonPrimitive(userAgent)
        m["hl"] = JsonPrimitive(hl)
        m["gl"] = JsonPrimitive(gl)
        if (!visitorData.isNullOrEmpty()) m["visitorData"] = JsonPrimitive(visitorData)
        return JsonObject(m)
    }
}

/** Клиент + режим входа: "VISIONOS" (гость) или "VISIONOS+auth" (с cookie). */
data class ClientVariant(val spec: ClientSpec, val withAuth: Boolean) {
    val key: String get() = if (withAuth) spec.key + "+auth" else spec.key
}

object Clients {
    private const val UA_WEB = WebRemix.USER_AGENT

    val WEB_REMIX = ClientSpec(
        key = "WEB_REMIX", clientName = "WEB_REMIX", clientId = WebRemix.CLIENT_ID, version = WebRemix.VERSION,
        host = "music.youtube.com", userAgent = UA_WEB, supportsAuth = true, acceptsPoToken = true, needsSts = true,
    )
    val VISIONOS = ClientSpec(
        key = "VISIONOS", clientName = "VISIONOS", clientId = 101, version = "1.02", host = "www.youtube.com",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        extra = mapOf("deviceMake" to "Apple", "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.5.23O471"),
        supportsAuth = true,
    )
    val TVHTML5 = ClientSpec(
        key = "TVHTML5", clientName = "TVHTML5", clientId = 7, version = "7.20260707.07.00", host = "www.youtube.com",
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
        supportsAuth = true, needsSts = true,
    )
    val TV_SAMSUNG = ClientSpec(
        key = "TV_SAMSUNG", clientName = "TVHTML5", clientId = 7, version = "5.20260707", host = "www.youtube.com",
        userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
        extra = mapOf("deviceMake" to "Samsung", "deviceModel" to "UKS9800", "osName" to "Tizen", "osVersion" to "2.4.0"),
        supportsAuth = true, needsSts = true,
    )
    val ANDROID_VR = ClientSpec(
        key = "ANDROID_VR", clientName = "ANDROID_VR", clientId = 28, version = "1.65.10", host = "www.youtube.com",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        extra = mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "androidSdkVersion" to 32, "osName" to "Android", "osVersion" to "12L"),
        needsSecondRangeCheck = true,
    )
    val IOS_PRODUCER = ClientSpec(
        key = "IOS_PRODUCER", clientName = "IOS_PRODUCER", clientId = 92, version = "0.147.945", host = "www.youtube.com",
        userAgent = "com.google.ios.ytcreator/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        extra = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
    )
    val IOS = ClientSpec(
        key = "IOS", clientName = "IOS", clientId = 5, version = "21.26.4", host = "www.youtube.com",
        userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        extra = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
    )

    /** Ключ NewPipeExtractor в цепочке. */
    const val NEWPIPE = "NEWPIPE"

    /** Основная ступень: то, что на устройстве работает (отчёт 2026-12-11: VISIONOS 8/10, IOS_PRODUCER 8/10, NewPipe 5–6/10). */
    val MAIN: List<String> = listOf("VISIONOS", "IOS_PRODUCER", NEWPIPE)

    /** Запасная ступень: пробуется только после основной (TV_SAMSUNG работает только с signatureTimestamp + расшифровкой). */
    val TAIL: List<String> = listOf("TV_SAMSUNG", "ANDROID_VR", "TVHTML5", "IOS")

    /** Клиенты с cookie: только при LOGIN_REQUIRED (возраст) или для качества MAX у вошедшего пользователя. */
    val AUTH: List<String> = listOf("TV_SAMSUNG+auth", "VISIONOS+auth", "WEB_REMIX+auth")

    private val ALL: Map<String, ClientVariant> =
        listOf(VISIONOS, IOS_PRODUCER, TV_SAMSUNG, ANDROID_VR, TVHTML5, IOS).associate { it.key to ClientVariant(it, false) } +
            listOf(TV_SAMSUNG, VISIONOS, WEB_REMIX).associate { it.key + "+auth" to ClientVariant(it, true) }

    fun variant(key: String): ClientVariant? = ALL[key]

    /** Все варианты для диагностики (с auth — только если вошли). */
    fun defaultVariants(loggedIn: Boolean): List<ClientVariant> =
        (MAIN + TAIL + (if (loggedIn) AUTH else emptyList())).mapNotNull { variant(it) }
}
