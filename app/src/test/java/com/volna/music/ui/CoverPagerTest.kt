package com.volna.music.ui

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.volna.music.domain.*
import com.volna.music.ui.di.DemoData
import com.volna.music.ui.screens.player.CoverPager
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.theme.VolnaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Регресс: обложка не должна застревать между страницами, если очередь волны меняется во время анимации смены трека. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class CoverPagerTest {
    @get:Rule val rule = createComposeRule()
    private val t = DemoData.tracks

    private fun ui(queue: List<com.volna.music.domain.model.Track>, index: Int) =
        PlayerUi(track = queue[index], isPlaying = true, queue = queue, currentIndex = index, isWave = true, source = QueueSource.Wave(WaveSeed.MyWave))

    private fun run(stepMs: Long, change: (List<com.volna.music.domain.model.Track>) -> Pair<List<com.volna.music.domain.model.Track>, Int>) {
        val q0 = listOf(t[0], t[1], t[2], t[3], t[4])
        val state = mutableStateOf(ui(q0, 1))
        var pager: PagerState? = null
        val skips = mutableListOf<Int>()
        var nexts = 0
        rule.setContent {
            VolnaTheme { CoverPager(state.value, { skips += it }, { nexts++ }, {}, { pager = it }) }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { state.value = ui(q0, 2); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }                 // трек сменился: пошла анимация
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        rule.mainClock.advanceTimeBy(stepMs)
        val (q1, i1) = change(q0)
        rule.runOnIdle { state.value = ui(q1, i1); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }                // очередь волны изменилась посреди анимации
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val p = pager!!
        assertEquals("обложка застряла между страницами", 0f, p.currentPageOffsetFraction, 0.001f)
        assertEquals(i1, p.currentPage)
        assertEquals("программная прокрутка не должна переключать трек", emptyList<Int>(), skips)
        assertEquals(0, nexts)
    }

    @Test fun queueGrowsDuringAnimation() = run(60) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueGrowsLater() = run(110) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueGrows150() = run(150) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueGrows200() = run(200) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueGrows260() = run(260) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueGrows330() = run(330) { q -> (q + listOf(t[5], t[6])) to 2 }
    @Test fun queueHeadTrimmedDuringAnimation() = run(80) { q -> q.drop(1) + listOf(t[5]) to 1 }

    @Test fun userSwipeSwitchesTrack() {
        val skips = mutableListOf<Int>()
        rule.setContent {
            VolnaTheme { CoverPager(ui(listOf(t[0], t[1], t[2], t[3], t[4]), 1), { skips += it }, { }, {}) }
        }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(listOf(2), skips)
    }
}
