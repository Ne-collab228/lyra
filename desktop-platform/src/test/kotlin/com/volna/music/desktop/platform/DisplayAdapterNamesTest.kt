package com.volna.music.desktop.platform

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class DisplayAdapterNamesTest {
    /** Названия входят в ключ сохранённой пробы графики: они должны совпадать с тем, что раньше давал `reg query`. */
    @Test
    fun sameNamesAsRegQuery() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val expected = (0..3).mapNotNull { i ->
            val p = ProcessBuilder("reg", "query", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}\\000$i", "/v", "DriverDesc")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            Regex("DriverDesc\\s+REG_SZ\\s+(.+)").find(out)?.groupValues?.get(1)?.trim()
        }
        assertEquals(expected, displayAdapterNames())
    }
}
