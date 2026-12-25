package com.volna.music.desktop.platform

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PastedCookiesTest {
    @Test fun headerForm() {
        assertEquals("SAPISID=abc; HSID=x", parsePastedCookies("Cookie: SAPISID=abc; HSID=x"))
        assertEquals("SAPISID=abc; HSID=x", parsePastedCookies("  SAPISID=abc;   HSID=x ;\n"))
    }
    @Test fun oneBy1PerLine() { assertEquals("__Secure-3PAPISID=q; A=b", parsePastedCookies("__Secure-3PAPISID=q\nA=b")) }
    @Test fun netscapeFile() {
        val t = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t1893456000\tSAPISID\tabc/def\n#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t0\t__Secure-1PSID\tzzz\n.example.com\tTRUE\t/\tFALSE\t0\tFOO\tbar\n"
        assertEquals("SAPISID=abc/def; __Secure-1PSID=zzz", parsePastedCookies(t))
    }
    @Test fun missingSigningCookie() { assertNull(parsePastedCookies("HSID=x; SID=y")); assertNull(parsePastedCookies("")); assertNull(parsePastedCookies("SAPISID=")) }
    @Test fun rejectsHeaderInjection() { assertEquals("SAPISID=abc", parsePastedCookies("SAPISID=abc; X=a\r\nEvil: 1; Y=b c")?.let { it.substringBefore("; X").substringBefore("; Evil") }) ; assertFalse(parsePastedCookies("SAPISID=abc; Bad Name=1; Z=ok")!!.contains("Bad")) }
    @Test fun buildHeader() {
        val c = listOf(BrowserCookie("A", "1", ".youtube.com", "/"), BrowserCookie("A", "2", "music.youtube.com", "/"), BrowserCookie("SAPISID", "s", ".youtube.com", "/"),
            BrowserCookie("G", "g", ".google.com", "/"), BrowserCookie("P", "p", ".youtube.com", "/x"))
        assertEquals("A=2; SAPISID=s", buildCookieHeader(c, "music.youtube.com"))
        assertNull(buildCookieHeader(c.filter { it.name != "SAPISID" }, "music.youtube.com"))
    }
}

class CookieDiagnosticsTest {
    @Test fun namesAndTermsWithoutValues() {
        val text = describeCookies(
            listOf(
                BrowserCookie("SAPISID", "secretvalue", ".youtube.com", "/", expires = 1893456000),
                BrowserCookie("YSC", "othersecret", ".youtube.com", "/"),
                BrowserCookie("__Secure-1PSIDRTS", "thirdsecret", ".google.com", "/", expires = 1893456000),
                BrowserCookie("FOREIGN", "x", ".example.org", "/"),
            ),
            "music.youtube.com",
        )
        assertEquals(
            "SAPISID (youtube.com, до 2030-01-01 00:00Z, передаётся); YSC (youtube.com, сессионная, передаётся); " +
                "__Secure-1PSIDRTS (google.com, до 2030-01-01 00:00Z)",
            text,
        )
    }

    @Test fun sessionBindingTraceIsOnlyYesOrNo() {
        val dir = Files.createTempDirectory("lyra-dbsc")
        try {
            assertEquals("базы привязки сессии к устройству (DBSC) в профиле нет", describeSessionBinding(dir))
            val db = dir.resolve("Default/Network/Device Bound Sessions")
            Files.createDirectories(db.parent)
            Files.write(db, "\u0000google.com secretkey".toByteArray())
            val text = describeSessionBinding(dir)
            assertTrue(text, text.endsWith("в ней есть google.com"))
            assertFalse("secretkey" in text)
        } finally { dir.toFile().deleteRecursively() }
    }
}

class SecretStoreTest {
    private fun store(dir: Path) = createSecretStore(dir, {})

