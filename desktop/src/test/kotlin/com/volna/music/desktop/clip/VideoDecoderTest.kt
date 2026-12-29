package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.desktop.video.VideoDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class VideoDecoderTest {
    private class Memory(private val data: ByteArray) : TrackBytes {
        override val length: Long = data.size.toLong()
        override val mimeType: String? = null
        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(count.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }
        override fun close() {}
    }

    @Test fun brightnessTellsDarkFramesFromWhiteOnes() {
        fun brightness(data: ByteArray) = VideoDecoder(Memory(data)).use { it.open(); assertTrue(it.decode()); it.brightness() }
        // первый кадр с номером 0 целиком чёрный; образец самопроверки целиком белый
        assertEquals(0f, brightness(ClipMedia.bytes("frames.mp4")), 0.03f)
        assertEquals(1f, brightness(javaClass.getResourceAsStream("/selftest/sample.mp4")!!.readBytes()), 0.03f)
    }

    @Test fun aBrightBandCountsEvenOnADarkFrame() {
        fun brightnessOfFrame(number: Int): Float = VideoDecoder(Memory(ClipMedia.bytes("frames.mp4"))).use { video ->
            video.open()
            repeat(number + 1) { assertTrue(video.decode()) }
            video.brightness()
        }
        // кадр 1: белый один столбец из десяти (десятая часть кадра по всей высоте) — под ним может лежать текст
        assertTrue(brightnessOfFrame(1) > 0.6f)
    }

    @Test fun shadeIsLightOnDarkFramesAndAsBeforeOnWhite() {
        assertEquals(0.75f, clipShade(1f, 0.25f, 0.40f), 0.001f)
        assertEquals(0.40f, clipShade(0.1f, 0.25f, 0.40f), 0.001f)
        assertEquals(0.40f, clipShade(0f, 0.25f, 0.40f), 0.001f)
        // на любой яркости фон под текстом не светлее, чем на белом кадре
        for (i in 0..100) {
            val level = i / 100f
            assertTrue(level * (1 - clipShade(level, 0.25f, 0.40f)) <= 0.2501f)
        }
    }

    @Test fun strobeAndCutsDoNotMakeTheShadeFlicker() {
        val window = BrightnessWindow()
        val strobe = (0 until 100).map { window.add(it * 40L, if (it % 2 == 0) 1f else 0f) }
        assertEquals(listOf(1f), strobe.distinct())
        // после склейки на тёмное светлое помнится две секунды, потом отпускает
        val dark = (100 until 200).map { window.add(it * 40L, 0.2f) }
        assertEquals(1f, dark[40], 0f)
        assertEquals(0.2f, dark[60], 0.001f)
        // переход назад забывает прежние замеры
        assertEquals(0.5f, window.add(0, 0.48f), 0.001f)
    }

    /**
     * JavaCPP выдаёт ячейки нативным колбэкам без синхронизации: без общего замка при одновременном открытии декодеров
     * они изредка читают чужие байты («Invalid data», около 1 раза из 5000), а затем процесс падает в jniavformat.
     */
    @Test(timeout = 120_000) fun decodersOpenedAtTheSameTimeReadTheirOwnBytes() {
        val data = ClipMedia.bytes("frames.webm")
        val errors = ConcurrentLinkedQueue<String>()
        List(8) {
            Thread {
                repeat(6_000) {
                    val decoder = VideoDecoder(Memory(data))
                    try {
                        decoder.open()
                        if (!decoder.decode()) errors += "нет кадра"
                    } catch (e: Throwable) {
                        errors += e.message.orEmpty()
                    } finally {
                        decoder.close()
                    }
                }
            }.apply { start() }
        }.forEach { it.join() }
        assertEquals(emptyList<String>(), errors.take(5))
    }
}
