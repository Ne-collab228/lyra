package com.volna.music.data.storage

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.volna.music.data.download.DownloadDao
import com.volna.music.data.download.DownloadEntity
import com.volna.music.data.download.DownloadStorage
import com.volna.music.data.download.DownloadsDatabase
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import com.volna.music.player.source.StreamCache
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Настоящий DownloadDao (Room in-memory) и файловая система Robolectric; репозиторий загрузок — минимальный. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StorageManagerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: DownloadsDatabase
    private lateinit var dao: DownloadDao
    private lateinit var storage: DownloadStorage
    private lateinit var streamCache: StreamCache
    private lateinit var manager: StorageManager

    private inner class Repo : DownloadRepository {
        override val downloads: StateFlow<List<DownloadItem>> = MutableStateFlow(emptyList())
        override fun status(videoId: String): Flow<DownloadStatus?> = downloads.map { null }
        override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {}
        override suspend fun remove(videoIds: List<String>) { videoIds.forEach(storage::deleteAll); dao.delete(videoIds) }
        override suspend fun usedBytes() = dao.sumBytes()
        override suspend fun localFile(videoId: String): File? = null
        override suspend fun downloadedTracks(): List<Track> = emptyList()
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, DownloadsDatabase::class.java).allowMainThreadQueries().build()
        dao = db.dao()
        StoragePrefs(context).apply { downloadRoot = null; streamLimitBytes = AdjustableLruCacheEvictor.DEFAULT_BYTES }
        storage = DownloadStorage(context)
        streamCache = StreamCache(context)
        manager = StorageManager(context, streamCache, storage, dao, Repo())
        context.cacheDir.resolve("stream_cache").deleteRecursively()
        storage.audioDir.deleteRecursively(); storage.coversDir.deleteRecursively()
    }

    @After fun tearDown() { runCatching { streamCache.cache.release() }; db.close() }

    private fun addTrack(id: String, bytes: Int, quality: AudioQuality, addedAt: Long) = runBlocking {
        storage.audioDir.mkdirs(); storage.coversDir.mkdirs()
        storage.audioFile(id, "m4a").writeBytes(ByteArray(bytes))
        storage.coverTarget(id).writeBytes(ByteArray(10))
        dao.upsert(
            DownloadEntity(
                videoId = id, title = "T $id", artistsJson = """[{"id":"a","name":"Artist"}]""", albumId = null, albumTitle = null,
                durationMs = 1000, thumbnailUrl = null, isExplicit = false, isVideo = false, quality = quality.name, status = "DONE",
                bytes = bytes.toLong(), totalBytes = bytes.toLong(), fileName = "$id.m4a", coverFileName = "$id.jpg", addedAt = addedAt, updatedAt = addedAt,
            ),
        )
    }

    private fun putStream(key: String, bytes: Int) {
        val c = streamCache.cache
        val hole = c.startReadWrite(key, 0, bytes.toLong())
        val f = c.startFile(key, 0, bytes.toLong()); f.writeBytes(ByteArray(bytes)); c.commitFile(f, bytes.toLong())
        c.releaseHoleSpan(hole)
    }

    @Test fun `scan reports real sizes, count and per-quality split of downloads`() = runBlocking {
        addTrack("a", 4000, AudioQuality.HIGH, 1); addTrack("b", 1000, AudioQuality.HIGH, 2); addTrack("c", 500, AudioQuality.LOW, 3)
        putStream("s1", 2000)
        val snap = manager.scan()
        assertEquals(3, snap.downloads.size)
        assertEquals(5500L + 30, snap.breakdown.of(StorageCategory.DOWNLOADS))
        assertEquals(2000L, snap.breakdown.of(StorageCategory.STREAM))
        val high = snap.byQuality.first { it.quality == "HIGH" }
        assertEquals(2, high.count); assertEquals(5000L, high.bytes)
        assertEquals("Artist", snap.downloads.first().artist)
    }

    @Test fun `clear stream cache frees only that category`() = runBlocking {
        addTrack("a", 1000, AudioQuality.HIGH, 1)
        putStream("s1", 3000); putStream("s2", 1000)
        val freed = manager.clear(StorageCategory.STREAM)
        assertTrue("освобождено $freed", freed >= 4000)
        assertEquals(0L, manager.scan().breakdown.of(StorageCategory.STREAM))
        assertEquals(1, manager.downloadedFiles().size)
    }

    @Test fun `clear other removes leftover cache files but keeps stream cache`() = runBlocking {
        putStream("s1", 1000)
        File(context.cacheDir, "tmp/x.bin").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(777)) }
        manager.clear(StorageCategory.OTHER)
        assertFalse(File(context.cacheDir, "tmp/x.bin").exists())
        assertEquals(1000L, manager.scan().breakdown.of(StorageCategory.STREAM))
    }

    @Test fun `deleting selected tracks removes files and records for them only`() = runBlocking {
        addTrack("a", 100, AudioQuality.HIGH, 1); addTrack("b", 200, AudioQuality.HIGH, 2); addTrack("c", 300, AudioQuality.MAX, 3)
        manager.deleteDownloads(listOf("a", "c"))
        assertEquals(listOf("b"), manager.downloadedFiles().map { it.videoId })
        assertFalse(storage.audioFile("a", "m4a").exists()); assertFalse(storage.coverTarget("c").exists())
        assertTrue(storage.audioFile("b", "m4a").exists())
    }

    @Test fun `delete all downloads empties both folders`() = runBlocking {
        addTrack("a", 100, AudioQuality.HIGH, 1); addTrack("b", 200, AudioQuality.HIGH, 2)
        File(storage.audioDir, "orphan.part").writeBytes(ByteArray(50))
        manager.deleteAllDownloads()
        assertEquals(0L, manager.scan().breakdown.of(StorageCategory.DOWNLOADS))
        assertTrue(manager.downloadedFiles().isEmpty())
    }

    @Test fun `stream limit is stored and applied to the running cache at once`() = runBlocking {
        putStream("s1", 3000); putStream("s2", 3000); putStream("s3", 3000)
        assertEquals(9000L, streamCache.cache.cacheSpace)
        manager.setStreamLimit(4000)
        assertEquals(4000L, manager.streamLimitBytes)
        assertEquals(4000L, streamCache.evictor.maxBytes)
        assertTrue(streamCache.cache.cacheSpace <= 4000)
        manager.setStreamLimit(AdjustableLruCacheEvictor.NO_LIMIT)
        assertEquals(AdjustableLruCacheEvictor.NO_LIMIT, manager.streamLimitBytes)
    }

    @Test fun `moving downloads switches root and keeps tracks playable`() = runBlocking {
        addTrack("a", 1000, AudioQuality.HIGH, 1)
        val target = context.cacheDir.resolve("fake_sd").apply { deleteRecursively(); mkdirs() }
        val progress = mutableListOf<Long>()
        manager.moveDownloads(target) { c, _ -> progress += c }
        assertTrue(progress.isNotEmpty())
        assertEquals(target, storage.root)
        assertTrue(File(target, "downloads/audio/a.m4a").exists())
        assertEquals(1000L, manager.downloadedFiles().single().bytes)
        // обратно во внутреннюю память
        manager.moveDownloads(null) { _, _ -> }
        assertEquals(context.filesDir, storage.root)
        assertTrue(File(context.filesDir, "downloads/audio/a.m4a").exists())
    }
}
