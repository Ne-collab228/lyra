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

    // ───────── синхронизация по идентичности текущего трека ─────────

    private fun keyOf(tr: com.volna.music.domain.model.Track) = "${tr.videoId}#1"

    /** Ключ страницы, на которой сейчас стоит pager (после doводки). */
    private fun settledKey(pager: PagerState) =
        pager.layoutInfo.visiblePagesInfo.first { it.index == pager.currentPage }.key

    private fun setPager(state: androidx.compose.runtime.MutableState<PlayerUi>, skips: MutableList<Int>, nexts: IntArray): Array<PagerState?> {
        val holder = arrayOfNulls<PagerState>(1)
        rule.setContent { VolnaTheme { CoverPager(state.value, { skips += it }, { nexts[0]++ }, {}, { holder[0] = it }) } }
        rule.waitForIdle()
        return holder
    }

    private fun push(state: androidx.compose.runtime.MutableState<PlayerUi>, u: PlayerUi) {
        rule.runOnIdle { state.value = u; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
    }

    /** Волна: история обрезана спереди, очередь дописана — индекс и размер те же, трек другой. */
    @Test fun currentTrackChangesWithSameIndexAndSize() {
        val q0 = listOf(t[0], t[1], t[2], t[3], t[4])
        val q1 = listOf(t[1], t[2], t[3], t[4], t[5])
        val state = mutableStateOf(ui(q0, 2))
        val skips = mutableListOf<Int>(); val nexts = intArrayOf(0)
        val h = setPager(state, skips, nexts)
        push(state, ui(q1, 2))
        rule.waitForIdle()
        val p = h[0]!!
        assertEquals(0f, p.currentPageOffsetFraction, 0.001f)
        assertEquals(2, p.currentPage)
        assertEquals("обложка должна показывать новый текущий трек", keyOf(t[3]), settledKey(p))
        assertEquals(emptyList<Int>(), skips); assertEquals(0, nexts[0])
    }

    @Test fun queueReplacedEntirely() {
        val q0 = listOf(t[0], t[1], t[2], t[3], t[4])
        val q1 = listOf(t[10], t[11], t[12], t[13], t[14])
        val state = mutableStateOf(ui(q0, 2))
        val skips = mutableListOf<Int>(); val nexts = intArrayOf(0)
        val h = setPager(state, skips, nexts)
        push(state, ui(q1, 2))
        rule.waitForIdle()
        val p = h[0]!!
        assertEquals(0f, p.currentPageOffsetFraction, 0.001f)
        assertEquals(keyOf(t[12]), settledKey(p))
        assertEquals(emptyList<Int>(), skips); assertEquals(0, nexts[0])
        // и в другое место очереди, с другим размером
        val q2 = listOf(t[20], t[21], t[22])
        push(state, ui(q2, 0))
        rule.waitForIdle()
        assertEquals(keyOf(t[20]), settledKey(p))
        assertEquals(0f, p.currentPageOffsetFraction, 0.001f)
    }

    /** Быстрые «следующий» подряд: каждое нажатие сдвигает окно волны (индекс не меняется), в конце — последний трек. */
    @Test fun rapidNextPresses() {
        val all = (0..14).map { t[it] }
        fun window(shift: Int) = all.subList(shift, shift + 5)
        val state = mutableStateOf(ui(window(0), 2))
        val skips = mutableListOf<Int>(); val nexts = intArrayOf(0)
        val h = setPager(state, skips, nexts)
        rule.mainClock.autoAdvance = false
        for (shift in 1..6) {
            push(state, ui(window(shift), 2))
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            rule.mainClock.advanceTimeBy(40)
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val p = h[0]!!
        assertEquals(0f, p.currentPageOffsetFraction, 0.001f)
        assertEquals(2, p.currentPage)
        assertEquals(keyOf(all[8]), settledKey(p))
        assertEquals(emptyList<Int>(), skips); assertEquals(0, nexts[0])
    }

    /** Один и тот же трек дважды в очереди: страница соответствует именно текущему вхождению. */
    @Test fun duplicateVideoIdOccurrence() {
        val q = listOf(t[0], t[1], t[0], t[2])
        val state = mutableStateOf(ui(q, 0))
        val skips = mutableListOf<Int>(); val nexts = intArrayOf(0)
        val h = setPager(state, skips, nexts)
        push(state, ui(q, 2))
        rule.waitForIdle()
        assertEquals("${t[0].videoId}#2", settledKey(h[0]!!))
        assertEquals(emptyList<Int>(), skips)
    }
}
