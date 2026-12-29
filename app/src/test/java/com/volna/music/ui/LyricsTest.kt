package com.volna.music.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.volna.music.domain.model.LyricLine
import com.volna.music.domain.model.Lyrics
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.LyricsView
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Построчный текст: нажатие на строку и слежение за позицией. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class LyricsTest {
    @get:Rule val rule = createComposeRule()

    private val lines = List(60) { LyricLine(it * 2_000L, "строка $it") }
    private val ready = LyricsUi.Ready(Lyrics("t", "LRCLIB", lines))
    private val seeks = mutableListOf<Long>()
    private var position by mutableLongStateOf(0L)

    private fun show() = rule.setContent { VolnaTheme { LyricsView(ready, position) { seeks += it } } }

    @Test fun tapOnLineSeeksToItsStart() {
        show()
        rule.onNodeWithText("строка 3").performClick()
        assertEquals(listOf(6_000L), seeks)
        rule.onNodeWithText("Источник: LRCLIB").assertExists()
    }

    @Test fun followsPositionPausesAfterManualScrollAndReturns() {
        show()
        position = 60_000
        rule.waitForIdle()
        rule.onNodeWithText("строка 30").assertExists()

        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("lyrics_lines").performTouchInput { swipeUp() }
        rule.mainClock.advanceTimeBy(1_000)
        position = 0
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("строка 0").assertDoesNotExist() // список не вырвали из рук

        rule.mainClock.advanceTimeBy(5_000)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("строка 0").assertExists()
    }

    @Test fun mouseWheelAlsoPausesFollowing() {
        show()
        position = 60_000
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("lyrics_lines").performMouseInput { scroll(300f) }
        rule.mainClock.advanceTimeBy(1_000)
        position = 0
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("строка 0").assertDoesNotExist()

        rule.mainClock.advanceTimeBy(5_000)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("строка 0").assertExists()
    }
}
