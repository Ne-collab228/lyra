package com.volna.music.ui

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoordinatorTest {
    @get:Rule val main = MainDispatcherRule()

    private val track = Track("v1", "Song", listOf(ArtistRef("a", "Artist")))

    private class Env(settings: AppSettings, scope: TestScope, music: MusicRepository) {
        val downloads = FakeDownloads()
        val bus = RecordingBus()
        val player = FakePlayer()
        val settings = FakeSettings(settings)
        val coordinator = UiCoordinator(music, downloads, this.settings, player, bus, scope)
    }

    private class FailingMusic : MusicRepository by DemoMusicRepository() {
        override suspend fun rate(videoId: String, status: LikeStatus) { throw NotLoggedInException() }
    }

    @Test fun downloadAsksQualityWhenSettingIsAsk() = runTest {
        val env = Env(AppSettings(downloadQuality = null), this, DemoMusicRepository())
        env.coordinator.download(listOf(track), "Song")
        assertNotNull(env.coordinator.downloadPrompt.value)
        assertTrue(env.downloads.requests.isEmpty())
        env.coordinator.confirmDownload(AudioQuality.MAX)
        advanceUntilIdle()
        assertNull(env.coordinator.downloadPrompt.value)
        assertEquals(AudioQuality.MAX, env.downloads.requests.single().second)
    }

    @Test fun downloadStartsImmediatelyWithConfiguredQuality() = runTest {
        val env = Env(AppSettings(downloadQuality = AudioQuality.HIGH), this, DemoMusicRepository())
        env.coordinator.download(listOf(track))
        advanceUntilIdle()
        assertNull(env.coordinator.downloadPrompt.value)
        assertEquals(null, env.downloads.requests.single().second)
    }

    @Test fun likeIsOptimisticAndEmitsEvent() = runTest {
        val env = Env(AppSettings(), this, DemoMusicRepository().apply { latencyMs = 0 })
        env.coordinator.rate(track, LikeStatus.LIKE)
        assertEquals(LikeStatus.LIKE, env.coordinator.effectiveLike(track))
        assertTrue(env.bus.sent.isEmpty()) // событие — только после ответа сервера
        advanceUntilIdle()
        assertTrue(env.bus.sent.single() is PlaybackEvent.Liked)
        assertEquals(LikeStatus.LIKE, env.coordinator.effectiveLike(track))
    }

    @Test fun likeRollsBackOnFailure() = runTest {
        val env = Env(AppSettings(), this, FailingMusic())
        env.coordinator.rate(track, LikeStatus.LIKE)
        advanceUntilIdle()
        assertEquals(LikeStatus.NONE, env.coordinator.effectiveLike(track))
        assertTrue("волна не должна получать Liked при ошибке", env.bus.sent.isEmpty())
    }

    @Test fun toggleLikeUnlikesAndEmitsUnliked() = runTest {
        val env = Env(AppSettings(), this, DemoMusicRepository().apply { latencyMs = 0 })
        env.coordinator.toggleLike(track)
        advanceUntilIdle()
        env.coordinator.toggleLike(track)
        advanceUntilIdle()
        assertEquals(listOf("Liked", "Unliked"), env.bus.sent.map { it::class.simpleName })
    }

    @Test fun rapidToggleDoesNotEmitStaleEvent() = runTest {
        val env = Env(AppSettings(), this, DemoMusicRepository().apply { latencyMs = 0 })
        env.coordinator.toggleLike(track)
        env.coordinator.toggleLike(track)
        advanceUntilIdle()
        assertEquals(LikeStatus.NONE, env.coordinator.effectiveLike(track))
        assertTrue(env.bus.sent.none { it is PlaybackEvent.Liked })
    }

    @Test fun likeDoesNotDownloadByItself() = runTest {
        // Автоскачивание лайков — забота DownloadRepository (подписка на шину), координатор не дублирует.
        val env = Env(AppSettings(autoDownloadLiked = true), this, DemoMusicRepository().apply { latencyMs = 0 })
        env.coordinator.rate(track, LikeStatus.LIKE)
        advanceUntilIdle()
        assertEquals(0, env.downloads.requests.size)
    }
}
