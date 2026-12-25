package com.volna.music.desktop.log

/** Вырезает из строк журнала всё, что нельзя хранить: cookie, токены авторизации, адреса потоков и вообще любые URL. */
object LogRedactor {
    private val url = Regex("""https?://[^\s"'<>)\]}]+""", RegexOption.IGNORE_CASE)
    private val authHeader = Regex("""(?i)\b(authorization|cookie|set-cookie|x-goog-[a-z-]+|proxy-authorization)\s*[:=]\s*[^\r\n]*""")
    private val scheme = Regex("""(?i)\b(SAPISIDHASH|SAPISID1PHASH|SAPISID3PHASH|Bearer)\s+[A-Za-z0-9_\-./+=]+""")
    private val cookiePair = Regex(
        """(?i)\b((?:__Secure-)?(?:[13]P_?)?(?:SAPISID|APISID|SID|HSID|SSID|SIDCC|SIDTS|PSID|PSIDCC|PSIDTS|PAPISID|LOGIN_INFO|VISITOR_INFO1_LIVE|VISITOR_PRIVACY_METADATA|YSC|DEVICE_INFO)|access_token|refresh_token|id_token|api_?key|key|sig|signature|lsig|token|visitorData|po_token|pot)\s*=\s*[^;\s&,"']+""",
    )
    private val longToken = Regex("""[A-Za-z0-9_\-]{40,}={0,2}""")

    fun redact(text: String): String {
        var s = text
        s = authHeader.replace(s) { it.value.substringBefore(':').substringBefore('=') + ": <скрыто>" }
        s = url.replace(s, "<url>")
        s = scheme.replace(s) { it.groupValues[1] + " <скрыто>" }
        s = cookiePair.replace(s) { it.groupValues[1] + "=<скрыто>" }
        s = longToken.replace(s, "<скрыто>")
        return s
    }
}
