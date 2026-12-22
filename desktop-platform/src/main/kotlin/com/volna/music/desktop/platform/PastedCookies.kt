package com.volna.music.desktop.platform

/** Cookie, по которым Android-клиент подписывает запросы (SapisidAuth): достаточно любой из трёх. */
private val SIGNING = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

/**
 * Разбирает cookie, вставленные вручную: строка заголовка (`a=b; c=d`, с префиксом `Cookie:` или без),
 * по одной `имя=значение` в строке или экспорт cookies.txt (Netscape, поля через табуляцию).
 * Возвращает заголовок `имя=значение; ...` или null, если нет ключа подписи (SAPISID / __Secure-3PAPISID / __Secure-1PAPISID).
 */
fun parsePastedCookies(text: String): String? {
    val out = LinkedHashMap<String, String>()
    for (rawLine in text.lines()) {
        var line = rawLine.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#") && !line.startsWith("#HttpOnly_")) continue
        line = line.removePrefix("#HttpOnly_")
        if (line.startsWith("Cookie:", ignoreCase = true)) line = line.substring(7).trim()
        val tabs = line.split('\t')
        if (tabs.size >= 7) {
            // cookies.txt: domain, flag, path, secure, expiry, name, value; берём только youtube/google
            val domain = tabs[0].trim().lowercase()
            if (domain.endsWith("youtube.com") || domain.endsWith("google.com")) put(out, tabs[5], tabs.drop(6).joinToString("\t"))
            continue
        }
        for (part in line.split(';')) {
            val i = part.indexOf('=')
            if (i <= 0) continue
            put(out, part.substring(0, i), part.substring(i + 1))
        }
    }
    if (SIGNING.none { !out[it].isNullOrEmpty() }) return null
    return out.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

private fun put(out: MutableMap<String, String>, rawName: String, rawValue: String) {
    val name = rawName.trim()
    val value = rawValue.trim()
    // имя cookie — токен RFC 6265, значение без пробелов и управляющих символов: защита от мусора и подмены заголовка
    if (name.isEmpty() || !name.all { it.code in 0x21..0x7e && it !in "()<>@,;:\\\"/[]?={}" }) return
    if (value.any { it.code < 0x21 || it.code > 0x7e || it == ';' }) return
    out[name] = value
}
