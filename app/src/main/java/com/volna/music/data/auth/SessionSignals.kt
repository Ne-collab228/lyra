package com.volna.music.data.auth

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Признаки «сессия Google недействительна» и разбор Set-Cookie. Чистые функции (без Android). */
object SessionSignals {
    /** Ответ InnerTube говорит, что сервер считает нас гостем. Отсутствие признака выходом не считается. */
    fun isLoggedOut(response: JsonElement): Boolean = loggedOutSignal(response) != null

    /**
     * По какому признаку ответ — «гостевой» (для журнала), или null.
     * `loggedOut` бывает не везде: на запрос без входа music.youtube.com отвечает HTTP 200 без него,
     * а признаётся только в `serviceTrackingParams` (GFEEDBACK logged_in = "0").
     */
    fun loggedOutSignal(response: JsonElement): String? {
        val ctx = (response as? JsonObject)?.get("responseContext") as? JsonObject ?: return null
        val main = ctx["mainAppWebResponseContext"] as? JsonObject
        if ((main?.get("loggedOut") as? JsonPrimitive)?.booleanOrNull == true) return "loggedOut"
        return if (loggedInFlag(ctx) == "0") "logged_in=0" else null
    }

    /** Сервер прямо подтвердил вход (logged_in = "1"). */
    fun isLoggedIn(response: JsonElement): Boolean {
        val ctx = (response as? JsonObject)?.get("responseContext") as? JsonObject ?: return false
        return loggedInFlag(ctx) == "1" && loggedOutSignal(response) == null
    }

    private fun loggedInFlag(responseContext: JsonObject): String? {
        for (service in responseContext["serviceTrackingParams"] as? JsonArray ?: return null) {
            val o = service as? JsonObject ?: continue
            if ((o["service"] as? JsonPrimitive)?.contentOrNull != "GFEEDBACK") continue
            for (param in o["params"] as? JsonArray ?: continue) {
                val p = param as? JsonObject ?: continue
                if ((p["key"] as? JsonPrimitive)?.contentOrNull == "logged_in") return (p["value"] as? JsonPrimitive)?.contentOrNull
            }
        }
        return null
    }

    /**
     * 401 на авторизованном запросе или 403 с ответом API (JSON). 403 с HTML-страницей («Sorry…») —
     * ограничение по IP или бот-проверка: вход из-за него не сбрасывается.
     */
    fun isAuthFailure(httpCode: Int, body: String = ""): Boolean =
        httpCode == 401 || (httpCode == 403 && !body.trimStart().startsWith("<") && !body.contains("<html", ignoreCase = true))

    /** Имена cookie из Set-Cookie с тем, что изменилось, и сроком действия. Значения сюда не попадают. */
    fun describeSetCookies(existing: String, setCookies: List<String>, nowMs: Long): Map<String, String> {
        val before = parseCookies(existing)
        val out = LinkedHashMap<String, String>()
        for (header in setCookies) {
            val parts = header.split(';')
            val nv = parts.first()
            val i = nv.indexOf('=')
            if (i <= 0) continue
            val name = safeName(nv.substring(0, i))
            val value = nv.substring(i + 1).trim()
            val attrs = parts.drop(1).associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }
            val maxAge = attrs["max-age"]?.toLongOrNull()
            val term = when {
                maxAge != null -> "до " + utcDate(nowMs + maxAge.coerceIn(0, MAX_AGE_LIMIT_S) * 1000)
                !attrs["expires"].isNullOrEmpty() -> "до " + (cookieDate(attrs.getValue("expires")) ?: "?")
                else -> "сессионная"
            }
            val change = when {
                value.isEmpty() || (maxAge != null && maxAge <= 0) -> "удаление, не применяется"
                before[nv.substring(0, i).trim()] == null -> "новая"
                before[nv.substring(0, i).trim()] != value -> "изменена"
                else -> "без изменений"
            }
            out[name] = "$change, $term"
        }
        return out
    }

    /** Имя cookie для журнала: только допустимые символы и не длиннее 40. */
    fun safeName(name: String): String = name.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(39)

    private fun utcDate(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm'Z'", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))

    private fun cookieDate(text: String): String? =
        Regex("""\d{1,2}[ -][A-Za-z]{3}[ -]\d{2,4}""").find(text)?.value

    private const val MAX_AGE_LIMIT_S = 60L * 60 * 24 * 3650

    /**
     * Накладывает Set-Cookie на cookie-строку сессии ("a=b; c=d"). Обновляются и добавляются только
     * непустые значения (ротация __Secure-*PSIDTS и т. п.); удаления (пустое значение, Max-Age<=0) игнорируются,
     * чтобы случайный «expire» не разлогинил. Возвращает новую строку или null, если ничего не изменилось.
     */
    fun mergeSetCookies(existing: String, setCookies: List<String>): String? {
        val map = LinkedHashMap(parseCookies(existing))
        var changed = false
        for (header in setCookies) {
            val parts = header.split(';')
            val nv = parts.firstOrNull() ?: continue
            val i = nv.indexOf('=')
            if (i <= 0) continue
            val name = nv.substring(0, i).trim()
            val value = nv.substring(i + 1).trim()
            if (name.isEmpty() || value.isEmpty()) continue
            val expired = parts.drop(1).any { a ->
                val k = a.substringBefore('=').trim().lowercase()
                k == "max-age" && (a.substringAfter('=', "").trim().toLongOrNull() ?: 1L) <= 0L
            }
            if (expired) continue
            if (map[name] != value) {
                map[name] = value
                changed = true
            }
        }
        return if (changed) map.entries.joinToString("; ") { "${it.key}=${it.value}" } else null
    }
}
