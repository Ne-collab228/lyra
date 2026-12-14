package com.volna.music.ui

import androidx.compose.animation.core.Animatable
import com.volna.music.ui.screens.home.WaveReaction
import com.volna.music.ui.screens.home.playWaveReaction
import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Кадры не приходят никогда: анимация застывает на промежуточном значении, как при смене трека посреди неё. */
private object StuckFrameClock : MonotonicFrameClock {
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WaveReactionResetTest {
    @Test fun cancelledReactionResetsPulseAndReaction() = runTest(UnconfinedTestDispatcher()) {
        val pulse = Animatable(0f)
        var reaction: WaveReaction? = null
        val job = launch(StuckFrameClock) { playWaveReaction(pulse, WaveReaction.Like) { reaction = it } }
        assertEquals(WaveReaction.Like, reaction)
        assertEquals(1f, pulse.value, 0f)
        job.cancel() // трек сменился на полпути анимации
        job.join()
        assertEquals(0f, pulse.value, 0f)
        assertNull(reaction)
    }
}
