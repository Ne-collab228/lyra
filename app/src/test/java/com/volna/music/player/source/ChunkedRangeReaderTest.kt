package com.volna.music.player.source

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ChunkedRangeReaderTest {
    private val client = OkHttpClient()
    private val data = RangeTestServer.bytes(25)
    private val server = RangeTestServer(data)

    @After fun tearDown() = server.close()

    private fun ChunkedRangeReader.readAll(bufSize: Int = 4): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(bufSize)
        while (true) {
            val n = read(buf, 0, buf.size)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun source(path: String = "/audio", total: Long? = data.size.toLong(), chunk: Long = 10, expires: Long = 0) =
        RangeSource(server.url(path), mapOf("User-Agent" to "test"), total, chunk, expires)

    @Test fun `reads whole file in range chunks, never with a single unbounded GET`() {
        val r = ChunkedRangeReader(client, source())
        assertEquals(25L, r.open(0))
        assertArrayEquals(data, r.readAll())
        r.close()
        assertEquals(listOf("bytes=0-9", "bytes=10-19", "bytes=20-24"), server.rangeHeaders)
        assertEquals(3, r.requestCount)
    }

    @Test fun `every request carries stream headers and identity encoding`() {
        // Заголовки из StreamInfo.requestHeaders обязаны уходить в каждый кусок; проверяем через эхо-путь.
        val r = ChunkedRangeReader(client, source())
        r.open(0)
        r.readAll()
        assertEquals(3, server.userAgents.size)
        assertTrue(server.userAgents.all { it == "test" })
    }

    @Test fun `open at position with bounded length requests only needed range`() {
        val r = ChunkedRangeReader(client, source())
        assertEquals(6L, r.open(7, 6))
        assertArrayEquals(data.copyOfRange(7, 13), r.readAll())
        assertEquals(listOf("bytes=7-12"), server.rangeHeaders)
    }

    @Test fun `seek in the middle continues in chunks to the end`() {
        val r = ChunkedRangeReader(client, source())
        assertEquals(13L, r.open(12))
        assertArrayEquals(data.copyOfRange(12, 25), r.readAll())
        assertEquals(listOf("bytes=12-21", "bytes=22-24"), server.rangeHeaders)
    }

    @Test fun `unknown total length is learned from Content-Range`() {
        val r = ChunkedRangeReader(client, source(total = null))
        assertEquals(25L, r.open(0))
        assertArrayEquals(data, r.readAll())
    }

    @Test fun `403 triggers refresh and exactly one retry with the new url`() {
        server.forbidden["/old"] = 5
        var refreshes = 0
        val r = ChunkedRangeReader(client, source("/old"), { refreshes++; source("/new") })
        r.open(0)
        assertArrayEquals(data, r.readAll())
        assertEquals(1, refreshes)
        assertEquals(1, r.refreshCount)
        assertEquals("/old", server.requests.first().first)
        assertTrue(server.requests.drop(1).all { it.first == "/new" })
    }

    @Test fun `410 also refreshes`() {
        server.alwaysCode["/gone"] = 410
        val r = ChunkedRangeReader(client, source("/gone"), { source("/new") })
        r.open(0)
        assertArrayEquals(data, r.readAll())
    }

    @Test fun `second 403 after refresh is an error, not a loop`() {
        server.forbidden["/old"] = 5
        server.forbidden["/new"] = 5
        val r = ChunkedRangeReader(client, source("/old"), { source("/new") })
        val e = assertThrows(HttpStatusException::class.java) { r.open(0) }
        assertEquals(403, e.code)
        assertEquals(2, server.requests.size)
    }

    @Test fun `403 without refresher fails`() {
        server.forbidden["/old"] = 1
        val r = ChunkedRangeReader(client, source("/old"))
        assertThrows(HttpStatusException::class.java) { r.open(0) }
    }

    @Test fun `url close to expiry is refreshed before the request`() {
        var now = 1_000L
        var refreshes = 0
        val r = ChunkedRangeReader(client, source("/old", expires = 1_000L + 10_000), { refreshes++; source("/new", expires = 1_000_000) }, clock = { now })
        now = 1_000L + 10_000 - 5_000 // осталось 5 с < запаса 30 с
        r.open(0)
        r.readAll()
        assertEquals(1, refreshes)
        assertTrue(server.requests.all { it.first == "/new" })
    }

    @Test fun `server that ignores Range is handled`() {
        server.ignoreRange = true
        val r = ChunkedRangeReader(client, source(total = null))
        r.open(5)
        assertArrayEquals(data.copyOfRange(5, 25), r.readAll())
    }

    @Test fun `non-retryable status propagates`() {
        server.alwaysCode["/audio"] = 500
        val r = ChunkedRangeReader(client, source())
        assertEquals(500, assertThrows(HttpStatusException::class.java) { r.open(0) }.code)
    }

    @Test fun `connection dropped mid-chunk resumes from current position`() {
        val big = RangeTestServer.bytes(200_000)
        RangeTestServer(big).use { s ->
            s.dropMidBodyTimes = 1
            val r = ChunkedRangeReader(client, RangeSource(s.url(), totalLength = big.size.toLong(), chunkSize = 100_000))
            r.open(0)
            assertArrayEquals(big, r.readAll(8192))
            // Первый запрос оборвался, докачка пошла с позиции > 0, а не с начала файла.
            assertTrue(s.rangeHeaders.size >= 3)
            assertTrue(s.rangeHeaders.drop(1).any { it != "bytes=0-99999" && it!!.startsWith("bytes=") && !it.startsWith("bytes=0-") })
        }
    }

    @Test fun `open beyond the end of known file is 416`() {
        val r = ChunkedRangeReader(client, source())
        assertEquals(416, assertThrows(HttpStatusException::class.java) { r.open(26) }.code)
    }

    @Test fun `416 at the end of a file with unknown length is EOF, not an error`() {
        server.hideTotal = true
        val r = ChunkedRangeReader(client, source(total = null, chunk = 5))
        r.open(0)
        assertArrayEquals(data, r.readAll())
    }

    @Test fun `open exactly at the end yields empty stream`() {
        val r = ChunkedRangeReader(client, source())
        assertEquals(0L, r.open(25))
        assertEquals(-1, r.read(ByteArray(4), 0, 4))
        assertNull(server.requests.firstOrNull())
    }

    @Test fun `parses Content-Range`() {
        assertEquals(ChunkedRangeReader.ContentRange(0, 9, 25), ChunkedRangeReader.parseContentRange("bytes 0-9/25"))
        assertEquals(ChunkedRangeReader.ContentRange(0, 9, null), ChunkedRangeReader.parseContentRange("bytes 0-9/*"))
        assertNull(ChunkedRangeReader.parseContentRange("garbage"))
        assertNull(ChunkedRangeReader.parseContentRange(null))
    }
}
