package com.volna.music.desktop

import com.volna.music.desktop.RenderMode.ProbeOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RenderModeTest {
    @Test fun packagedAppProbesThroughItsOwnExe() {
        val dir = Files.createTempDirectory("lyra-exe").toFile()
        val exe = File(dir, "Lyra.exe").apply { writeText("") }
        try {
            val expected = listOf(exe.path, "--render-probe")
            assertEquals(expected, RenderMode.probeCommand(exe.path, null, "no-such-java", "cp", listOf("-Dx=1")))
            // свойство исказилось или пустое: берётся путь самого процесса
            assertEquals(expected, RenderMode.probeCommand(exe.path + "?", exe.path, "no-such-java", "cp", emptyList()))
            assertEquals(expected, RenderMode.probeCommand(null, exe.path, "no-such-java", "cp", emptyList()))
            assertNull(RenderMode.probeCommand(exe.path + ".missing", null, "no-such-java", "cp", emptyList()))
        } finally { dir.deleteRecursively() }
    }

    @Test fun unpackagedRunUsesJavaFromJavaHome() {
        val home = System.getProperty("java.home")
        val cmd = RenderMode.probeCommand(null, File(home, "bin/java.exe").path, home, "cp", listOf("-Dx=1"))!!
        assertTrue(File(cmd.first()).name.startsWith("java"))
        assertEquals(listOf("-cp", "cp", "-Dx=1", "com.volna.music.desktop.RenderProbe"), cmd.takeLast(4))
        assertNull(RenderMode.probeCommand(null, null, "no-such-java", "cp", emptyList()))
    }

    @Test fun failedProbeOfOldVersionIsForgotten() = withDir { dir ->
        val file = dir.resolve("render.probe")
        Files.writeString(file, "0.1.1|AMD Radeon(TM) Graphics\nfail")
        assertFalse(RenderMode.safeMode(dir, "0.1.2"))
        assertNull(RenderMode.cachedProbe(file, "0.1.2|AMD Radeon(TM) Graphics"))
        Files.writeString(file, "0.1.2|AMD Radeon(TM) Graphics\nfail")
        assertTrue(RenderMode.safeMode(dir, "0.1.2"))
        assertEquals(false, RenderMode.cachedProbe(file, "0.1.2|AMD Radeon(TM) Graphics"))
    }

    @Test fun resetKeepsSuccessfulProbeAndDropsFailedOne() = withDir { dir ->
        val probe = dir.resolve("render.probe")
        val safe = dir.resolve("render.safe")
        Files.writeString(safe, "0.1.2")
        Files.writeString(probe, "0.1.2|gpu\nok")
        RenderMode.resetSafeMode(dir)
        assertFalse(Files.exists(safe))
        assertEquals(true, RenderMode.cachedProbe(probe, "0.1.2|gpu"))
        Files.writeString(probe, "0.1.2|gpu\nfail")
        RenderMode.resetSafeMode(dir)
        assertFalse(Files.exists(probe))
    }

    @Test fun oneRealAdapterIsEnoughUnlessRemoteDesktop() {
        assertTrue(RenderMode.gpuLooksReal("AMD Radeon(TM) Graphics"))
        assertTrue(RenderMode.gpuLooksReal("Parsec Virtual Display Adapter+NVIDIA GeForce RTX 3060"))
        assertFalse(RenderMode.gpuLooksReal("Microsoft Basic Display Adapter"))
        assertFalse(RenderMode.gpuLooksReal("Microsoft Hyper-V Video+Microsoft Remote Display Adapter"))
        assertFalse(RenderMode.gpuLooksReal("AMD Radeon(TM) Graphics+RDP"))
        assertFalse(RenderMode.gpuLooksReal("unknown"))
    }

    @Test fun vsyncIsOffUnlessAskedOtherwise() {
        val before = System.getProperty("skiko.vsync.enabled")
        try {
            System.clearProperty("skiko.vsync.enabled")
            RenderMode.configureRendering()
            assertEquals("false", System.getProperty("skiko.vsync.enabled"))
            System.setProperty("skiko.vsync.enabled", "true")
            RenderMode.configureRendering()
            assertEquals("true", System.getProperty("skiko.vsync.enabled"))
        } finally {
            if (before == null) System.clearProperty("skiko.vsync.enabled") else System.setProperty("skiko.vsync.enabled", before)
        }
    }

    private fun withDir(test: (java.nio.file.Path) -> Unit) {
        val dir = Files.createTempDirectory("lyra-render")
        try { test(dir) } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun onlyStartedProbeCanDisableEffects() {
        assertEquals(ProbeOutcome.OK, RenderMode.probeOutcome(started = true, finished = true, exitCode = 0))
        assertEquals(ProbeOutcome.FAILED, RenderMode.probeOutcome(started = true, finished = true, exitCode = 2))
        assertEquals(ProbeOutcome.FAILED, RenderMode.probeOutcome(started = true, finished = false, exitCode = -1))
        assertEquals(ProbeOutcome.NOT_STARTED, RenderMode.probeOutcome(started = false, finished = true, exitCode = 1))
        assertEquals(ProbeOutcome.NOT_STARTED, RenderMode.probeOutcome(started = false, finished = false, exitCode = -1))
        assertEquals(ProbeOutcome.INTERRUPTED, RenderMode.probeOutcome(started = true, finished = true, exitCode = RenderProbe.EXIT_INTERRUPTED))
    }
}
