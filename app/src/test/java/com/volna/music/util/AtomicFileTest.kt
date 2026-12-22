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
}
