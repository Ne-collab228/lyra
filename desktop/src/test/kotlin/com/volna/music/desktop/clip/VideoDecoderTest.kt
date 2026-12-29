package com.volna.music.desktop.clip

import com.volna.music.desktop.audio.TrackBytes
import com.volna.music.desktop.video.VideoDecoder
import org.junit.Assert.assertEquals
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
