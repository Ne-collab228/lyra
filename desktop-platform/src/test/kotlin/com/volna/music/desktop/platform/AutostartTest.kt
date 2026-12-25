package com.volna.music.desktop.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Только на подделке реестра: настоящий не читается и не меняется. */
class AutostartTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeRegistry : UserRegistry {
        val strings = HashMap<String, String>()
        val bytes = HashMap<String, ByteArray>()
        var writes = 0
        override fun readString(key: String, name: String) = strings["$key|$name"]
        override fun readBytes(key: String, name: String) = bytes["$key|$name"]
        override fun writeString(key: String, name: String, value: String) { writes++; strings["$key|$name"] = value }
        override fun delete(key: String, name: String) { writes++; strings.remove("$key|$name") }
    }

    private val run = "${Autostart.RUN_KEY}|Lyra"
    private val approved = "${Autostart.APPROVED_KEY}|Lyra"
    private val registry = FakeRegistry()
    private val exe = "C:\\Мои программы\\Lyra\\Lyra.exe"

    @Test
    fun offUntilSwitchedOnThenQuotedPathWithTrayKey() {
        val a = Autostart(registry, exe)
        assertFalse(a.isEnabled())
        a.repair() // включения не было: при запуске ничего не пишется
        assertEquals(0, registry.writes)
        assertTrue(a.set(true))
        assertEquals("\"$exe\" --tray", registry.strings[run])
        assertTrue(a.isEnabled())
        assertTrue(a.set(false))
        assertNull(registry.strings[run])
        assertFalse(a.isEnabled())
    }

    @Test
    fun taskManagerDecisionIsOnlyRead() {
        val a = Autostart(registry, exe)
        a.set(true)
        assertFalse(a.disabledByWindows())
        registry.bytes[approved] = byteArrayOf(2, 0, 0, 0)
        assertFalse(a.disabledByWindows())
        val off = byteArrayOf(3, 0, 0, 0)
        registry.bytes[approved] = off
        assertTrue(a.disabledByWindows())
        a.set(false)
        a.set(true)
        a.repair()
        assertTrue(registry.bytes[approved]!!.contentEquals(off))
        assertTrue(a.disabledByWindows())
    }

    @Test
    fun repairRewritesOnlyDeadPath() {
        val real = tmp.newFile("Lyra.exe").path
        val other = tmp.newFolder("new").resolve("Lyra.exe").apply { createNewFile() }.path
        registry.strings[run] = Autostart.command(real)
        Autostart(registry, other).repair()
        assertEquals(Autostart.command(real), registry.strings[run]) // прежняя копия на месте — не наше дело
        registry.strings[run] = Autostart.command("C:\\нет такой папки\\Lyra.exe")
        Autostart(registry, other).repair()
        assertEquals(Autostart.command(other), registry.strings[run])
    }

    @Test
    fun secondTrayStartDoesNotPopUpTheRunningCopy() {
        val dir = tmp.newFolder().toPath()
        val first = acquireSingleInstance(dir)
        val activated = java.util.concurrent.LinkedBlockingQueue<Unit>()
        first.onActivate { activated.add(Unit) }
        try {
            acquireSingleInstance(dir, activateRunning = false).use { assertFalse(it.isPrimary) }
            assertNull(activated.poll(1, java.util.concurrent.TimeUnit.SECONDS))
            acquireSingleInstance(dir).use { assertFalse(it.isPrimary) } // обычный щелчок по ярлыку окно поднимает
            assertEquals(Unit, activated.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        } finally { first.close() }
    }

    @Test
    fun withoutPackagedProgramRegistryIsNotTouched() {
        registry.strings[run] = "чужое"
        val a = Autostart(registry, null)
        assertFalse(a.supported)
        assertFalse(a.isEnabled())
        assertFalse(a.set(true))
        assertFalse(a.set(false))
        a.repair()
        assertEquals("чужое", registry.strings[run])
        assertEquals(0, registry.writes)
    }
}
