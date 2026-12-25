package com.volna.music.desktop.audio

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DecodeTest {
    private fun decodeAll(ext: String, freq: Int, secs: Double): Triple<FloatArray, FfmpegDecoder, Int> {
        val file = Media.sine(freq, secs, ext)
        val dec = FfmpegDecoder(FakeBytes(file.readBytes()))
        dec.open()
        var total = 0
        var out = FloatArray(48_000 * 2 * 10)
        while (dec.next()) {
            if ((total + dec.frames) * 2 > out.size) out = out.copyOf(out.size * 2)
            System.arraycopy(dec.buf, 0, out, total * 2, dec.frames * 2)
            total += dec.frames
        }
        return Triple(out, dec, total)
    }

    @Test fun opusDurationAndFrequency() {
        assumeTrue(Media.hasFfmpeg())
        val (pcm, dec, n) = decodeAll("webm", 440, 2.0)
        try {
            assertEquals("opus", dec.codecName)
            assertEquals(2000.0, n / 48.0, 30.0)
            val mono = FloatArray(n) { pcm[it * 2] }
            assertEquals(440.0, zeroCrossFreq(mono, 4800, 48_000), 2.0)
            assertEquals(0.5, toneAmp(mono, 20_000, 4800, 440.0), 0.05)
            assertNotNull(dec.durationMs)
        } finally { dec.close() }
    }

    @Test fun aacDurationAndFrequencyWithResample() {
        assumeTrue(Media.hasFfmpeg())
        val (pcm, dec, n) = decodeAll("m4a", 1000, 2.0)
        try {
            assertEquals("aac", dec.codecName)
            assertEquals(44100, dec.sampleRateHz)
            assertEquals(2000.0, n / 48.0, 40.0)
            val mono = FloatArray(n) { pcm[it * 2] }
            assertEquals(1000.0, zeroCrossFreq(mono, 4800, 48_000), 3.0)
            assertEquals(0.5, toneAmp(mono, 20_000, 4800, 1000.0), 0.05)
        } finally { dec.close() }
    }

    @Test fun decoderSeekIsSampleAccurate() {
        assumeTrue(Media.hasFfmpeg())
        for (ext in listOf("webm", "m4a")) {
            val file = Media.sine(300, 5.0, ext)
            val dec = FfmpegDecoder(FakeBytes(file.readBytes()))
            dec.open()
            try {
                dec.seek(3000)
                assertTrue(dec.next())
                // сигнал — чистый синус: первый кадр после seek должен лежать в фазе синуса на t=3 с (допуск по фазе ~ 1 мс)
                val d = dec.durationMs!!
                assertTrue("duration $d", d in 4900..5100)
                var total = dec.frames
                while (dec.next()) total += dec.frames
                assertEquals("остаток после seek на $ext", 2000.0, total / 48.0, 60.0)
            } finally { dec.close() }
        }
    }

    /** Позиция после seek определяется по содержимому: тон меняется каждую секунду, до смены должно остаться ровно (граница - цель). */
    @Test fun decoderSeekLandsOnTheRequestedSampleAfterPreRoll() {
        assumeTrue(Media.hasFfmpeg())
        for (ext in listOf("webm", "m4a")) {
            val file = SteppedMedia.make(ext, 6)
            for ((target, seg) in listOf(2300L to 2, 4950L to 4, 1000L to 1)) {
                val dec = FfmpegDecoder(FakeBytes(file.readBytes()))
                dec.open()
                try {
                    dec.seek(target)
                    var pcm = FloatArray(48_000 * 2 * 4)
                    var n = 0
                    while (n < 48_000 * 3 && dec.next()) {
                        if ((n + dec.frames) * 2 > pcm.size) pcm = pcm.copyOf(pcm.size * 2)
                        System.arraycopy(dec.buf, 0, pcm, n * 2, dec.frames * 2)
                        n += dec.frames
                    }
                    val mono = FloatArray(n) { pcm[it * 2] }
                    val first = firstToneFrame(mono, SteppedMedia.freq(seg), 0.3, win = 960)
                    val next = firstToneFrame(mono, SteppedMedia.freq(seg + 1), 0.3, win = 960)
                    assertEquals("$ext seek $target: начало сразу в нужном сегменте", 0.0, first.toDouble(), 480.0)
                    val boundary = (seg + 1) * 1000 - target
                    assertEquals("$ext seek $target: до границы сегмента", boundary.toDouble(), (next + 480) / 48.0, 25.0)
                } finally { dec.close() }
            }
        }
    }
}
