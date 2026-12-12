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
