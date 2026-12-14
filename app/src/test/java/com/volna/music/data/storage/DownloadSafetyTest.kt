package com.volna.music.data.storage

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.volna.music.data.download.DownloadDao
import com.volna.music.data.download.DownloadEntity
import com.volna.music.data.download.DownloadFiles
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** Записи загрузок не теряются при переносе, прерванном переносе и не смонтированной SD-карте. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadSafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: DownloadsDatabase
    private lateinit var dao: DownloadDao
    private lateinit var storage: DownloadStorage
    private lateinit var files: DownloadFiles
    private lateinit var manager: StorageManager
    private lateinit var streamCache: StreamCache
    private lateinit var prefs: StoragePrefs

    private class Repo : DownloadRepository {
        override val downloads: StateFlow<List<DownloadItem>> = MutableStateFlow(emptyList())
        override fun status(videoId: String): Flow<DownloadStatus?> = downloads.map { null }
        override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {}
        override suspend fun remove(videoIds: List<String>) {}
        override suspend fun usedBytes() = 0L
        override suspend fun localFile(videoId: String): File? = null
        override suspend fun downloadedTracks(): List<Track> = emptyList()
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, DownloadsDatabase::class.java).allowMainThreadQueries().build()
        dao = db.dao()
        prefs = StoragePrefs(context).apply { downloadRoot = null; pendingRoot = null; knownRoots = emptySet() }
        storage = DownloadStorage(context)
        files = DownloadFiles(dao, storage)
        streamCache = StreamCache(context)
        manager = StorageManager(context, streamCache, storage, dao, Repo())
        File(context.filesDir, "downloads").deleteRecursively()
    }

    @After fun tearDown() {
        runCatching { streamCache.cache.release() }; db.close()
        prefs.downloadRoot = null; prefs.pendingRoot = null; prefs.knownRoots = emptySet()
    }

    private fun entity(id: String, status: String = "DONE") = DownloadEntity(
        videoId = id, title = "T", artistsJson = "[]", albumId = null, albumTitle = null, durationMs = 1000, thumbnailUrl = null,
        isExplicit = false, isVideo = false, quality = "HIGH", status = status, bytes = 1, totalBytes = 1,
        fileName = "$id.m4a", addedAt = 1, updatedAt = 1,
    )

    private fun internalAudio(id: String, bytes: Int = 1000) =
        File(context.filesDir, "downloads/audio").apply { mkdirs() }.resolve("$id.m4a").also { it.writeBytes(ByteArray(bytes) { 1 }) }

    private fun sd(name: String) = File(context.cacheDir, name).apply { deleteRecursively(); mkdirs() }

    @Test fun `interrupted move keeps files findable at either root and records alive`() = runBlocking {
        dao.upsert(entity("a")); dao.upsert(entity("b"))
        // «b» уже перенесён на цель, «a» ещё нет; корень не переключён (перенос прервали).
        val target = sd("sd1")
        File(target, "downloads/audio").mkdirs()
        File(target, "downloads/audio/b.m4a").writeBytes(ByteArray(500))
        internalAudio("a")
        prefs.pendingRoot = target; prefs.knownRoots = setOf(target.path)
        assertNotNull(files.localFile("a")); assertNotNull(files.localFile("b"))
        assertEquals(0, files.dropMissing())
        assertEquals(2, dao.all().size)
    }

    @Test fun `unmounted SD never wipes records`() = runBlocking {
        val sdRoot = sd("sd2")
        prefs.downloadRoot = sdRoot; prefs.knownRoots = setOf(sdRoot.path)
        dao.upsert(entity("a")); dao.upsert(entity("b"))
        File(sdRoot, "downloads/audio").mkdirs(); File(sdRoot, "downloads/audio/a.m4a").writeBytes(ByteArray(10))
        sdRoot.deleteRecursively() // карту вынули
        assertNull(files.localFile("a"))
        assertEquals(0, files.dropMissing())
        assertEquals(2, dao.all().size)
        // Карту вставили обратно, но файла «b» на ней нет — теперь отсутствие достоверно.
        File(sdRoot, "downloads/audio").mkdirs(); File(sdRoot, "downloads/audio/a.m4a").writeBytes(ByteArray(10))
        assertNotNull(files.localFile("a"))
        assertEquals(1, files.dropMissing())
        assertEquals(listOf("a"), dao.all().map { it.videoId })
    }

    @Test fun `missing file is dropped when absence is reliable`() = runBlocking {
        dao.upsert(entity("x"))
        assertNull(files.localFile("x"))
        assertTrue(dao.all().isEmpty())
    }

    @Test fun `tracks stay playable at every step of a real move`() = runBlocking {
        listOf("a", "b", "c").forEach { dao.upsert(entity(it)); internalAudio(it, 150_000) }
        val target = sd("sd3")
        var checks = 0
        manager.moveDownloads(target) { _, _ ->
            runBlocking { listOf("a", "b", "c").forEach { assertNotNull("во время переноса $it", files.localFile(it)) } }
            checks++
        }
        assertTrue(checks > 3)
        assertEquals(target, storage.root)
        assertEquals(3, dao.all().size)
        assertTrue(File(target, "downloads/audio/a.m4a").exists())
        assertFalse(storage.moving)
    }

    @Test fun `failed move keeps records and does not touch the root`() = runBlocking {
        listOf("a", "b").forEach { dao.upsert(entity(it)); internalAudio(it, 150_000) }
        val target = sd("sd4")
        var n = 0
        try {
            manager.moveDownloads(target) { _, _ -> if (++n > 3) throw IOException("обрыв") }
            fail()
        } catch (e: IOException) { /* ожидаемо */ }
        assertFalse(storage.moving)
        assertNull(storage.root.takeIf { it == target })
        listOf("a", "b").forEach { assertNotNull(files.localFile(it)) }
        assertEquals(2, dao.all().size)
        // Повторный перенос продолжает и заканчивается успешно.
        manager.moveDownloads(target) { _, _ -> }
        assertEquals(target, storage.root)
        listOf("a", "b").forEach { assertTrue(File(target, "downloads/audio/$it.m4a").exists()); assertNotNull(files.localFile(it)) }
    }

    @Test fun `not enough free space aborts before copying anything`() {
        val from = File(context.cacheDir, "mv_from").apply { deleteRecursively(); mkdirs() }
        File(from, "a.m4a").writeBytes(ByteArray(1000))
        val to = File(context.cacheDir, "mv_to")
        try {
            DownloadMover.move(listOf(from to to), usableSpace = { 10L }) { _, _ -> }
            fail()
        } catch (e: IOException) { /* ожидаемо */ }
        assertTrue(File(from, "a.m4a").exists())
        assertFalse(File(to, "a.m4a").exists())
    }

    @Test fun `changing storage is refused while downloads are queued`() = runBlocking {
        dao.upsert(entity("q", status = "QUEUED"))
        val target = sd("sd5")
        try { manager.moveDownloads(target) { _, _ -> }; fail() } catch (e: ActiveDownloadsException) { }
        try { manager.setDownloadRootOnly(target); fail() } catch (e: ActiveDownloadsException) { }
        assertNull(manager.currentRoot())
        dao.delete(listOf("q"))
        manager.setDownloadRootOnly(target)
        assertEquals(target, manager.currentRoot())
    }
}
