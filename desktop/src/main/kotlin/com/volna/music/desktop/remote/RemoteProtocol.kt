package com.volna.music.desktop.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/* Связь с модом Minecraft (docs/remote-protocol.md): строки JSON, ошибки, разбор полей. */

internal const val PROTOCOL_VERSION = 1
internal const val MAX_CLIENT_LINE = 64 * 1024
internal const val MAX_SERVER_LINE = 1024 * 1024
private const val MAX_DEPTH = 16

/** Ошибка команды: [code] — из протокола, [text] — для игрока. Текстов исключений сюда не попадает. */
internal class RemoteError(val code: String, val text: String) : Exception(code)

internal fun badRequest(): Nothing = throw RemoteError("bad_request", "Неверная команда")
internal fun notFound(text: String = "Не найдено"): Nothing = throw RemoteError("not_found", text)
internal fun needLogin(): Nothing = throw RemoteError("login", "Войдите в аккаунт в Lyra")

/** Разбор строки клиента; null — это не объект JSON (или вложенность такая, что разбирать её опасно). */
internal fun parseObject(line: String): JsonObject? {
    if (tooDeep(line)) return null
    return try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null }
}

private fun tooDeep(s: String): Boolean {
    var depth = 0
    var quoted = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false }
        else if (c == '"') quoted = true
        else if (c == '{' || c == '[') { if (++depth > MAX_DEPTH) return true }
        else if (c == '}' || c == ']') depth--
        i++
    }
    return false
}

private fun JsonObject.primitive(name: String) = this[name] as? JsonPrimitive

internal fun JsonObject.string(name: String): String? = primitive(name)?.takeIf { it.isString }?.content
internal fun JsonObject.number(name: String): Double? = primitive(name)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
internal fun JsonObject.long(name: String): Long? = primitive(name)?.takeIf { !it.isString }?.let { it.longOrNull ?: number(name)?.toLong() }
internal fun JsonObject.int(name: String): Int? = long(name)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
internal fun JsonObject.boolean(name: String): Boolean? = primitive(name)?.takeIf { !it.isString }?.booleanOrNull

internal fun errorReply(id: JsonElement?, code: String, message: String): String = buildJsonObject {
    if (id != null) put("id", id)
    put("ok", false)
    put("error", code)
    put("message", message)
}.toString()

internal fun okReply(id: JsonElement?, body: JsonObject? = null): String = buildJsonObject {
    if (id != null) put("id", id)
    put("ok", true)
    body?.forEach { (k, v) -> put(k, v) }
}.toString()

/** Названия и подписи из сети: без многокилобайтных строк. */
internal fun String.clip(max: Int = 300): String = if (length <= max) this else take(max - 1) + "…"
