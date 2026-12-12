package com.volna.music.ui.diagnostics

import com.volna.music.ui.screens.diagnostics.CrashReporter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashReporterTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun writeAndRead_containsMetaAndStack_withoutSecrets() {
        val r = CrashReporter(tmp.root.resolve("crash/last.txt"), "1.2.3")
        assertNull(r.read())
        val e = IllegalArgumentException("Key was already used; cookie=SAPISID_abc123 mail me@x.com https://a.b/c?token=zzz")
        r.write("main", e, now = 0L)
        val t = r.read()!!
        assertTrue(t.contains("Версия: 1.2.3"))
        assertTrue(t.contains("Поток: main"))
        assertTrue(t.contains("IllegalArgumentException"))
        assertTrue(t.contains("CrashReporterTest"))
        assertFalse(t.contains("SAPISID_abc123"))
        assertFalse(t.contains("me@x.com"))
        assertFalse(t.contains("token=zzz"))
        r.clear(); assertNull(r.read())
    }

    @Test fun install_writesAndCallsPreviousHandler() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        try {
            var called: Throwable? = null
            Thread.setDefaultUncaughtExceptionHandler { _, e -> called = e }
            val r = CrashReporter(tmp.root.resolve("c.txt"), "9")
            r.install()
            val boom = RuntimeException("boom")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)
            assertSame(boom, called)
            assertTrue(r.read()!!.contains("boom"))
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
    }
}
