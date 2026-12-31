package com.volna.music.desktop.clip

import com.volna.music.data.stream.SoundClipAligner
import com.volna.music.player.source.RangeSource
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Сравнение звука целиком: загрузка кусками, настоящий FFmpeg, расчёт сдвига. */
class ClipSoundTest {
    private val rate = 16_000

    private fun music(seed: Int, seconds: Int): ShortArray {
        val random = Random(seed)
        val out = ShortArray(seconds * rate)
        var at = 0
        while (at < out.size) {
            val length = random.nextInt(rate / 8, rate / 2)
            val freq = 100.0 + random.nextDouble() * 2_500
            for (i in 0 until minOf(length, out.size - at)) {
                out[at + i] = (9_000 * (1.0 - i.toDouble() / length) * sin(2 * PI * freq * i / rate)).toInt().toShort()
            }
            at += length
        }
        return out
    }

    private fun wav(samples: ShortArray): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        samples.forEach { b.putShort(it) }
        return b.array()
    }

    private val song = music(1, 60)
    private val aligner = SoundClipAligner(OkHttpClient(), FfmpegPcmDecoder())

    private fun RangeServer.source() = RangeSource(url(), totalLength = size)

    private fun align(clip: ShortArray) = RangeServer(wav(song)).use { s ->
        RangeServer(wav(clip)).use { c -> runBlocking { aligner.align(s.source(), c.source()) } }
    }

    @Test fun shiftIsFoundInDecodedSound() {
        val found = align(music(2, 7) + song)!!
        val segment = found.segments.single()
        assertEquals(0L, segment.trackStartMs)
        assertTrue("сдвиг ${segment.clipStartMs}", abs(segment.clipStartMs - 7_000) <= 30)
    }

    @Test fun anotherRecordingGivesNoAnswer() {
        assertNull(align(music(3, 65)))
    }

    @Test fun serverFailureIsThrown() {
        RangeServer(wav(song)).use { s ->
            s.broken = true
            try {
                runBlocking { aligner.align(s.source(), s.source()) }
                fail("ожидалась ошибка")
            } catch (_: IOException) {
            }
        }
    }
}
