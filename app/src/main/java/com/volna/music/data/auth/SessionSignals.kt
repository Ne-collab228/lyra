package com.volna.music.data.auth

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Признаки «сессия Google недействительна» и разбор Set-Cookie. Чистые функции (без Android). */
object SessionSignals {
    /** `responseContext.mainAppWebResponseContext.loggedOut == true` в ответе InnerTube. */
    fun isLoggedOut(response: JsonElement): Boolean {
        val ctx = (response as? JsonObject)?.get("responseContext") as? JsonObject ?: return false
        val main = ctx["mainAppWebResponseContext"] as? JsonObject ?: return false
        return (main["loggedOut"] as? JsonPrimitive)?.booleanOrNull == true
    }

    /** 401/403 на авторизованном запросе. */
    fun isAuthFailure(httpCode: Int): Boolean = httpCode == 401 || httpCode == 403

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
