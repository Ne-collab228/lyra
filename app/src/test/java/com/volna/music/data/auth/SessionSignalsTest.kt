package com.volna.music.data.auth

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSignalsTest {
    private fun j(s: String) = Json.parseToJsonElement(s)

    @Test fun detectsLoggedOut() {
        assertTrue(SessionSignals.isLoggedOut(j("""{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}}}""")))
        assertFalse(SessionSignals.isLoggedOut(j("""{"responseContext":{"mainAppWebResponseContext":{"loggedOut":false}}}""")))
        assertFalse(SessionSignals.isLoggedOut(j("""{"responseContext":{}}""")))
        assertFalse(SessionSignals.isLoggedOut(j("""[1,2]""")))
    }

    /** Так выглядят настоящие ответы на запрос без входа (сокращены): HTTP 200, `loggedOut` нет. */
    private val anonymousBrowse = """{"responseContext":{"visitorData":"x","serviceTrackingParams":[
        {"service":"GFEEDBACK","params":[{"key":"browse_id","value":"VLLM"},{"key":"logged_in","value":"0"}]},
        {"service":"CSI","params":[{"key":"c","value":"WEB_REMIX"},{"key":"yt_li","value":"0"}]}]},
        "contents":{"messageRenderer":{"button":{"buttonRenderer":{"navigationEndpoint":{"signInEndpoint":{"hack":true}}}}}}}"""

    @Test fun detectsGuestAnswerByLoggedInFlag() {
        assertEquals("logged_in=0", SessionSignals.loggedOutSignal(j(anonymousBrowse)))
        assertFalse(SessionSignals.isLoggedIn(j(anonymousBrowse)))
        val signedIn = j(anonymousBrowse.replace("\"logged_in\",\"value\":\"0\"", "\"logged_in\",\"value\":\"1\""))
        assertNull(SessionSignals.loggedOutSignal(signedIn))
        assertTrue(SessionSignals.isLoggedIn(signedIn))
    }

    @Test fun absentFlagIsNotLogout() {
        val csiOnly = j("""{"responseContext":{"serviceTrackingParams":[{"service":"CSI","params":[{"key":"yt_li","value":"0"}]}]}}""")
        assertFalse(SessionSignals.isLoggedOut(csiOnly))
        assertFalse(SessionSignals.isLoggedIn(csiOnly))
        assertFalse(SessionSignals.isLoggedOut(j("""{"responseContext":{"serviceTrackingParams":"мусор"}}""")))
    }

    @Test fun htmlBlockPageIsNotAuthFailure() {
        assertFalse(SessionSignals.isAuthFailure(403, "<!DOCTYPE html><html><title>Sorry...</title></html>"))
        assertTrue(SessionSignals.isAuthFailure(403, """{"error":{"code":403,"status":"PERMISSION_DENIED"}}"""))
    }

    @Test fun setCookieDescriptionHasNamesAndTermsButNoValues() {
        val d = SessionSignals.describeSetCookies(
            "SAPISID=oldsecret; SIDCC=same",
            listOf(
                "SAPISID=newsecret; Expires=Wed, 12-May-2027 10:00:00 GMT; Path=/",
                "SIDCC=same; Max-Age=3600",
                "YSC=sessionsecret; Path=/; HttpOnly",
                "OLD=; Max-Age=0",
            ),
            nowMs = 0,
        )
        assertEquals("изменена, до 12-May-2027", d["SAPISID"])
        assertEquals("без изменений, до 1970-01-01 01:00Z", d["SIDCC"])
        assertEquals("новая, сессионная", d["YSC"])
        assertTrue(d.getValue("OLD").startsWith("удаление"))
        assertFalse(d.toString().contains("secret"))
    }

    @Test fun authFailureCodes() {
        assertTrue(SessionSignals.isAuthFailure(401))
        assertTrue(SessionSignals.isAuthFailure(403))
        assertFalse(SessionSignals.isAuthFailure(404))
        assertFalse(SessionSignals.isAuthFailure(429))
    }

    @Test fun mergesRotatedCookies() {
        val merged = SessionSignals.mergeSetCookies(
            "SAPISID=a; __Secure-1PSIDTS=old",
            listOf("__Secure-1PSIDTS=new; Path=/; Secure; HttpOnly", "NEW=1; Max-Age=100"),
        )
        assertEquals(mapOf("SAPISID" to "a", "__Secure-1PSIDTS" to "new", "NEW" to "1"), parseCookies(merged!!))
    }

    @Test fun ignoresDeletionsAndNoChange() {
        assertNull(SessionSignals.mergeSetCookies("SAPISID=a", listOf("SAPISID=; Max-Age=0", "SAPISID=zzz; Max-Age=0", "SAPISID=a; Path=/")))
        assertNull(SessionSignals.mergeSetCookies("SAPISID=a", emptyList()))
    }
}