    @Test fun roundTrip_overwrite_delete_andAtomicLeavesNoTemp() {
        val dir = Files.createTempDirectory("lyra-secret")
        try {
            val s = store(dir)
            assertNull(s.load("session"))
            s.save("session", "первый".toByteArray()); s.save("session", "второй".toByteArray())
            assertArrayEquals("второй".toByteArray(), s.load("session"))
            assertTrue(Files.list(dir.resolve("secrets")).use { l -> l.allMatch { !it.fileName.toString().endsWith(".tmp") } })
            if (isWindows()) {
                val raw = Files.list(dir.resolve("secrets")).use { it.toList() }.single()
                assertFalse("на Windows файл должен быть зашифрован", String(Files.readAllBytes(raw)).contains("второй"))
            } else {
                assertTrue(Files.list(dir.resolve("secrets")).use { l -> l.anyMatch { "TESTONLY-NOT-ENCRYPTED" in it.fileName.toString() } })
            }
            s.delete("session"); assertNull(s.load("session")); s.delete("session")
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun badNamesRejected() {
        val dir = Files.createTempDirectory("lyra-secret")
        try { for (n in listOf("", "../x", "a/b", "a b", "x".repeat(65))) assertTrue(runCatching { store(dir).load(n) }.exceptionOrNull() is IllegalArgumentException) } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun corruptFileGivesNullOnWindows() {
        assumeTrue(isWindows())
        val dir = Files.createTempDirectory("lyra-secret")
        try {
            val s = store(dir); s.save("k", byteArrayOf(1, 2, 3))
            Files.list(dir.resolve("secrets")).use { it.toList() }.single().let { Files.write(it, byteArrayOf(9, 9, 9)) }
            assertNull(s.load("k"))
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun dpapiBigValueAndEmptyValue() {
        assumeTrue(isWindows())
        val dir = Files.createTempDirectory("lyra-secret")
        try {
            val s = store(dir); val big = ByteArray(200_000) { (it * 7).toByte() }
            s.save("big", big); assertArrayEquals(big, s.load("big"))
            s.save("empty", ByteArray(0)); assertArrayEquals(ByteArray(0), s.load("empty"))
        } finally { dir.toFile().deleteRecursively() }
    }
}

class SingleInstanceTest {
    @Test fun secondStartActivatesFirst() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            val first = acquireSingleInstance(dir)
            assertTrue(first.isPrimary)
            val latch = CountDownLatch(1)
            first.onActivate { latch.countDown() }
            val second = acquireSingleInstance(dir)
            assertFalse(second.isPrimary)
            assertTrue("первый экземпляр должен получить активацию", latch.await(5, TimeUnit.SECONDS))
            second.close(); first.close()
            val third = acquireSingleInstance(dir)
            assertTrue("после закрытия первого экземпляра новый становится основным", third.isPrimary); third.close()
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun activationBeforeHandlerIsNotLost() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            val first = acquireSingleInstance(dir)
            acquireSingleInstance(dir).close()
            Thread.sleep(300)
            val latch = CountDownLatch(1)
            first.onActivate { latch.countDown() }
            assertTrue(latch.await(3, TimeUnit.SECONDS)); first.close()
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun exitRequestReachesRunningInstance_andNoInstanceMeansFalse() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            assertFalse("копии нет", requestRunningInstanceExit(dir))
            val first = acquireSingleInstance(dir)
            val latch = CountDownLatch(1); first.onExitRequest { latch.countDown() }
            assertTrue(requestRunningInstanceExit(dir))
            assertTrue("запрос выхода должен дойти", latch.await(5, TimeUnit.SECONDS)); first.close()
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun exitRequestBeforeHandlerIsNotLost() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            val first = acquireSingleInstance(dir)
            assertTrue(requestRunningInstanceExit(dir)); Thread.sleep(300)
            val latch = CountDownLatch(1); first.onExitRequest { latch.countDown() }
            assertTrue(latch.await(3, TimeUnit.SECONDS)); first.close()
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun wrongTokenExitIsIgnored() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            val first = acquireSingleInstance(dir)
            val latch = CountDownLatch(1); first.onExitRequest { latch.countDown() }
            val port = Files.readAllLines(dir.resolve("instance.port"))[0].trim().toInt()
            java.net.Socket("127.0.0.1", port).use { it.getOutputStream().apply { write("EXIT wrong\n".toByteArray()); flush() } }
            assertFalse(latch.await(1, TimeUnit.SECONDS)); first.close()
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun cleanupLoginLeftoversRemovesProfile() {
        val dir = Files.createTempDirectory("lyra-clean")
        try {
            val p = dir.resolve("login-profile/Default"); Files.createDirectories(p); Files.writeString(p.resolve("Cookies"), "x")
            cleanupLoginLeftovers(dir) {}
            assertFalse(Files.exists(dir.resolve("login-profile")))
            cleanupLoginLeftovers(dir) {} // повторный вызов без профиля безопасен
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun wrongTokenIsIgnored() {
        val dir = Files.createTempDirectory("lyra-inst")
        try {
            val first = acquireSingleInstance(dir)
            val latch = CountDownLatch(1); first.onActivate { latch.countDown() }
            val port = Files.readAllLines(dir.resolve("instance.port"))[0].trim().toInt()
            java.net.Socket("127.0.0.1", port).use { it.getOutputStream().apply { write("ACTIVATE wrong\n".toByteArray()); flush() } }
            assertFalse(latch.await(1, TimeUnit.SECONDS)); first.close()
        } finally { dir.toFile().deleteRecursively() }
    }
}

class MediaControlsTest {
    @Test fun neverThrows_andAcceptsUpdates() {
        val logs = mutableListOf<String>()
        val mc = createMediaControls { logs += it }
        val np = NowPlaying("Название", "Исполнитель", null, "https://example.com/c.jpg", true, 1000, 180_000, true, false)
        mc.update(np); mc.update(np.copy(positionMs = 5000)); mc.update(null); mc.close()
    }

    @Test fun duplicateFromTwoSourcesIsOneCommand() = runBlocking {
        val c = ComposedMediaControls({}, null, null)
        val got = mutableListOf<MediaCommand>()
        val j = launch { c.commands.collect { got += it } }
        kotlinx.coroutines.yield()
        c.emit(MediaCommand.NEXT); c.emit(MediaCommand.NEXT); Thread.sleep(400); c.emit(MediaCommand.NEXT); c.emit(MediaCommand.TOGGLE)
        kotlinx.coroutines.delay(200); j.cancel()
        assertEquals(listOf(MediaCommand.NEXT, MediaCommand.NEXT, MediaCommand.TOGGLE), got)
    }

    /** Только Windows (CI): клавиша «Play/Pause» должна дойти до подписчика через RegisterHotKey. */
    @Test fun windowsMediaKeyReachesSubscriber() = runBlocking {
        assumeTrue(isWindows())
        val mc = createMediaControls { println("media: $it") }
        try {
            mc.update(NowPlaying("t", "a", null, null, true, 0, 1000, true, true))
            Thread.sleep(500)
            val u = com.sun.jna.Native.load("user32", KeyApi::class.java)
            val got = kotlinx.coroutines.CompletableDeferred<MediaCommand>()
            val j = launch { got.complete(mc.commands.first()) }
            kotlinx.coroutines.yield()
            fun press(vk: Int) { u.keybd_event(vk.toByte(), 0, 1, null); u.keybd_event(vk.toByte(), 0, 1 or 2, null) }
            press(Win32MediaKeys.VK_MEDIA_PLAY_PAUSE)
            val cmd = withTimeout(5000) { got.await() }
            j.cancel()
            assertEquals(MediaCommand.TOGGLE, cmd)
        } finally { mc.close() }
    }

    @Test fun buttonMapping_andDelegateIid() {
        assertEquals(MediaCommand.NEXT, WinRtSmtc.buttonToCommand(6)); assertEquals(MediaCommand.PREVIOUS, WinRtSmtc.buttonToCommand(7))
        assertEquals(MediaCommand.PLAY, WinRtSmtc.buttonToCommand(0)); assertEquals(null, WinRtSmtc.buttonToCommand(3))
        println("IID делегата ButtonPressed: " + WinRtSmtc.delegateIid())
        assertEquals(16, WinRtSmtc.guidBytes(WinRtSmtc.delegateIid()).size)
        // GUID в памяти: Data1 little-endian
        assertEquals(listOf<Byte>(0x2d, 0x47, 0xb0.toByte(), 0xdd.toByte()), WinRtSmtc.guidBytes("{ddb0472d-c911-4a1f-86d9-dc3d71a95f5a}").take(4))
    }

    /**
     * Только Windows (CI): сессия SMTC, созданная прямыми вызовами WinRT, видна в GlobalSystemMediaTransportControlsSessionManager
     * с названием трека и состоянием кнопок. Окно процесса — настоящее окно Swing.
     */
    @Test fun windowsSmtcSessionIsVisibleToSystem() {
        assumeTrue(isWindows())
        com.sun.jna.platform.win32.Shell32.INSTANCE.SetCurrentProcessExplicitAppUserModelID(com.sun.jna.WString("Lyra.Desktop"))
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        var frame: javax.swing.JFrame? = null
        javax.swing.SwingUtilities.invokeAndWait { frame = javax.swing.JFrame("Lyra SMTC test").apply { setSize(300, 200); isVisible = true } }
        val smtc = WinRtSmtc({ logs += it; println("smtc: $it") })
        val received = java.util.concurrent.CopyOnWriteArrayList<MediaCommand>()
        smtc.onCommand = { received += it }
        try {
            smtc.publish(NowPlaying("Тест SMTC", "Исполнитель", "Альбом", null, true, 0, 1000, true, false))
            Thread.sleep(3000)
            assertTrue("панель отключилась: $logs", logs.none { it.contains("отключён") })
            val out = querySessions()
            println("сессии системы: $out")
            assertTrue("сессия с названием трека не найдена: $out", out.contains("Тест SMTC"))
            assertTrue("следующий должен быть доступен: $out", Regex("\"title\":\"Тест SMTC\"[^}]*\"next\":true").containsMatchIn(out))
            assertTrue("предыдущий должен быть недоступен: $out", Regex("\"title\":\"Тест SMTC\"[^}]*\"prev\":false").containsMatchIn(out))
            // мягкая проверка кнопок: системная клавиша «Следующий трек» должна дойти до ButtonPressed (или до окна как команда)
            val u = com.sun.jna.Native.load("user32", KeyApi::class.java)
            u.keybd_event(Win32MediaKeys.VK_MEDIA_NEXT_TRACK.toByte(), 0, 1, null); u.keybd_event(Win32MediaKeys.VK_MEDIA_NEXT_TRACK.toByte(), 0, 3, null)
            Thread.sleep(3000)
            println("ButtonPressed получено: $received")
        } finally {
            smtc.close()
            javax.swing.SwingUtilities.invokeAndWait { frame?.dispose() }
        }
    }

    private fun querySessions(): String {
        val script = java.nio.file.Files.createTempFile("gsmtc-", ".ps1")
        try {
            Files.writeString(script, MediaControlsTest::class.java.getResourceAsStream("/gsmtc-query.ps1")!!.readBytes().toString(Charsets.UTF_8), Charsets.UTF_8)
            val bytes = Files.readAllBytes(script)
            Files.write(script, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes)
            val p = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.toString()).redirectErrorStream(true).start()
            val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
            p.waitFor(60, TimeUnit.SECONDS)
            return text
        } finally { Files.deleteIfExists(script) }
    }

    /** Только Windows (CI): медиа-клавиши и SMTC вместе через createMediaControls не ломают приложение. */
    @Test fun windowsFullControlsSurviveWithoutWindow() {
        assumeTrue(isWindows())
        val mc = createMediaControls { println("media: $it") }
        mc.update(NowPlaying("t", "a", null, null, true, 0, 1000, true, true)); Thread.sleep(1500); mc.update(null); mc.close()
    }
}

interface KeyApi : com.sun.jna.Library { fun keybd_event(vk: Byte, scan: Byte, flags: Int, extra: com.sun.jna.Pointer?) }
