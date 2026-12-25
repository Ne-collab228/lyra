package com.volna.music.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun replacesExistingFileAndLeavesNoTempFile() {
        val f = File(tmp.root, "sub/session.bin")
        writeFileAtomically(f, "one".toByteArray())
        writeFileAtomically(f, "two".toByteArray())
        assertEquals("two", f.readText())
        assertFalse(File(f.parentFile, "session.bin.tmp").exists())
    }

    @Test fun readersNeverSeeAMissingFileWhileItIsBeingReplaced() {
        val f = File(tmp.root, "q.json")
        writeFileAtomically(f, "0".toByteArray())
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val missing = java.util.concurrent.atomic.AtomicInteger()
        val reader = Thread { while (!stop.get()) { if (!f.exists()) missing.incrementAndGet() } }.apply { start() }
        repeat(300) { writeFileAtomically(f, it.toString().toByteArray()) }
        stop.set(true); reader.join()
        assertEquals(0, missing.get())
    }

    // Имитация занятого файла Windows: пока на месте цели лежит непустая папка, перенос не удаётся; потом путь освобождается.
    @Test fun replaceRetriesWhileTheTargetIsBusyAndSucceedsAfterwards() {
        val target = File(tmp.root, "busy.bin")
        target.mkdirs(); File(target, "x").writeText("x")
        Thread { Thread.sleep(80); File(target, "x").delete(); target.delete() }.start()
        writeFileAtomically(target, "new".toByteArray())
        assertEquals("new", target.readText())
        assertFalse(File(tmp.root, "busy.bin.tmp").exists())
    }

    @Test fun whenEveryAttemptFailsTheTemporaryFileIsRemovedAndTheNextWriteWorks() {
        val target = File(tmp.root, "stuck.bin")
        target.mkdirs(); File(target, "x").writeText("x")
        var failed = false
        try { writeFileAtomically(target, "new".toByteArray()) } catch (_: java.io.IOException) { failed = true }
        assertEquals(true, failed)
        assertFalse(File(tmp.root, "stuck.bin.tmp").exists())
        assertEquals("x", File(target, "x").readText()) // прежнее содержимое цело
        File(target, "x").delete(); target.delete()
        writeFileAtomically(target, "ok".toByteArray())
        assertEquals("ok", target.readText())
    }
}
