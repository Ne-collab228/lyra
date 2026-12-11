package com.volna.music.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SapisidAuthTest {
    private val origin = "https://music.youtube.com"

    @Test fun hashMatchesReferenceSha1() {
        // sha1("1700000000 abcDEF123 https://music.youtube.com") посчитан независимо (python hashlib)
        assertEquals("bfccaef5129b08943d66fb78225ba3c95e9ab0cf", SapisidAuth.hash(1700000000, "abcDEF123", origin))
    }

    @Test fun authorizationUsesSapisidAndAddsVariants() {
        val c = mapOf("SAPISID" to "abcDEF123", "__Secure-1PAPISID" to "p1", "__Secure-3PAPISID" to "p3")
        assertEquals(
            "SAPISIDHASH 1700000000_bfccaef5129b08943d66fb78225ba3c95e9ab0cf " +
                "SAPISID1PHASH 1700000000_2925ad1b3a13edf42429c355dd2c3a5e6d37eda5 " +
                "SAPISID3PHASH 1700000000_b0b4c6f0b13f54bfa874a3b6552191b7573d1672",
            SapisidAuth.authorization(c, origin, 1700000000),
        )
    }

    @Test fun fallsBackTo3PWhenNoSapisid() {
        val a = SapisidAuth.authorization(mapOf("__Secure-3PAPISID" to "p3"), origin, 1700000000)!!
        assertTrue(a.startsWith("SAPISIDHASH 1700000000_b0b4c6f0b13f54bfa874a3b6552191b7573d1672"))
        assertTrue(a.contains("SAPISID3PHASH"))
        assertFalse(a.contains("SAPISID1PHASH"))
    }

    @Test fun noCookiesNoAuthorization() {
        assertNull(SapisidAuth.authorization(mapOf("SID" to "x"), origin, 1))
        assertFalse(SapisidAuth.hasSigningCookie(mapOf("SID" to "x")))
    }

    @Test fun originIsPartOfHash() {
        assertFalse(SapisidAuth.hash(1, "s", origin) == SapisidAuth.hash(1, "s", "https://www.youtube.com"))
    }

    @Test fun parseCookies() {
        val m = parseCookies("SID=a; SAPISID=b=c; empty=; =bad; LOGIN_INFO=x y")
        assertEquals("a", m["SID"])
        assertEquals("b=c", m["SAPISID"])
        assertEquals("", m["empty"])
        assertEquals("x y", m["LOGIN_INFO"])
        assertEquals(4, m.size)
    }
}
