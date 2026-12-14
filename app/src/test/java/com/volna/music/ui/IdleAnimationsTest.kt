package com.volna.music.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.volna.music.ui.components.PlayingBars
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** На паузе бесконечных анимаций нет: Compose достигает idle (иначе waitForIdle упёрся бы в таймаут). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class IdleAnimationsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun pausedPlayingBarsLeaveNoInfiniteAnimation() {
        var playing by mutableStateOf(false)
        rule.setContent { VolnaTheme { PlayingBars(playing) } }
        rule.waitForIdle() // на паузе с самого начала — idle
        playing = true
        rule.mainClock.advanceTimeBy(1_000)
        playing = false
        rule.mainClock.advanceTimeBy(1_000) // эквалайзер опустился в покой
        rule.waitForIdle() // бесконечный переход должен быть снят
    }
}
