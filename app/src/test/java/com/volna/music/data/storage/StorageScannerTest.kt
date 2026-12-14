package com.volna.music.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageScannerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun File.write(rel: String, bytes: Int): File = File(this, rel).also { it.parentFile!!.mkdirs(); it.writeBytes(ByteArray(bytes)) }

    private fun layout(root: File) = StorageLayout(
        downloadDirs = listOf(File(root, "files/downloads/audio"), File(root, "files/downloads/covers")),
        imageCacheDir = File(root, "cache/image_cache"),
        streamCacheDir = File(root, "cache/stream_cache"),
        appDataPaths = listOf(File(root, "databases"), File(root, "files/datastore")),
        otherRoots = listOf(File(root, "files"), File(root, "cache")),
        freeBytes = 5_000, totalBytes = 10_000,
    )

    private fun fill(root: File) {
        root.write("files/downloads/audio/a.m4a", 1000)
        root.write("files/downloads/audio/b.webm.part", 200)
        root.write("files/downloads/covers/a.jpg", 50)
        root.write("cache/image_cache/x.0", 300)
        root.write("cache/stream_cache/1.v3.exo", 400)
        root.write("cache/stream_cache/2.v3.exo", 100)
        root.write("databases/wave.db", 700)
        root.write("databases/downloads.db", 60)
        root.write("files/datastore/settings.preferences_pb", 40)
        root.write("files/crash/last_crash.txt", 7)
        root.write("cache/tmp.bin", 13)
    }

    @Test fun `counts every category from real files`() {
        val root = tmp.newFolder(); fill(root)
        val b = StorageScanner.scan(layout(root))
        assertEquals(1250L, b.of(StorageCategory.DOWNLOADS))
        assertEquals(300L, b.of(StorageCategory.IMAGES))
        assertEquals(500L, b.of(StorageCategory.STREAM))
        assertEquals(800L, b.of(StorageCategory.APP_DATA))
        // «Прочее» — только то, что не вошло в другие категории.
        assertEquals(20L, b.of(StorageCategory.OTHER))
        assertEquals(1250L + 300 + 500 + 800 + 20, b.appBytes)
        assertEquals(5_000L, b.freeBytes)
    }

    @Test fun `stream size prefers SimpleCache figure over folder walk`() {
        val root = tmp.newFolder(); fill(root)
        val b = StorageScanner.scan(layout(root).copy(streamCacheBytes = { 123L }))
        assertEquals(123L, b.of(StorageCategory.STREAM))
    }

    @Test fun `missing folders count as zero`() {
        val b = StorageScanner.scan(layout(File(tmp.root, "nope")))
        assertEquals(0L, b.appBytes)
    }

    @Test fun `clearDir empties directory but keeps it and the kept paths`() {
        val root = tmp.newFolder(); fill(root)
        val cache = File(root, "cache")
        val freed = StorageScanner.clearDir(cache, keep = setOf(File(cache, "stream_cache")))
        assertEquals(313L, freed)
        assertTrue(cache.isDirectory)
        assertFalse(File(cache, "image_cache").exists())
        assertFalse(File(cache, "tmp.bin").exists())
        assertEquals(500L, StorageScanner.size(File(cache, "stream_cache")))
    }
}
