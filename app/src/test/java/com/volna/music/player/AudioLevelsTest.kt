package com.volna.music.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.volna.music.domain.Bands
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AudioLevelsTest {
    private val rate = 44_100

    private fun sine(freq: Double, amp: Double = 0.5): FloatArray =
        FloatArray(SpectrumAnalyzer.SIZE) { (amp * sin(2 * PI * freq * it / rate)).toFloat() }

    private fun run(window: FloatArray, frames: Int = 30): Bands {
        val a = SpectrumAnalyzer(rate)
        var b = Bands.Silent
        repeat(frames) { b = a.process(window) }
        return b
    }

    @Test fun bass_sine_dominates_bass() {
        val b = run(sine(60.0))
        assertTrue("$b", b.bass > 0.8f && b.mid < 0.1f && b.treble < 0.1f)
    }

    @Test fun mid_sine_dominates_mid() {
        val b = run(sine(1000.0))
        assertTrue("$b", b.mid > 0.8f && b.bass < 0.1f && b.treble < 0.1f)
    }

    @Test fun treble_sine_dominates_treble() {
        val b = run(sine(6000.0))
        assertTrue("$b", b.treble > 0.8f && b.bass < 0.1f && b.mid < 0.1f)
    }

    @Test fun quiet_track_still_animates() {
        val b = run(sine(60.0, 0.01))
        assertTrue("$b", b.bass > 0.8f)
    }

    @Test fun silence_is_near_zero() {
        val a = SpectrumAnalyzer(rate)
        repeat(10) { a.process(sine(1000.0)) }
        var b = Bands.Silent
        repeat(60) { b = a.process(FloatArray(SpectrumAnalyzer.SIZE)) }
        assertTrue("$b", b.isSilent)
        assertEquals(0f, SpectrumAnalyzer(rate).processSilence().bass, 0f)
    }

    @Test fun processor_is_passthrough_and_records_when_enabled() {
        val p = LevelsAudioProcessor()
        p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        p.enabled = true
        val bb = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until 4096 * 2) bb.putShort((8000 * sin(2 * PI * 1000 * (i / 2) / rate)).toInt().toShort())
        bb.flip()
        val input = ByteArray(bb.remaining()).also { bb.duplicate().get(it) }
        p.queueInput(bb)
        val out = p.output
        val got = ByteArray(out.remaining()).also { out.get(it) }
        assertArrayEquals(input, got)
        assertEquals(4096L, p.written)
        val win = FloatArray(SpectrumAnalyzer.SIZE)
        assertTrue(p.snapshot(win))
        val a = SpectrumAnalyzer(rate)
        var b = Bands.Silent
        repeat(20) { b = a.process(win) }
        assertTrue("$b", b.mid > 0.8f && b.bass < 0.1f)
    }

    @Test fun disabled_processor_records_nothing_but_passes_through() {
        val p = LevelsAudioProcessor()
        p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        val src = ByteArray(2048) { it.toByte() }
        p.queueInput(ByteBuffer.wrap(src))
        val out = p.output
        assertArrayEquals(src, ByteArray(out.remaining()).also { out.get(it) })
        assertEquals(0L, p.written)
    }
}
