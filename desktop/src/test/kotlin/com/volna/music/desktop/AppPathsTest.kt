package com.volna.music.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class AppPathsTest {
    @Test fun demoModeNeverSharesTheFolderWithRealData() {
        for ((os, lad, xdg) in listOf(Triple("Windows 11", "C:\\Users\\u\\AppData\\Local", null), Triple("Linux", null, "/home/u/.local/share"))) {
            val real = AppPaths.resolveBase(null, os, lad, xdg, "/home/u", demo = false)
            val demo = AppPaths.resolveBase(null, os, lad, xdg, "/home/u", demo = true)
            assertNotEquals(real, demo)
            assertEquals("Lyra", real.name); assertEquals("Lyra-demo", demo.name)
            assertEquals(real.parentFile, demo.parentFile)
        }
    }

    @Test fun explicitFolderWins() {
        assertEquals(File("/tmp/x"), AppPaths.resolveBase("/tmp/x", "Linux", null, null, "/h", demo = true))
    }
}
