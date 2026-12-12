package com.volna.music.ui

import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlayerState
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.ui.di.DemoMusicRepository
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDislikeSkipTest {
    @get:Rule val main = MainDispatcherRule()
    private val track = Track("v1", "Song")

    private class Music : MusicRepository by DemoMusicRepository() {
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        override suspend fun rate(videoId: String, status: LikeStatus) { gate?.await(); if (fail) throw IOException("x") }
    }

    @Test fun dislikeOfCurrentSkipsImmediatelyBeforeServerAnswer() = runTest {
        val music = Music().apply { gate = CompletableDeferred() }
        val player = FakePlayer().also { it.set(PlayerState(current = track)) }
        val bus = RecordingBus()
        val c = UiCoordinator(music, FakeDownloads(), FakeSettings(), player, bus, this)
        c.rate(track, LikeStatus.DISLIKE)
        runCurrent()
        assertEquals("пропуск не ждёт ответа сети", listOf("skipDisliked:v1"), player.calls.filter { it.startsWith("skipDisliked") })
        assertTrue("событие ещё не отправлено", bus.sent.isEmpty())
        music.gate!!.complete(Unit)
        runCurrent()
        assertTrue(bus.sent.single() is PlaybackEvent.Disliked)
    }

    @Test fun dislikeFailureShowsErrorAndDoesNotReturnTrack() = runTest {
        val music = Music().apply { fail = true }
        val player = FakePlayer().also { it.set(PlayerState(current = track)) }
        val bus = RecordingBus()
        val c = UiCoordinator(music, FakeDownloads(), FakeSettings(), player, bus, this)
        val msgs = mutableListOf<String>()
        val job = backgroundScope.launch { c.messages.collect { msgs += it.text } }
        runCurrent()
        c.rate(track, LikeStatus.DISLIKE)
        runCurrent()
        assertEquals(listOf("skipDisliked:v1"), player.calls.filter { it.startsWith("skipDisliked") })
        assertTrue(bus.sent.isEmpty())
        assertEquals(LikeStatus.NONE, c.effectiveLike(track))
        assertTrue(msgs.single().startsWith("Не удалось сохранить оценку"))
        job.cancel()
    }
}
