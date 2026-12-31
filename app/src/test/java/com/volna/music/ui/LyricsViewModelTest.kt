package com.volna.music.ui

import java.io.IOException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import com.volna.music.domain.model.LyricLine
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
        override fun lyrics(track: Track): Flow<Lyrics?> = flow {
            asked += track
            emit(withContext(NonCancellable) { answers.getOrPut(track.videoId) { CompletableDeferred() }.await() })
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

    @Test fun transientFailureKeepsPlainTextAndAsksAgainOnReopen() = runTest {
        val plain = Lyrics("обычный")
        val synced = Lyrics("обычный", "LRCLIB", listOf(LyricLine(1_000, "обычный")))
        var calls = 0
        val music = object : MusicRepository by DemoMusicRepository() {
            override fun lyrics(track: Track): Flow<Lyrics?> = flow {
                calls++
                emit(plain)
                if (calls == 1) throw IOException("429")
                emit(synced)
            }
        }
        val player = FakePlayer().also { it.set(PlayerState(current = Track("a", "A"), durationMs = 100_000)) }
        val coordinator = UiCoordinator(music, FakeDownloads(), FakeSettings(), player, RecordingBus(), backgroundScope)
        val vm = PlayerViewModel(player, FakeWave(), music, FakeDownloads(), coordinator, SleepTimer(backgroundScope))
        vm.ui.onEach { }.launchIn(backgroundScope)
        val seen = mutableListOf<LyricsUi>()
        vm.lyrics.onEach { seen += it }.launchIn(backgroundScope)
        runCurrent()
        vm.loadLyrics()
        runCurrent()
        assertEquals(LyricsUi.Ready(plain, "a"), vm.lyrics.value)
        seen.clear()
        vm.loadLyrics() // повторное открытие
        runCurrent()
        assertEquals(2, calls)
        assertEquals("без заглушки: одна замена", listOf<LyricsUi>(LyricsUi.Ready(synced, "a")), seen)
        vm.loadLyrics() // успех окончателен
        runCurrent()
        assertEquals(2, calls)
    }

    @Test fun asksAgainWhenTheRealLengthTurnsOutDifferent() = runTest {
        val asked = mutableListOf<Long?>()
        val music = object : MusicRepository by DemoMusicRepository() {
            override fun lyrics(track: Track): Flow<Lyrics?> = flow {
                asked += track.durationMs
                emit(Lyrics("текст ${track.durationMs}"))
            }
        }
        val track = Track("a", "A", durationMs = 141_000)
        val player = FakePlayer().also { it.set(PlayerState(current = track, durationMs = 141_000)) }
        val coordinator = UiCoordinator(music, FakeDownloads(), FakeSettings(), player, RecordingBus(), backgroundScope)
        val vm = PlayerViewModel(player, FakeWave(), music, FakeDownloads(), coordinator, SleepTimer(backgroundScope))
        vm.ui.onEach { }.launchIn(backgroundScope)
        runCurrent()
        vm.loadLyrics()
        runCurrent()
        player.set(PlayerState(current = track, durationMs = 143_000)) // в пределах трёх секунд
        runCurrent()
        assertEquals(listOf<Long?>(141_000L), asked)
        player.set(PlayerState(current = track.copy(durationMs = 329_000), durationMs = 329_000))
        runCurrent()
        assertEquals(listOf<Long?>(141_000L, 329_000L), asked)
        assertEquals(LyricsUi.Ready(Lyrics("текст 329000"), "a"), vm.lyrics.value)
        vm.loadLyrics() // повторное открытие ничего не спрашивает
        runCurrent()
        assertEquals(2, asked.size)
    }
}
