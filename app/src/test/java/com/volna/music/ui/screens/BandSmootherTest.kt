package com.volna.music.ui.screens

import com.volna.music.domain.Bands
import com.volna.music.ui.screens.wave.BandSmoother
import org.junit.Assert.assertEquals
import org.junit.Test

class BandSmootherTest {
    private fun decayAfterOneSecond(hz: Int): Float {
        val s = BandSmoother()
        s.update(Bands(1f, 1f, 1f), 0f)
        var out = Bands(1f, 1f, 1f)
        repeat(hz) { out = s.update(Bands(0f, 0f, 0f), 1000f / hz) }
        return out.bass
    }

    @Test fun `decay does not depend on refresh rate`() {
        val at60 = decayAfterOneSecond(60)
        val at120 = decayAfterOneSecond(120)
        val at90 = decayAfterOneSecond(90)
        assertEquals(at60, at120, 0.01f)
        assertEquals(at60, at90, 0.01f)
    }

    @Test fun `zero dt keeps levels and long pause is capped`() {
        val s = BandSmoother()
        s.update(Bands(1f, 0.5f, 0.2f), 0f)
        val same = s.update(Bands(0f, 0f, 0f), 0f)
        assertEquals(1f, same.bass, 1e-6f)
        val capped = s.update(Bands(0f, 0f, 0f), 10_000f) // кадр после долгой паузы не должен обнулить сразу всё сверх допуска
        assertEquals(BandSmoother.gain(0.10f, 6f), 1f - capped.bass, 1e-4f)
    }
}
