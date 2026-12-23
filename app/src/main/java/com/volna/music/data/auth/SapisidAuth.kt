package com.volna.music.data.auth

import java.security.MessageDigest

/** Cookie-строка браузера ("a=b; c=d") → карта. Последнее значение побеждает. */
fun parseCookies(header: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (part in header.split(';')) {
        val i = part.indexOf('=')
        if (i <= 0) continue
        val k = part.substring(0, i).trim()
        if (k.isNotEmpty()) out[k] = part.substring(i + 1).trim()
    }
    return out
}

/** Заголовок Authorization для InnerTube из cookie Google (алгоритм браузера, как в ytmusicapi/InnerTubeX). */
object SapisidAuth {
    const val SAPISID = "SAPISID"
    const val SAPISID_1P = "__Secure-1PAPISID"
    const val SAPISID_3P = "__Secure-3PAPISID"

    fun sha1Hex(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** sha1_hex("$ts $sapisid $origin") */
    fun hash(tsSec: Long, sapisid: String, origin: String): String = sha1Hex("$tsSec $sapisid $origin")

    /** Есть ли в cookie хоть один ключ, по которому можно подписывать запросы. */
    fun hasSigningCookie(cookies: Map<String, String>): Boolean =
        !cookies[SAPISID].isNullOrEmpty() || !cookies[SAPISID_3P].isNullOrEmpty() || !cookies[SAPISID_1P].isNullOrEmpty()

    /** Ключ подписи (постоянен в пределах одного входа Google); null — его нет. */
    fun signingValue(cookies: Map<String, String>): String? =
        cookies[SAPISID]?.takeIf { it.isNotEmpty() } ?: cookies[SAPISID_3P]?.takeIf { it.isNotEmpty() } ?: cookies[SAPISID_1P]?.takeIf { it.isNotEmpty() }

    /**
     * `SAPISIDHASH ts_h [SAPISID1PHASH ts_h1] [SAPISID3PHASH ts_h3]`.
     * SAPISIDHASH берётся из SAPISID, иначе из __Secure-3PAPISID, иначе из __Secure-1PAPISID.
     * Варианты 1P/3P добавляются, если есть соответствующие cookie (так шлёт браузер). null — подписывать нечем.
     */
    fun authorization(cookies: Map<String, String>, origin: String, nowSec: Long): String? {
        val p1 = cookies[SAPISID_1P]?.takeIf { it.isNotEmpty() }
        val p3 = cookies[SAPISID_3P]?.takeIf { it.isNotEmpty() }
        val main = cookies[SAPISID]?.takeIf { it.isNotEmpty() } ?: p3 ?: p1 ?: return null
        val parts = mutableListOf("SAPISIDHASH ${nowSec}_${hash(nowSec, main, origin)}")
        if (p1 != null) parts += "SAPISID1PHASH ${nowSec}_${hash(nowSec, p1, origin)}"
        if (p3 != null) parts += "SAPISID3PHASH ${nowSec}_${hash(nowSec, p3, origin)}"
        return parts.joinToString(" ")
    }
}
