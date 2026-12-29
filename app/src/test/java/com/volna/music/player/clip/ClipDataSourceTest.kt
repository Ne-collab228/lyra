package com.volna.music.player.clip

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.volna.music.domain.ClipStream
import com.volna.music.player.source.RangeTestServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** Клип читается Range-кусками с заголовками из [ClipStream], прямо из сети: кэша между источником и сетью нет. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipDataSourceTest {

    private fun stream(url: String) = ClipStream(
        trackId = "a", clipVideoId = "v", url = url, itag = 136, mimeType = "video/mp4", width = 1280, height = 720,
        contentLength = null, durationMs = null, expiresAtMs = 0, requestHeaders = mapOf("User-Agent" to "clip-test"),
    )

    private fun read(url: String, position: Long): ByteArray {
        val source = clipDataSourceFactory(OkHttpClient(), stream(url)).createDataSource()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        source.open(DataSpec.Builder().setUri(url).setPosition(position).build())
        try {
            while (true) {
                val n = source.read(buffer, 0, buffer.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, n)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    @Test fun `reads by ranges with the clip headers`() {
        val data = RangeTestServer.bytes((CLIP_CHUNK_BYTES * 2 + 1000).toInt())
        RangeTestServer(data).use { server ->
            assertArrayEquals(data.copyOfRange(100, data.size), read(server.url("/video"), 100))
            assertEquals("bytes=100-${100 + CLIP_CHUNK_BYTES - 1}", server.rangeHeaders.first())
            assertEquals(3, server.requests.size)
            assertTrue(server.userAgents.all { it == "clip-test" })
        }
    }

    @Test fun `forbidden link surfaces as an http error`() {
        RangeTestServer(RangeTestServer.bytes(1000)).use { server ->
            server.alwaysCode["/video"] = 403
            val error = runCatching { read(server.url("/video"), 0) }.exceptionOrNull()
            assertEquals(403, (error as HttpDataSource.InvalidResponseCodeException).responseCode)
        }
    }
}
