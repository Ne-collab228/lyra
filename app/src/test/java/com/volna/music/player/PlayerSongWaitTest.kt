package com.volna.music.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.volna.music.data.likes.LikeStateStore
import com.volna.music.data.likes.LikeStatusResolver
import com.volna.music.data.stats.StatsDatabase
import com.volna.music.data.stats.StatsRecorder
import com.volna.music.data.stats.TrackTagsProvider
import com.volna.music.domain.ArtistCatalogCache
import com.volna.music.domain.ClipSongs
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackReporter
import com.volna.music.domain.QueueSource
import com.volna.music.domain.RepeatMode
import com.volna.music.domain.StreamAttempt
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.model.AlbumRef
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.Track
import com.volna.music.domain.playingSong
import com.volna.music.player.source.StreamAccess
import com.volna.music.player.source.StreamCache
import com.volna.music.player.source.TrafficMode
import com.volna.music.player.source.VolnaDataSourceFactory
import com.volna.music.ui.FakeAuth
import com.volna.music.ui.FakeDownloads
import com.volna.music.ui.FakeSettings
import com.volna.music.ui.FakeWave
import com.volna.music.ui.RecordingBus
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.util.LikeRater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Нажат клип из выпуска, а песня ещё не известна: настоящий [PlayerControllerImpl] с настоящим ExoPlayer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerSongWaitTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val bus = RecordingBus()
    private var answer = CompletableDeferred<Unit>()

    @After fun tearDown() = scope.cancel()

    private fun clip(i: Int) = Track("clip$i", "Трек $i", album = AlbumRef("al", "Альбом"), durationMs = 100_000, isVideo = true)

    private fun controller(): PlayerControllerImpl {
        val music = object : MusicRepository by DemoMusicRepository() {
            override suspend fun songFor(track: Track): Track {
                answer.await()
                return track.playingSong(track.copy(videoId = "song-" + track.videoId, isVideo = false))
            }
        }
        val downloads = FakeDownloads()
        val settings = FakeSettings()
        val network = object : NetworkMonitor {
            override val isOnline = MutableStateFlow(true)
            override val isWifi = MutableStateFlow(true)
        }
        // ссылка не приходит никогда: важна только очередь
        val resolver = object : StreamResolver {
            override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo = awaitCancellation()
            override suspend fun prefetch(videoId: String, quality: AudioQuality) = Unit
            override fun invalidate(videoId: String) {}
            override suspend fun diagnose(videoId: String): List<StreamAttempt> = emptyList()
        }
        val reporter = object : PlaybackReporter {
            override suspend fun reportStart(videoId: String) {}
            override suspend fun reportProgress(videoId: String, positionMs: Long) {}
            override suspend fun reportEnd(videoId: String, positionMs: Long) {}
        }
        val cache = StreamCache(context)
        val factory = VolnaDataSourceFactory(
            context, OkHttpClient(), StreamAccess(resolver, downloads, network, settings, cache), cache, TrafficMode(network, settings),
        )
        val likes = LikeStateStore.forTest()
        val db = Room.inMemoryDatabaseBuilder(context, StatsDatabase::class.java).allowMainThreadQueries().build()
        val stats = StatsRecorder(
            db.dao(), object : TrackTagsProvider { override suspend fun tagsFor(videoId: String) = emptyList<String>() }, bus, downloads, scope,
        )
        // служба с MediaSession здесь не нужна, а Robolectric подключает к ней с пустым именем
        shadowOf(context as android.app.Application).declareComponentUnbindable(
            android.content.ComponentName(context, PlaybackService::class.java),
        )
        return PlayerControllerImpl(
            context, scope, factory, FakeWave(), music, bus, downloads, network, settings, reporter, resolver,
            SleepTimer(scope), Json, LikeRater(music, bus, scope, likes), likes, LikeStatusResolver(music, likes, FakeAuth(), scope),
            stats, LevelsAudioProcessor(), ClipSongs(music, ArtistCatalogCache()),
        )
    }

    private fun idle() = repeat(10) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }

    @Test fun theTappedSongPlaysInEveryModeAndPlace() {
        val player = controller()
        idle()
        for (at in listOf(0, 2, 4)) for (shuffle in listOf(false, true)) for (repeat in RepeatMode.entries) {
            answer = CompletableDeferred()
            player.setShuffle(shuffle)
            player.setRepeat(repeat)
            bus.sent.clear()
            player.playQueue(List(5, ::clip), at, QueueSource.Other)
            idle()
            val where = "номер $at, перемешивание $shuffle, повтор $repeat"
            assertEquals(where, "clip$at", player.state.value.current?.videoId)
            assertTrue(where, player.state.value.isBuffering && !player.state.value.isPlaying)
            answer.complete(Unit)
            idle()
            val state = player.state.value
            assertEquals(where, "song-clip$at", state.current?.videoId)
            assertEquals(where, at, state.currentIndex)
            assertEquals(where, 0L, state.positionMs)
            assertEquals(where, shuffle, state.shuffle)
            assertEquals(where, repeat, state.repeat)
            assertTrue(where, player.sessionPlayer.playWhenReady)
            assertEquals(where, "song-clip$at", player.sessionPlayer.currentMediaItem?.mediaId)
            assertFalse(where, bus.sent.any { it is PlaybackEvent.Skipped })
        }
    }

    @Test fun anyPauseWhileWaitingCancelsTheAutoStart() {
        val player = controller()
        idle()
        val pauses = linkedMapOf<String, () -> Unit>(
            "уведомление" to { player.sessionPlayer.pause() },
            "playWhenReady из сессии" to { player.sessionPlayer.playWhenReady = false },
            "кнопка в приложении" to { player.togglePlayPause() },
            "клавиша гарнитуры" to { assertTrue(player.toggleWhileWaiting()) },
            "отключение наушников" to {
                context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
                repeat(20) { idle() }
            },
            "таймер сна" to { player.sleepTimer.start(1L); Thread.sleep(30); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)) },
            "остановка службы" to { player.pauseForServiceStop() },
        )
        for ((what, pause) in pauses) {
            answer = CompletableDeferred()
            player.playQueue(List(3, ::clip), 1, QueueSource.Other)
            idle()
            assertTrue(what, player.sessionPlayer.playWhenReady)
            pause()
            idle()
            assertFalse("$what: сразу", player.sessionPlayer.playWhenReady)
            answer.complete(Unit)
            idle()
            assertEquals(what, "song-clip1", player.state.value.current?.videoId)
            assertFalse("$what: после ответа", player.sessionPlayer.playWhenReady)
        }
        // «играть» из сессии (media3 сначала зовёт prepare): клип не открывается, после ответа играет песня
        answer = CompletableDeferred()
        player.playQueue(List(3, ::clip), 1, QueueSource.Other)
        player.sessionPlayer.pause()
        player.sessionPlayer.prepare()
        player.sessionPlayer.play()
        idle()
        assertEquals(androidx.media3.common.Player.STATE_IDLE, player.sessionPlayer.playbackState)
        answer.complete(Unit)
        idle()
        assertTrue(player.sessionPlayer.playWhenReady)
        assertEquals("song-clip1", player.sessionPlayer.currentMediaItem?.mediaId)
    }
}
