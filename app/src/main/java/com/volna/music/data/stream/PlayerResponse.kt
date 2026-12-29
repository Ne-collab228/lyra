package com.volna.music.data.stream

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Один формат из streamingData ответа /player (или из NewPipeExtractor). */
data class PlayerFormat(
    val itag: Int,
    val mimeType: String,
    /** Прямой URL; null — формат с signatureCipher или без ссылки. */
    val url: String?,
    val hasCipher: Boolean = false,
    /** Сырой signatureCipher ("s=…&sp=sig&url=…") — расшифровывается через [JsPlayer]. */
    val cipher: String? = null,
    val bitrate: Int = 0,
    val averageBitrate: Int? = null,
    val contentLength: Long? = null,
    val durationMs: Long? = null,
    val audioQuality: String? = null,
    /** Муксированный формат (audio+video, из streamingData.formats), например itag 18. */
    val muxed: Boolean = false,
    /** Версия «выравнивание громкости» (xtags drc=1) — для музыки не нужна. */
    val isDrc: Boolean = false,
    /** false — дубляж/альтернативная звуковая дорожка. */
    val isDefaultTrack: Boolean = true,
    val loudnessDb: Float? = null,
    /** Размер кадра и частота кадров видеодорожки (0 — это звук или неизвестно). */
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
) {
    val isAudio: Boolean get() = mimeType.startsWith("audio/")
    /** Есть прямой URL или шифр, который можно расшифровать. */
    val isUsable: Boolean get() = url != null || cipher != null
    val effectiveBitrate: Int get() = averageBitrate ?: bitrate
}

data class ParsedPlayer(
    val status: String,
    val reason: String?,
    val formats: List<PlayerFormat>,
    val expiresInSeconds: Long?,
    val durationMs: Long?,
    val loudnessDb: Float?,
    val videostatsPlaybackUrl: String?,
    val videostatsWatchtimeUrl: String?,
    val hasSabr: Boolean,
    val hasHls: Boolean,
    val title: String?,
    /** Возрастное ограничение (признак без перевода, в отличие от текста причины). */
    val ageGate: Boolean = false,
) {
    val isOk: Boolean get() = status == "OK"
    val directAudio: List<PlayerFormat> get() = formats.filter { it.isAudio && it.url != null }
    val cipherAudioCount: Int get() = formats.count { it.isAudio && it.hasCipher }
}

object PlayerResponseParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): ParsedPlayer = parse(json.parseToJsonElement(text) as JsonObject)

    fun parse(root: JsonObject): ParsedPlayer {
        val ps = root["playabilityStatus"] as? JsonObject
        val status = ps.str("status") ?: "UNKNOWN"
        val reason = ps.str("reason") ?: ((ps?.get("errorScreen") as? JsonObject)?.let { findFirstText(it) })
        val sd = root["streamingData"] as? JsonObject
        val formats = buildList {
            (sd?.get("adaptiveFormats") as? JsonArray)?.forEach { parseFormat(it, muxed = false)?.let(::add) }
            (sd?.get("formats") as? JsonArray)?.forEach { parseFormat(it, muxed = true)?.let(::add) }
        }
        val tracking = root["playbackTracking"] as? JsonObject
        val vd = root["videoDetails"] as? JsonObject
        val audioCfg = ((root["playerConfig"] as? JsonObject)?.get("audioConfig") as? JsonObject)
        return ParsedPlayer(
            status = status,
            reason = reason,
            formats = formats,
            expiresInSeconds = sd.str("expiresInSeconds")?.toLongOrNull(),
            durationMs = vd.str("lengthSeconds")?.toLongOrNull()?.times(1000),
            loudnessDb = (audioCfg?.get("loudnessDb") as? JsonPrimitive)?.doubleOrNull?.toFloat(),
            videostatsPlaybackUrl = ((tracking?.get("videostatsPlaybackUrl") as? JsonObject).str("baseUrl")),
            videostatsWatchtimeUrl = ((tracking?.get("videostatsWatchtimeUrl") as? JsonObject).str("baseUrl")),
            hasSabr = !sd.str("serverAbrStreamingUrl").isNullOrEmpty(),
            hasHls = !sd.str("hlsManifestUrl").isNullOrEmpty(),
            title = vd.str("title"),
            ageGate = ps?.get("desktopLegacyAgeGateReason") != null,
        )
    }

    private fun parseFormat(e: JsonElement, muxed: Boolean): PlayerFormat? {
        val o = e as? JsonObject ?: return null
        val itag = (o["itag"] as? JsonPrimitive)?.longOrNull?.toInt() ?: return null
        val mime = o.str("mimeType") ?: return null
        val url = o.str("url")
        val track = o["audioTrack"] as? JsonObject
        val isDefault = (track?.get("audioIsDefault") as? JsonPrimitive)?.contentOrNull?.let { it == "true" } ?: true
        return PlayerFormat(
            itag = itag,
            mimeType = mime,
            url = url,
            hasCipher = url == null && (o["signatureCipher"] != null || o["cipher"] != null),
            cipher = if (url == null) (o.str("signatureCipher") ?: o.str("cipher")) else null,
            bitrate = (o["bitrate"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0,
            averageBitrate = (o["averageBitrate"] as? JsonPrimitive)?.longOrNull?.toInt(),
            contentLength = o.str("contentLength")?.toLongOrNull(),
            durationMs = o.str("approxDurationMs")?.toLongOrNull(),
            audioQuality = o.str("audioQuality"),
            muxed = muxed,
            isDrc = (url?.contains("xtags=drc") == true) || (url?.contains("drc%3D1") == true),
            isDefaultTrack = isDefault,
            loudnessDb = (o["loudnessDb"] as? JsonPrimitive)?.doubleOrNull?.toFloat(),
            width = (o["width"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0,
            height = (o["height"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0,
            fps = (o["fps"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0,
        )
    }

    private fun findFirstText(e: JsonElement): String? = when (e) {
        is JsonObject -> (e["simpleText"] as? JsonPrimitive)?.contentOrNull
            ?: (e["runs"] as? JsonArray)?.joinToString("") { (it as? JsonObject).str("text") ?: "" }?.ifBlank { null }
            ?: e.values.firstNotNullOfOrNull { findFirstText(it) }
        is JsonArray -> e.firstNotNullOfOrNull { findFirstText(it) }
        else -> null
    }

    private fun JsonObject?.str(k: String): String? = (this?.get(k) as? JsonPrimitive)?.contentOrNull
}
