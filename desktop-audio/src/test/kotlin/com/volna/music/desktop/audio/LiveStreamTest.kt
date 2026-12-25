package com.volna.music.desktop.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Опциональный тест с настоящим потоком YouTube. Включается переменными окружения LYRA_LIVE_OPUS_URL / LYRA_LIVE_M4A_URL
 * (ссылки получают yt-dlp -g -f 251 / 140); без них пропускается. Ссылки в логи не пишутся.
 */
class LiveStreamTest {
    private class HttpRangeBytes(private val url: String) : TrackBytes {
        private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
        @Volatile private var closed = false
        override val mimeType: String? = null
        override val length: Long? = run {
            val r = client.send(HttpRequest.newBuilder(URI(url)).header("Range", "bytes=0-0").build(), HttpResponse.BodyHandlers.discarding())
            r.headers().firstValue("Content-Range").map { it.substringAfter('/').toLong() }.orElse(null)
        }
        private var chunkStart = -1L
        private var chunk = ByteArray(0)
        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            if (closed) throw IOException("closed")
            val len = length ?: throw IOException("нет длины")
            if (position >= len) return -1
            if (position < chunkStart || position >= chunkStart + chunk.size) {
                val end = minOf(len - 1, position + 256 * 1024 - 1)
                val resp = client.send(HttpRequest.newBuilder(URI(url)).header("Range", "bytes=$position-$end").build(), HttpResponse.BodyHandlers.ofByteArray())
                if (resp.statusCode() !in 200..299) throw IOException("HTTP ${resp.statusCode()}")
                chunk = resp.body(); chunkStart = position
            }
            val n = minOf(count, (chunkStart + chunk.size - position).toInt())
            System.arraycopy(chunk, (position - chunkStart).toInt(), buffer, offset, n)
            return n
        }
        override fun close() { closed = true }
    }

    private fun run(envName: String, codec: String) {
        val url = System.getenv(envName)
        assumeTrue("нет $envName", !url.isNullOrBlank())
        val (engine, factory) = engineWith(speed = 20.0)
        val scope = CoroutineScope(Dispatchers.Default)
        val events = CopyOnWriteArrayList<EngineEvent>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { engine.events.collect { events += it } }
        try {
            engine.play(EngineTrack("live", null, -3f) { HttpRangeBytes(url!!) })
            waitUntil(30_000, "играет") { engine.state.value.status == EngineStatus.PLAYING }
            val st = engine.state.value
            println("live $codec: codec=${st.codec} rate=${st.sampleRateHz} kbps=${st.bitrateKbps} dur=${st.durationMs}")
            assertEquals(codec, st.codec)
            engine.seekTo(20_000)
            waitUntil(30_000, "после seek") { engine.state.value.positionMs in 20_000..30_000 }
            waitUntil(120_000, "конец") { events.any { it is EngineEvent.Ended || it is EngineEvent.Failed } }
            assertTrue("ошибка: ${events.filterIsInstance<EngineEvent.Failed>()}", events.none { it is EngineEvent.Failed })
            val ended = events.filterIsInstance<EngineEvent.Ended>().single()
            val dur = engine.state.value.durationMs!!
            println("live $codec: playedMs=${ended.playedMs} duration=$dur")
            // играли немного до перемотки (быстрый приёмник), затем с 20 с до конца
            assertTrue("playedMs=${ended.playedMs}", ended.playedMs in (dur - 20_000 - 200)..(dur - 20_000 + 4_000))
            val s = factory.sink.snapshot()
            assertTrue(s.none { it.isNaN() })
            assertTrue(s.maxOf { Math.abs(it) } <= 1.0f)
        } finally { engine.close(); scope.cancel() }
    }

    @Test fun liveOpus() = run("LYRA_LIVE_OPUS_URL", "opus")
    @Test fun liveAac() = run("LYRA_LIVE_M4A_URL", "aac")
}
