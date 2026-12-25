package com.volna.music.ui

import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerState
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.Track
import com.volna.music.player.SleepTimer
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.PlayerViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private class Music : MusicRepository by DemoMusicRepository() {
        val answers = HashMap<String, CompletableDeferred<Lyrics?>>()
        val asked = mutableListOf<Track>()

        // NonCancellable: даже если источник не отменяется и отвечает поздно, ответ не должен попасть к новому треку.
        override suspend fun lyrics(track: Track): Lyrics? {
            asked += track
            return withContext(NonCancellable) { answers.getOrPut(track.videoId) { CompletableDeferred() }.await() }
        }
    }

    @Test fun lateAnswerForPreviousTrackIsDropped() = runTest {
        val music = Music()
        val player = FakePlayer().also { it.set(PlayerState(current = Track("a", "A"), durationMs = 100_000)) }
        val coordinator = UiCoordinator(music, FakeDownloads(), FakeSettings(), player, RecordingBus(), backgroundScope)
        val vm = PlayerViewModel(player, FakeWave(), music, FakeDownloads(), coordinator, SleepTimer(backgroundScope))
        vm.ui.onEach { }.launchIn(backgroundScope)
        runCurrent()
        vm.loadLyrics()
        player.set(PlayerState(current = Track("b", "B"), durationMs = 120_000))
        runCurrent()
        vm.loadLyrics()
        music.answers.getValue("b").complete(Lyrics("текст B"))
        runCurrent()
        music.answers.getValue("a").complete(Lyrics("текст A"))
        runCurrent()
        assertEquals(LyricsUi.Ready(Lyrics("текст B"), "b"), vm.lyrics.value)
        assertEquals(listOf(100_000L, 120_000L), music.asked.map { it.durationMs })
    }
}
