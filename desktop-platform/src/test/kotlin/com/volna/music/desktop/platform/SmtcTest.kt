package com.volna.music.desktop.platform

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

private fun track(title: String, artist: String = "Исполнитель", album: String? = null, cover: String? = null) =
    NowPlaying(title, artist, album, cover, true, 0, 1000, true, true)

private fun waitFor(what: String, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + 5_000
    while (!condition()) {
        assertTrue("не дождались: $what", System.currentTimeMillis() < end)
        Thread.sleep(10)
    }
}

private class FakePanel(var broken: Boolean = false) : SmtcPanel {
    val shown = CopyOnWriteArrayList<Pair<NowPlaying, ByteArray?>>()
    @Volatile var cleared = false
    @Volatile var closed = false
    override fun show(now: NowPlaying, cover: ByteArray?) { check(!broken) { "сломано" }; shown += now to cover; cleared = false }
    override fun status(playing: Boolean) {}
    override fun clear() { cleared = true }
    override fun close() { closed = true }
}

class SmtcTest {
    private val logs = CopyOnWriteArrayList<String>()
    private val panels = CopyOnWriteArrayList<FakePanel>()

    private fun smtc(cover: (String) -> ByteArray? = { null }, broken: (Int) -> Boolean = { false }) =
        WinRtSmtc({ logs += it }, loadCover = cover, retryDelaysMs = listOf(20, 40), windowWaitMs = 20,
            openPanel = { FakePanel(broken(panels.size)).also { panels += it } })

    @Test fun emptyHstringIsNullAndAllowed() {
        assumeTrue(isWindows())
        var calls = 0
        WinRtSmtc.withHstring("") { assertNull(it); calls++ }
        WinRtSmtc.withHstring("а") { assertTrue(it != null); calls++ }
        assertEquals(2, calls)
    }

    @Test fun errorReconnectsAndRecovers() {
        val s = smtc(broken = { it == 0 })
        s.publish(track("один"))
        waitFor("повторное подключение") { panels.size == 2 && panels[1].shown.size == 1 }
        assertTrue(panels[0].closed)
        assertEquals("один", panels[1].shown[0].first.title)
        assertEquals(logs.toString(), 1, logs.size)
        s.close()
    }

    @Test fun givesUpAfterLimitAndLeavesNothing() {
        val s = smtc(broken = { true })
        s.publish(track("один"))
        waitFor("отказ") { logs.any { "отключён" in it } }
        s.publish(track("два")); s.await(); Thread.sleep(100)
        assertEquals(3, panels.size)
        assertTrue(panels.all { it.closed })
        assertEquals(logs.toString(), 2, logs.size)
        s.close()
    }

    @Test fun errorAfterSuccessClosesOldTrackAndShowsNewOne() {
        val s = smtc()
        s.publish(track("старый")); s.await()
        panels[0].broken = true
        s.publish(track("новый", artist = ""))
        waitFor("новая панель") { panels.size == 2 && panels[1].shown.size == 1 }
        assertTrue(panels[0].closed)
        assertEquals("новый", panels[1].shown[0].first.title)
        s.close()
    }

    @Test fun trackChangeNeverKeepsOldCover() {
        val release = java.util.concurrent.CountDownLatch(1)
        val s = smtc(cover = { url -> if (url == "b") release.await(); url.toByteArray() })
        s.publish(track("первый", cover = "a"))
        waitFor("обложка первого") { panels.firstOrNull()?.shown?.lastOrNull()?.second != null }
        s.publish(track("второй", cover = "b")); s.await()
        assertNull("пока новая не загружена, обложки нет", panels[0].shown.last().second)
        release.countDown()
        waitFor("обложка второго") { panels[0].shown.last().second != null }
        assertArrayEquals("b".toByteArray(), panels[0].shown.last().second)
        s.publish(track("без обложки")); s.await()
        assertEquals("без обложки", panels[0].shown.last().first.title)
        assertNull(panels[0].shown.last().second)
        s.publish(null); s.await()
        assertTrue(panels[0].cleared)
        s.close()
    }

    @Test fun coverFailureDoesNotHideTitle_andUrlIsNotLogged() {
        val s = smtc(cover = { throw java.io.IOException(it) })
        s.publish(track("трек", cover = "https://secret.example/x"))
        waitFor("запись в журнал") { logs.isNotEmpty() }
        s.await()
        assertEquals("трек", panels[0].shown.single().first.title)
        assertTrue(logs.toString(), logs.none { "secret" in it })
        s.close()
    }

