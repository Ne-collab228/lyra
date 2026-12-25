package com.volna.music.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.Player
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.volna.music.data.download.DownloadDao
import com.volna.music.data.download.DownloadEntity
import com.volna.music.data.download.DownloadFiles
import com.volna.music.data.download.DownloadStorage
import com.volna.music.data.download.DownloadsDatabase
import com.volna.music.data.storage.StorageManager
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.player.TrackMapper
import com.volna.music.player.source.StreamAccess
import com.volna.music.player.source.StreamCache
import com.volna.music.player.source.TrafficMode
import com.volna.music.player.source.VolnaDataSourceFactory
import com.volna.music.ui.screens.storage.StorageDownloadsScreen
import com.volna.music.ui.screens.storage.StorageDownloadsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadStatus
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.ItemActions
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.screens.collection.CollectionContent
import com.volna.music.ui.screens.collection.CollectionViewModel
import com.volna.music.ui.theme.VolnaTheme
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Нажатие на скачанный трек должно играть именно его, очередь — всё скачанное. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h1600dp-xxhdpi")
class DownloadsTapTest {
    @get:Rule(order = 0) val main = MainDispatcherRule()
    @get:Rule(order = 1) val rule = createComposeRule()

    private fun item(id: String, status: DownloadStatus = DownloadStatus.DONE) =
        DownloadItem(Track(id, "Song $id"), status, if (status == DownloadStatus.DONE) 1f else 0f, 1000, AudioQuality.HIGH)

    private val items = listOf(item("a"), item("b"), item("x", DownloadStatus.FAILED), item("c"))

