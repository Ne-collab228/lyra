package com.volna.music.data.stream

import com.volna.music.domain.ClipSegment
import com.volna.music.domain.ClipStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Расчёт сдвига клипа на синтетическом звуке: случайные ноты и удары, у каждого зерна своя «запись». */
class ClipAlignTest {
    private val rate = 16_000

    private fun music(seed: Int, seconds: Int): FloatArray {
        val random = Random(seed)
        val out = FloatArray(seconds * rate)
        var at = 0
        while (at < out.size) {
            val length = random.nextInt(rate / 8, rate / 2)
            val freq = 100.0 + random.nextDouble() * 2_500
            val drum = random.nextInt(3) == 0
            for (i in 0 until minOf(length, out.size - at)) {
                val fade = 1f - i.toFloat() / length
                out[at + i] = (0.3 * fade * sin(2 * PI * freq * i / rate)).toFloat() +
                    if (drum && i < rate / 20) random.nextFloat() * 0.4f - 0.2f else 0f
            }
            at += length
        }
        return out
    }

    private fun part(x: FloatArray, fromSec: Double, toSec: Double) = x.copyOfRange((fromSec * rate).toInt(), (toSec * rate).toInt())

    private fun join(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private fun print(x: FloatArray, sampleRate: Int = rate): AudioPrint {
        val builder = AudioPrintBuilder(sampleRate)
        // кусками, как отдаёт декодер
        var at = 0
        while (at < x.size) {
            val n = minOf(1_024, x.size - at)
            builder.add(x.copyOfRange(at, at + n), n)
            at += n
        }
        return builder.build()
    }

    private val song = music(1, 90)

    private fun align(clip: FloatArray) = ClipAlign.align(print(song), print(clip))

    private fun assertLag(expectedMs: Long, segment: ClipSegment) {
        val lag = segment.clipStartMs - segment.trackStartMs
        assertTrue("сдвиг $lag вместо $expectedMs", abs(lag - expectedMs) <= 30)
    }

    @Test fun introInTheClipShiftsIt() {
        val found = align(join(music(2, 8), song, music(3, 6)))!!
        assertEquals(1, found.segments.size)
        assertEquals(0L, found.segments[0].trackStartMs)
        assertLag(8_000, found.segments[0])
        assertTrue("схожесть ${found.score}", found.score > 0.9f)
    }

    @Test fun insertionInTheMiddleMakesTwoSegments() {
        val found = align(join(music(2, 5), part(song, 0.0, 40.0), music(3, 12), part(song, 40.0, 90.0)))!!
        assertEquals(2, found.segments.size)
        assertLag(5_000, found.segments[0])
        assertLag(17_000, found.segments[1])
        assertTrue("граница ${found.segments[1].trackStartMs}", abs(found.segments[1].trackStartMs - 40_000) <= 2_000)
        // участки идут подряд и покрывают всю песню
        assertEquals(found.segments[1].trackStartMs, found.segments[0].durationMs)
        assertTrue(abs(found.segments.sumOf { it.durationMs } - 90_000) <= 100)
    }

    @Test fun cutInTheClipShiftsTheRestBack() {
        val found = align(join(music(2, 10), part(song, 0.0, 35.0), part(song, 50.0, 90.0)))!!
        assertEquals(2, found.segments.size)
        assertLag(10_000, found.segments[0])
        assertLag(-5_000, found.segments[1])
    }

    @Test fun shortClipWithoutTheStartOfTheSong() {
        val found = align(part(song, 20.0, 80.0))!!
        assertEquals(1, found.segments.size)
        assertLag(-20_000, found.segments[0])
    }

    @Test fun noiseAndAnotherVolumeDoNotHurt() {
        val random = Random(7)
        val clip = join(music(2, 3), song).let { x -> FloatArray(x.size) { x[it] * 0.3f + random.nextFloat() * 0.02f - 0.01f } }
        val found = align(clip)!!
        assertEquals(1, found.segments.size)
        assertLag(3_000, found.segments[0])
    }

    @Test fun anotherSampleRateOfTheClipIsFine() {
        val clip = join(music(2, 4), song)
        // 16 → 24 кГц линейной интерполяцией
        val up = FloatArray(clip.size * 3 / 2) {
            val x = it * 2.0 / 3
            val i = x.toInt()
            val f = (x - i).toFloat()
            clip[i] * (1 - f) + clip[minOf(i + 1, clip.size - 1)] * f
        }
        val found = ClipAlign.align(print(song), print(up, 24_000))!!
        assertLag(4_000, found.segments.single())
    }

    @Test fun anotherRecordingGivesNoAnswer() {
        assertNull(align(music(9, 100)))
    }

    @Test fun aShortQuoteOfTheSongIsNotEnough() {
        assertNull(align(join(music(2, 30), part(song, 30.0, 45.0), music(3, 50))))
    }

    @Test fun silenceAndTooShortSoundGiveNoAnswer() {
        assertNull(align(FloatArray(90 * rate)))
        assertNull(align(music(1, 5)))
        assertNull(ClipAlign.align(print(FloatArray(90 * rate)), print(song)))
    }

    private fun synced(vararg segments: ClipSegment, durationMs: Long? = 129_000) = ClipStream(
        trackId = "a", clipVideoId = "c", url = "u", itag = 136, mimeType = "video/mp4", width = 1280, height = 720,
        contentLength = 1, durationMs = durationMs, expiresAtMs = Long.MAX_VALUE, segments = segments.toList(), audioSync = true,
    )

    @Test fun positionFollowsTheShiftAndWrapsOutsideTheClip() {
        val s = synced(ClipSegment(0, 8_000, 124_000))
        assertEquals(8_000L, s.clipPositionMs(0))
        assertEquals(68_000L, s.clipPositionMs(60_000))
        assertEquals(128_999L, s.clipPositionMs(120_999))
        // клип кончился раньше песни — по кругу, картинка не пропадает
        assertEquals(1_000L, s.clipPositionMs(122_000))
        assertNull(s.clipPositionMs(-1))
        assertEquals(2_999L, s.clipPositionMs(123_999))
    }

    @Test fun positionBeforeTheClipStartsIsItsTail() {
        // в клипе нет первых 10 секунд песни: до них идёт конец клипа и к началу песни в клипе переходит без скачка
        val s = synced(ClipSegment(0, -10_000, 90_000), durationMs = 60_000)
        assertEquals(50_000L, s.clipPositionMs(0))
        assertEquals(59_999L, s.clipPositionMs(9_999))
        assertEquals(0L, s.clipPositionMs(10_000))
    }

    @Test fun positionSwitchesAtTheNextSegment() {
        val s = synced(ClipSegment(0, 5_000, 40_000), ClipSegment(40_000, 57_000, 50_000))
        assertEquals(44_999L, s.clipPositionMs(39_999))
        assertEquals(57_000L, s.clipPositionMs(40_000))
        assertEquals(20_000L, synced(ClipSegment(0, 5_000, 40_000), durationMs = null).clipPositionMs(15_000))
    }
}
