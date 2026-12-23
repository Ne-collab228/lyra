package com.volna.music.desktop.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogRedactorTest {
    private fun noLeak(input: String, secret: String) =
        assertFalse("«$secret» остался в: ${LogRedactor.redact(input)}", LogRedactor.redact(input).contains(secret))

    @Test fun urlsRemoved() {
        noLeak("поток https://rr1.googlevideo.com/videoplayback?expire=1&sig=ABCDEF ошибка", "googlevideo")
    }

    @Test fun cookieHeaderRemoved() {
        noLeak("Cookie: SAPISID=abc123/xyz; __Secure-3PSID=g.a000secretvalue", "secretvalue")
        noLeak("запрос cookie=SID=topsecret; HSID=other", "topsecret")
    }

    @Test fun authorizationRemoved() {
        noLeak("Authorization: SAPISIDHASH 1700000000_abcdef0123456789abcdef", "abcdef0123456789")
        noLeak("заголовок Bearer ya29.A0AfH6SMBxxxxxxxxxxxx", "ya29")
    }

    @Test fun cookiePairsInText() {
        noLeak("ключ __Secure-1PSIDTS=sidts-CjIB123 сохранён", "sidts-CjIB123")
        noLeak("access_token=tokenvalue123", "tokenvalue123")
    }

    @Test fun longTokensRemoved() {
        noLeak("visitor CgtBQkNERUZHSElKS0xNTk9QUVJTVFVWV1hZWjAxMjM0NTY3", "CgtBQkNERUZH")
    }

    @Test fun cookieDiagnosticsSurvive() {
        val line = "вход: куки браузера: __Secure-1PSIDTS (youtube.com, до 2027-01-01 00:00Z, передаётся); SAPISID (youtube.com, сессионная)"
        assertEquals(line, LogRedactor.redact(line))
        val changed = "куки от сервера: __Secure-3PSIDCC (изменена, до 2027-01-01 00:00Z); вход недействителен, признак: logged_in=0"
        assertEquals(changed, LogRedactor.redact(changed))
    }

    @Test fun plainTextKept() {
        assertEquals("Запуск, версия 0.1.0, трек Faded", LogRedactor.redact("Запуск, версия 0.1.0, трек Faded"))
    }
}
