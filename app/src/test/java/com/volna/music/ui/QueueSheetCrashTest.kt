package com.volna.music.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.screens.player.QueueSheet
import com.volna.music.ui.screens.player.QueueSheetContent
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Крэш «Очередь»: дубли videoId в истории/предстоящих волны и изменение очереди/индекса во время открытия. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class QueueSheetCrashTest {
    @get:Rule val rule = createComposeRule()

    private val t = DemoData.tracks

    private fun waveUi(played: List<com.volna.music.domain.model.Track>, upcoming: List<com.volna.music.domain.model.Track>, idx: Int = 2) =
        PlayerUi(
            track = t[0], isPlaying = true, queue = (played + t[0] + upcoming), currentIndex = idx,
            source = QueueSource.Wave(WaveSeed.MyWave), isWave = true, wavePlayed = played, waveUpcoming = upcoming,
        )

    @Test fun waveQueue_duplicateVideoIds_doNotCrash() {
        val ui = waveUi(played = listOf(t[1], t[2], t[1], t[1]), upcoming = listOf(t[3], t[3], t[4]))
        rule.setContent { VolnaTheme { QueueSheetContent(ui, {}, {}, { _, _ -> }, {}) } }
        rule.waitForIdle()
    }

    @Test fun plainQueue_duplicates_andShrinkingQueueWithStaleIndex() {
        var ui by mutableStateOf(PlayerUi(track = t[0], queue = listOf(t[0], t[1], t[0], t[1], t[0], t[2], t[3]), currentIndex = 6))
        rule.setContent { VolnaTheme { QueueSheetContent(ui, {}, {}, { _, _ -> }, {}, Modifier.fillMaxSize()) } }
        rule.waitForIdle()
        ui = ui.copy(queue = listOf(t[0], t[0]), currentIndex = 6) // индекс устарел
        rule.waitForIdle()
        ui = ui.copy(queue = emptyList(), currentIndex = -1)
        rule.waitForIdle()
        ui = ui.copy(queue = List(30) { t[it % 2] }, currentIndex = 29)
        rule.waitForIdle()
    }

    @Test fun sheetOpening_whileWaveQueueChanges_andScrolling() {
        var ui by mutableStateOf(waveUi(listOf(t[1], t[1]), listOf(t[2], t[2])))
        rule.setContent {
            VolnaTheme { QueueSheet(ui, {}, {}, { _, _ -> }, {}, {}) }
        }
        repeat(6) { i ->
            ui = waveUi(
                played = List(i + 2) { t[it % 2 + 1] }, upcoming = List(2 + i % 3) { t[3] }, idx = i,
            )
            rule.mainClock.advanceTimeBy(50)
        }
        rule.waitForIdle()
        rule.onAllNodes(androidx.compose.ui.test.isRoot()).onLast().performTouchInput { swipeUp() }
        ui = ui.copy(queue = emptyList(), currentIndex = 99, wavePlayed = emptyList(), waveUpcoming = emptyList())
        rule.waitForIdle()
    }
}
