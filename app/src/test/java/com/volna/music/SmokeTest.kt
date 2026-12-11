package com.volna.music

import org.junit.Assert.assertEquals
import org.junit.Test

class SmokeTest {
    @Test
    fun applicationIdIsExpected() {
        assertEquals("com.volna.music", BuildConfig.APPLICATION_ID.removeSuffix(".debug"))
    }
}