    @Test fun waitsForWindow() {
        var tries = 0
        val panel = FakePanel()
        val s = WinRtSmtc({ logs += it }, windowWaitMs = 20, openPanel = { if (++tries < 3) null else panel })
        s.publish(track("трек"))
        waitFor("окно") { panel.shown.size == 1 }
        s.close()
    }

    @Test fun googleCoverUrlIsEnlarged() {
        assertEquals("https://lh3.googleusercontent.com/x=w544-h544-l90-rj", WinRtSmtc.largeCoverUrl("https://lh3.googleusercontent.com/x=w60-h60-l90-rj"))
        assertEquals("https://i.ytimg.com/vi/a/hq.jpg", WinRtSmtc.largeCoverUrl("https://i.ytimg.com/vi/a/hq.jpg"))
    }
}

/**
 * Живая проверка только по просьбе (LYRA_SMTC_PROBE=1): этот процесс публикует сеанс из скрытого окна под чужим для Lyra
 * AppUserModelID, отдельный процесс PowerShell читает его и сохраняет обложку. Статус «пауза», чтобы не перехватить клавиши.
 */
class SmtcLiveProbe {
    private val appId = "Lyra.SmtcProbe"

    private fun read(out: java.io.File): Map<String, String> {
        val script = Files.createTempFile("gsmtc-", ".ps1")
        try {
            val body = javaClass.getResourceAsStream("/gsmtc-probe.ps1")!!.readBytes()
            Files.write(script, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body)
            val p = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass",
                "-File", script.toString(), "-AppId", appId, "-OutFile", out.path).redirectErrorStream(true).start()
            val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
            p.waitFor()
            println(text)
            return text.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }
        } finally { Files.deleteIfExists(script) }
    }

    @Test fun otherProcessReadsTitleAlbumAndCover() {
        assumeTrue(isWindows() && System.getenv("LYRA_SMTC_PROBE") == "1")
        com.sun.jna.platform.win32.Shell32.INSTANCE.SetCurrentProcessExplicitAppUserModelID(com.sun.jna.WString(appId))
        var frame: javax.swing.JFrame? = null
        javax.swing.SwingUtilities.invokeAndWait { frame = javax.swing.JFrame("Lyra SMTC probe").apply { setSize(10, 10); addNotify() } }
        val hwnd = com.sun.jna.Pointer.nativeValue(com.sun.jna.Native.getWindowPointer(frame))
        val logs = CopyOnWriteArrayList<String>()
        val loaded = CopyOnWriteArrayList<ByteArray>()
        val smtc = WinRtSmtc({ logs += it; println("smtc: $it") }, windowHandle = { hwnd },
            loadCover = { url -> WinRtSmtc.fetchCover(url)?.also { loaded += it } })
        val out = Files.createTempFile("cover-", ".bin").toFile()
        try {
            val url = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
            smtc.publish(track("Проверка обложки", "Исполнитель", "Альбом", url).copy(isPlaying = false))
            waitFor("загрузка обложки") { loaded.isNotEmpty() }
            smtc.await(); Thread.sleep(500)
            val first = read(out)
            assertEquals("False", first["current_is_probe"])
            assertEquals("Проверка обложки", first["title"])
            assertEquals("Исполнитель", first["artist"])
            assertEquals("Альбом", first["album"])
            assertArrayEquals("прочитанная картинка должна совпасть с переданной", loaded[0], out.readBytes())
            assertTrue(javax.imageio.ImageIO.read(out).width > 0)

            smtc.publish(track("Без обложки и артиста", artist = "").copy(isPlaying = false))
            smtc.await(); Thread.sleep(500)
            val second = read(out)
            assertEquals("Без обложки и артиста", second["title"])
            assertEquals("", second["artist"])
            assertEquals("", second["album"])
            assertEquals("none", second["thumbnail"])
            assertTrue(logs.toString(), logs.none { "ошибка" in it || "отключён" in it || "обложка" in it })
        } finally {
            smtc.close()
            javax.swing.SwingUtilities.invokeAndWait { frame?.dispose() }
            out.delete()
        }
    }
}
