package com.volna.music.desktop.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.ptr.IntByReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TitleBarTest {
    @Test fun colorRefSwapsRedAndBlueAndDropsAlpha() {
        assertEquals(0x00332211, colorRef(0xFF112233.toInt()))
        assertEquals(0x00FBF8F7, colorRef(0xFFF7F8FB.toInt()))
        assertEquals(0, colorRef(0xFF000000.toInt()))
    }

    @Test fun frameIsRefreshedOnlyBeforeWindows11() {
        assertTrue(needsFrameRefresh(19041))
        assertTrue(needsFrameRefresh(19045))
        assertTrue(!needsFrameRefresh(22000))
        assertTrue(!needsFrameRefresh(26300))
        assertTrue(!needsFrameRefresh(0))
    }

    @Test fun windowsBuildIsRead() {
        assumeTrue(isWindows())
        assertTrue("сборка $windowsBuild", windowsBuild >= 10240)
    }

    /** Вне Windows окно не трогается: атрибут настоящего окна остаётся прежним. Проверить это можно только на Windows. */
    @Test fun doesNothingOutsideWindows() = withWindow { frame, hwnd ->
        assumeTrue("сборка Windows не знает атрибут 20", applyTitleBar(hwnd, true, 0))
        val os = System.getProperty("os.name")
        System.setProperty("os.name", "Linux")
        try { setTitleBarTheme(frame, false, 0xFFFFFFFF.toInt()) } finally { System.setProperty("os.name", os) }
        assertEquals(1, darkMode(hwnd))
    }

    /** Не созданное окно: ошибка JNA проглатывается. */
    @Test fun windowWithoutPeerIsIgnored() {
        assumeTrue(!java.awt.GraphicsEnvironment.isHeadless())
        setTitleBarTheme(java.awt.Frame(), true, 0)
    }

    /** Только Windows: тёмный режим читается обратно через DwmGetWindowAttribute. */
    @Test fun windowsDarkModeIsAppliedToRealWindow() = withWindow { frame, hwnd ->
        assumeTrue("сборка Windows не знает атрибут 20", applyTitleBar(hwnd, true, 0xFF000000.toInt()))
        assertEquals(1, darkMode(hwnd))
        assertTrue(applyTitleBar(hwnd, false, 0xFFF7F8FB.toInt()))
        assertEquals(0, darkMode(hwnd))
        setTitleBarTheme(frame, true, 0xFF0A0A0C.toInt())
        assertEquals(1, darkMode(hwnd))
    }

    private fun darkMode(hwnd: WinDef.HWND): Int {
        val v = IntByReference(-1)
        assertEquals(0, DwmApi.INSTANCE.DwmGetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, v, 4))
        return v.value
    }

    private fun withWindow(test: (java.awt.Frame, WinDef.HWND) -> Unit) {
        assumeTrue(isWindows())
        var frame: javax.swing.JFrame? = null
        javax.swing.SwingUtilities.invokeAndWait { frame = javax.swing.JFrame("Lyra title bar test").apply { setSize(300, 200); addNotify() } }
        try { test(frame!!, WinDef.HWND(Native.getWindowPointer(frame))) }
        finally { javax.swing.SwingUtilities.invokeAndWait { frame?.dispose() } }
    }
}
