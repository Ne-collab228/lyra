package com.volna.music.player

import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import com.volna.music.player.source.BufferPolicy
import com.volna.music.player.source.BufferPolicy.Mode
import com.volna.music.player.source.VolnaLoadControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferPolicyTest {
    private val mobileSaver = Mode(wifi = false, saver = true)
    private val mobileFree = Mode(wifi = false, saver = false)
    private val wifi = Mode(wifi = true, saver = true)

    @Test fun `mobile with saver is strictly 15 s, wifi and unsaved mobile are 45 s`() {
        assertEquals(15_000, BufferPolicy.maxBufferMs(mobileSaver, waveEarly = false))
        assertEquals(45_000, BufferPolicy.maxBufferMs(wifi, false))
        // экономия выключена — на мобильной как на Wi-Fi
        assertEquals(45_000, BufferPolicy.maxBufferMs(mobileFree, false))
    }

    @Test fun `wave early window is minimal and never above the normal limit`() {
        assertTrue(BufferPolicy.maxBufferMs(mobileSaver, true) < BufferPolicy.maxBufferMs(mobileSaver, false))
        assertTrue(BufferPolicy.maxBufferMs(wifi, true) < BufferPolicy.maxBufferMs(wifi, false))
        assertTrue(BufferPolicy.maxBufferMs(mobileSaver, true) <= BufferPolicy.maxBufferMs(wifi, true))
    }

    @Test fun `first range chunk is small and later chunks follow seconds not megabytes`() {
        val bps = 16_000L // 128 кбит/с
        val max = 10L * 1024 * 1024
        val first = BufferPolicy.chunkBytes(mobileSaver, 0, bps, max)
        val second = BufferPolicy.chunkBytes(mobileSaver, 1, bps, max)
        assertTrue("первый кусок $first", first <= 256 * 1024)
        assertTrue("второй кусок $second", second <= 512 * 1024)
        assertTrue(BufferPolicy.chunkBytes(wifi, 1, bps, max) >= second)
        // верхняя граница — прежний размер куска
        assertEquals(1000L, BufferPolicy.chunkBytes(wifi, 5, bps, 1000L))
        // высокий битрейт масштабирует кусок
        assertTrue(BufferPolicy.chunkBytes(mobileSaver, 1, 64_000, max) > second)
    }

    @Test fun `bytes per second estimate`() {
        assertEquals(16_000, BufferPolicy.bytesPerSecond(128_000, null, null))
        assertEquals(16_000, BufferPolicy.bytesPerSecond(0, 3_840_000, 240_000))
        assertEquals(BufferPolicy.FALLBACK_BYTES_PER_SECOND, BufferPolicy.bytesPerSecond(0, null, null))
    }

    @Test fun `head prefetch is a few seconds, smaller on mobile`() {
        val m = BufferPolicy.headPrefetchBytes(mobileSaver, 16_000)
        val w = BufferPolicy.headPrefetchBytes(wifi, 16_000)
        assertTrue(m < w)
        assertTrue("мобильная: $m", m <= 200 * 1024)
    }

    // ───── LoadControl ─────

    /** Как в плеере: ExoPlayer вызывает onPrepared до решений о загрузке (делегат DefaultLoadControl ведёт состояние по playerId). */
    private fun VolnaLoadControl.prepared() = also { it.onPrepared(PlayerId.UNSET) }

    private fun params(posMs: Long, bufferedMs: Long, rebuffering: Boolean = false) = LoadControl.Parameters(
        PlayerId.UNSET, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), posMs * 1000, bufferedMs * 1000, 1f, true, rebuffering, 0L, 0L,
    )

    @Test fun `load control follows network changes on the fly`() {
        var mode = mobileSaver
        val lc = VolnaLoadControl(mode = { mode }).prepared()
        assertTrue(lc.shouldContinueLoading(params(20_000, 14_000)))
        assertFalse(lc.shouldContinueLoading(params(20_000, 15_000)))
        mode = wifi // переключились на Wi-Fi посреди трека
        assertTrue(lc.shouldContinueLoading(params(20_000, 30_000)))
        assertFalse(lc.shouldContinueLoading(params(20_000, 45_000)))
        mode = mobileSaver
        assertFalse(lc.shouldContinueLoading(params(20_000, 30_000)))
        mode = mobileFree // экономия выключена
        assertTrue(lc.shouldContinueLoading(params(20_000, 30_000)))
    }

    @Test fun `wave tracks keep a minimal buffer for the first seconds only`() {
        val lc = VolnaLoadControl(mode = { mobileSaver }, waveActive = { true }).prepared()
        assertFalse(lc.shouldContinueLoading(params(2_000, 5_000)))   // начало трека в волне: 5 с хватает
        assertTrue(lc.shouldContinueLoading(params(2_000, 4_000)))
        assertTrue(lc.shouldContinueLoading(params(13_000, 5_000)))   // после ~12 с — лимит 15 с
        assertFalse(lc.shouldContinueLoading(params(13_000, 15_000)))
        val notWave = VolnaLoadControl(mode = { mobileSaver }, waveActive = { false }).prepared()
        assertTrue(notWave.shouldContinueLoading(params(2_000, 10_000)))
    }

    @Test fun `next track is preloaded only a few seconds beyond the end of the current one`() {
        val lc = VolnaLoadControl(mode = { mobileSaver }).prepared()
        // до начала следующего 8 с; буфер всего 8 с = у следующего 0 с
        assertTrue(lc.shouldContinueLoading(params(-8_000, 8_000)))
        // у следующего уже 6 с (буфер 14 с при остатке текущего 8 с) — хватит
        assertFalse(lc.shouldContinueLoading(params(-8_000, 14_000)))
        assertTrue(VolnaLoadControl(mode = { wifi }).prepared().shouldContinueLoading(params(-8_000, 14_000)))
    }

    @Test fun `rebuffering always refills at least to the rebuffer threshold`() {
        val lc = VolnaLoadControl(mode = { mobileSaver }, waveActive = { true }).prepared()
        assertTrue(lc.shouldContinueLoading(params(1_000, 1_000, rebuffering = true)))
    }

    @Test fun `preloading the next track follows our policy, not the delegate 60 s`() {
        val lc = VolnaLoadControl({ mobileSaver })
        val pid = PlayerId.UNSET
        val period = MediaSource.MediaPeriodId(Any())
        val cap = BufferPolicy.toUs(BufferPolicy.nextPreloadMs(mobileSaver))
        assertTrue(lc.shouldContinuePreloading(pid, Timeline.EMPTY, period, cap - 1))
        assertFalse(lc.shouldContinuePreloading(pid, Timeline.EMPTY, period, cap + 1))
        // на Wi-Fi лимит больше
        val wifiLc = VolnaLoadControl({ wifi })
        assertTrue(wifiLc.shouldContinuePreloading(pid, Timeline.EMPTY, period, cap + 1))
        assertFalse(wifiLc.shouldContinuePreloading(pid, Timeline.EMPTY, period, BufferPolicy.toUs(BufferPolicy.nextPreloadMs(wifi)) + 1))
    }
}
