package com.volna.music.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadMoverTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `moves finished files with progress and skips partials`() {
        val from = tmp.newFolder("from"); val to = File(tmp.root, "to/audio")
        File(from, "a.m4a").writeBytes(ByteArray(150_000) { 1 })
        File(from, "b.m4a").writeBytes(ByteArray(10))
        File(from, "c.webm.part").writeBytes(ByteArray(99))
        val progress = mutableListOf<Pair<Long, Long>>()
        DownloadMover.move(listOf(from to to)) { c, t -> progress += c to t }
        assertEquals(150_010L, File(to, "a.m4a").length() + File(to, "b.m4a").length())
        assertFalse(File(from, "a.m4a").exists())
        assertTrue("частичный файл остаётся", File(from, "c.webm.part").exists())
        assertFalse(File(to, "c.webm.part").exists())
        assertEquals(0L to 150_010L, progress.first())
        assertEquals(150_010L to 150_010L, progress.last())
        assertTrue(progress.zipWithNext().all { (x, y) -> y.first >= x.first })
        assertEquals(emptyList<String>(), to.listFiles()!!.map { it.name }.filter { it.endsWith(DownloadMover.MOVING) })
    }
}
