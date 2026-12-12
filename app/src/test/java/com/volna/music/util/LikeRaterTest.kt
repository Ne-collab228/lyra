package com.volna.music.util

import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.ui.RecordingBus
import com.volna.music.ui.di.DemoMusicRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LikeRaterTest {
    private val track = Track("v1", "Song")

    private class Music(val delegate: MusicRepository = DemoMusicRepository()) : MusicRepository by delegate {
        val sent = mutableListOf<LikeStatus>()
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun rate(videoId: String, status: LikeStatus) {
            sent += status
            gate?.await()
            if (fail) throw IOException("boom")
        }
    }

    @Test fun eventEmittedOnlyAfterServerSuccess() = runTest {
        val music = Music().apply { gate = CompletableDeferred() }
        val bus = RecordingBus()
        val r = LikeRater(music, bus, backgroundScope)
        r.rate(track, LikeStatus.LIKE, LikeStatus.NONE, null)
        runCurrent()
        assertTrue("до ответа сервера события нет", bus.sent.isEmpty())
        music.gate!!.complete(Unit)
        runCurrent()
        assertEquals(1, bus.sent.size)
        assertTrue(bus.sent[0] is PlaybackEvent.Liked)
    }

    @Test fun failureEmitsNothingAndRollsBack() = runTest {
        val music = Music().apply { fail = true }
        val bus = RecordingBus()
        val r = LikeRater(music, bus, backgroundScope)
        var rolled: LikeStatus? = null
        r.rate(track, LikeStatus.DISLIKE, LikeStatus.LIKE, null) { to, _ -> rolled = to }
        runCurrent()
        assertTrue(bus.sent.isEmpty())
        assertEquals(LikeStatus.LIKE, rolled)
    }

    @Test fun requestsForSameTrackAreSerializedAndOnlyLatestStateIsSent() = runTest {
        val music = Music().apply { gate = CompletableDeferred() }
        val bus = RecordingBus()
        val r = LikeRater(music, bus, backgroundScope)
        r.rate(track, LikeStatus.LIKE, LikeStatus.NONE, null)
        runCurrent()                                   // LIKE уже «в полёте»
        r.rate(track, LikeStatus.NONE, LikeStatus.LIKE, null)
        r.rate(track, LikeStatus.LIKE, LikeStatus.NONE, null)
        r.rate(track, LikeStatus.NONE, LikeStatus.LIKE, null)
        runCurrent()
        assertEquals("второй запрос не стартует, пока идёт первый", listOf(LikeStatus.LIKE), music.sent)
        music.gate!!.complete(Unit)
        runCurrent()
        assertEquals("промежуточные состояния не отправляются, порядок сохранён", listOf(LikeStatus.LIKE, LikeStatus.NONE), music.sent)
        assertEquals(listOf("Liked", "Unliked"), bus.sent.map { it::class.simpleName })
    }

    @Test fun supersededRequestNeverSentEventsFollowServerState() = runTest {
        val music = Music().apply { gate = CompletableDeferred() }
        val bus = RecordingBus()
        val r = LikeRater(music, bus, backgroundScope)
        r.rate(track, LikeStatus.LIKE, LikeStatus.NONE, null)   // уходит
        runCurrent()
        r.rate(track, LikeStatus.NONE, LikeStatus.LIKE, null)   // ждёт
        music.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(LikeStatus.LIKE, LikeStatus.NONE), music.sent)
        assertEquals(listOf("Liked", "Unliked"), bus.sent.map { it::class.simpleName })
    }
}