    @Test fun collectionRowTapPlaysThatTrackWithDownloadsQueue() {
        val downloads = FakeDownloads().apply { set(items) }
        val player = FakePlayer()
        val settings = FakeSettings()
        val music = DemoMusicRepository().apply { latencyMs = 0 }
        val coordinator = UiCoordinator(music, downloads, settings, player, RecordingBus(), MainScope())
        // гость: скачанное играет без входа в аккаунт
        val vm = CollectionViewModel(music, downloads, player, coordinator, settings, FakeAuth())
        vm.select(CollectionTab.Downloads)
        rule.setContent {
            val ui by vm.ui.collectAsStateWithLifecycle()
            VolnaTheme {
                CollectionContent(
                    ui, null, false, ItemActions(), vm::select, vm::retry, {}, {}, {}, {}, {},
                    vm::playDownload, vm::playAllDownloads, vm::removeDownloads, vm::menu,
                )
            }
        }
        rule.onNodeWithText("Song b").performScrollTo().performClick()
        rule.waitForIdle()

        assertEquals(listOf("playQueue:3:1"), player.calls)
        assertEquals("b", player.state.value.current?.videoId)
        assertEquals(listOf("a", "b", "c"), player.state.value.queue.map { it.videoId })
        assertEquals(QueueSource.Downloads, player.state.value.source)

        // не докачанный трек не играет и очередь не трогает
        rule.onNodeWithText("Song x").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("playQueue:3:1"), player.calls)
    }

    // ───────── «Память → Скачанное» ─────────

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: DownloadsDatabase
    private lateinit var storage: DownloadStorage

    @After fun tearDown() { if (::db.isInitialized) db.close() }

    /** Репозиторий поверх настоящих Room и файлов: localFile — тот же код, что в приложении. */
    private inner class FileRepo(private val dao: DownloadDao, private val base: FakeDownloads) : DownloadRepository by base {
        override suspend fun localFile(videoId: String) = DownloadFiles(dao, storage).localFile(videoId)
    }

    private fun wav(sec: Int): ByteArray {
        val rate = 8000
        val n = rate * sec
        val bb = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        bb.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(n * 2)
        repeat(n) { bb.putShort(0) }
        return bb.array()
    }

    private fun fullTrack(id: String) = Track(id, "Song $id", listOf(ArtistRef("ar-$id", "Artist $id")), durationMs = 5000)

    private class Env(val vm: StorageDownloadsViewModel, val player: FakePlayer, val repo: DownloadRepository)

    /** Три скачанных трека; по дате показываются c, b, a, по названию — a, b, c. */
    private fun storageEnv(): Env {
        db = Room.inMemoryDatabaseBuilder(context, DownloadsDatabase::class.java).allowMainThreadQueries().build()
        storage = DownloadStorage(context)
        storage.audioDir.deleteRecursively(); storage.audioDir.mkdirs()
        val dao = db.dao()
        runBlocking {
            listOf("a", "b", "c").forEachIndexed { i, id ->
                storage.audioFile(id, "wav").writeBytes(wav(5))
                dao.upsert(
                    DownloadEntity(
                        videoId = id, title = "Song $id", artistsJson = """[{"id":"ar-$id","name":"Artist $id"}]""", albumId = null, albumTitle = null, durationMs = 5000,
                        thumbnailUrl = null, isExplicit = false, isVideo = false, quality = "HIGH", status = "DONE",
                        fileName = "$id.wav", addedAt = i.toLong(), updatedAt = i.toLong(),
                    ),
                )
            }
        }
        val base = FakeDownloads().apply { set(listOf("c", "b", "a").map { item(it).copy(track = fullTrack(it)) }) }
        val repo = FileRepo(dao, base)
        val player = FakePlayer()
        val manager = StorageManager(context, StreamCache(context), storage, dao, repo)
        val coordinator = UiCoordinator(DemoMusicRepository(), repo, FakeSettings(), player, RecordingBus(), MainScope())
        return Env(StorageDownloadsViewModel(manager, coordinator, repo, player), player, repo)
    }

    private fun showStorage(env: Env) {
        rule.setContent { VolnaTheme { StorageDownloadsScreen(env.vm) } }
        rule.waitUntil(10_000) { env.vm.ui.value.loaded }
    }

    @Test fun storageRowTapPlaysInShownOrder() {
        val env = storageEnv()
        showStorage(env)
        rule.onNodeWithText("Song b").performClick()
        rule.waitForIdle()
        assertEquals(listOf("c", "b", "a"), env.player.state.value.queue.map { it.videoId })
        // в очередь уходит полный Track: по исполнителям и длительности подбирается текст песни
        assertEquals(listOf("c", "b", "a").map(::fullTrack), env.player.state.value.queue)
        assertEquals("b", env.player.state.value.current?.videoId)
        assertEquals(QueueSource.Downloads, env.player.state.value.source)
        rule.onNodeWithText("Удалить «Song b»?").assertDoesNotExist()

        rule.onNodeWithText("Название").performClick()
        rule.onNodeWithText("Song c").performClick()
        rule.waitForIdle()
        assertEquals(listOf("a", "b", "c"), env.player.state.value.queue.map { it.videoId })
        assertEquals("c", env.player.state.value.current?.videoId)
    }

    @Test fun storageDeleteButtonAndSelectionDoNotPlay() {
        val env = storageEnv()
        showStorage(env)
        rule.onNodeWithContentDescription("Удалить загрузку Song b").performClick()
        rule.onNodeWithText("Удалить «Song b»?").assertExists()
        rule.onNodeWithText("Отмена").performClick()

        rule.onNodeWithText("Song a").performTouchInput { longClick() }
        rule.onNodeWithText("Song c").performClick()
        rule.waitForIdle()
        assertEquals(setOf("a", "c"), env.vm.ui.value.selected)
        assertEquals(emptyList<String>(), env.player.calls)
    }

    /** Очередь, собранная нажатием, играет из файлов без сети настоящим ExoPlayer и листается вперёд и назад. */
    @Test fun tappedQueuePlaysFromFilesOfflineAndSkipsBothWays() {
        val env = storageEnv()
        runBlocking { env.vm.ui.first { it.loaded } }
        env.vm.play("b")
        val queue = env.player.state.value.queue
        val offline = object : NetworkMonitor {
            override val isOnline = MutableStateFlow(false)
            override val isWifi = MutableStateFlow(false)
        }
        val resolved = mutableListOf<String>()
        val resolver = object : StreamResolver {
            override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo {
                resolved += videoId
                error("сети нет")
            }
            override fun invalidate(videoId: String) {}
            override suspend fun diagnose(videoId: String): List<StreamAttempt> = emptyList()
        }
        val settings = FakeSettings()
        val cache = StreamCache(context)
        val access = StreamAccess(resolver, env.repo, offline, settings, cache)
        val factory = VolnaDataSourceFactory(context, OkHttpClient(), access, cache, TrafficMode(offline, settings))
        val player = TestExoPlayerBuilder(context).setMediaSourceFactory(factory.createMediaSourceFactory()).build()
        try {
            player.setMediaItems(queue.map(TrackMapper::toMediaItem), env.player.state.value.currentIndex, 0L)
            player.prepare()
            fun playsFromFile(id: String) {
                TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
                assertEquals(id, player.currentMediaItem?.mediaId)
                assertEquals(5000L, player.duration)
                assertNull(player.playerError)
            }
            playsFromFile("b")
            player.seekToNextMediaItem()
            playsFromFile("a")
            player.seekToPreviousMediaItem()
            playsFromFile("b")
            player.seekToPreviousMediaItem()
            playsFromFile("c")
            assertEquals(emptyList<String>(), resolved)
        } finally {
            player.release()
        }
    }
}
