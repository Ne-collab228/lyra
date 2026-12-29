package com.volna.music.desktop.clip

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.volna.music.domain.ClipStream
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Тестовые видео (src/test/resources/clip): 320×180, 25 к/с, номер кадра записан десятью столбцами по 32 пикселя
 * (белый — единица, младший бит слева). `frames.mp4` — H.264, фрагментированный с sidx, как DASH у YouTube (20 с,
 * ключевой кадр раз в 2 с); `frames.webm` — VP9 (8 с).
 */
object ClipMedia {
    fun bytes(name: String): ByteArray = ClipMedia::class.java.getResourceAsStream("/clip/$name")!!.use { it.readBytes() }

    /** Номер кадра по картинке; заодно проверяется, что белое и чёрное переведены в цвет без искажений. */
    fun number(image: Image): Int {
        val bitmap = Bitmap()
        check(bitmap.allocN32Pixels(image.width, image.height))
        check(image.readPixels(bitmap))
        var n = 0
        for (bit in 0 until 10) {
            val color = bitmap.getColor((bit * 32 + 16) * image.width / 320, image.height / 2)
            val channels = listOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff)
            val white = channels[1] > 128
            check(channels.all { abs(it - if (white) 255 else 0) <= 12 }) { "цвет кадра искажён: $channels" }
            if (white) n = n or (1 shl bit)
        }
        bitmap.close()
        return n
    }
}

/** Локальный сервер с Range и управляемыми сбоями. */
class RangeServer(private val data: ByteArray) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<Pair<String, Long>>()

    /** Ссылки /v1 начиная с этого байта отвечают 403 (ссылка «истекла»), новые — нет. */
    @Volatile var forbidFrom = Long.MAX_VALUE
    /** Столько ответов подряд оборвать на середине. */
    val cuts = AtomicInteger()
    /** Все запросы отвечают 500. */
    @Volatile var broken = false
    /** Задержка перед ответом. */
    @Volatile var delayMs = 0L

    init {
        server.createContext("/") { serve(it) }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "clip-test-http").apply { isDaemon = true } }
        server.start()
    }

    val size: Long get() = data.size.toLong()

    fun url(version: Int = 1) = "http://127.0.0.1:${server.address.port}/v$version"

    fun stream(trackId: String, version: Int = 1, durationMs: Long? = 20_000, length: Long? = size) = ClipStream(
        trackId = trackId, clipVideoId = "clip-$trackId", url = url(version), itag = 136, mimeType = "video/mp4",
        width = 320, height = 180, contentLength = length, durationMs = durationMs, expiresAtMs = System.currentTimeMillis() + 3_600_000,
    )

    private fun serve(ex: HttpExchange) {
        try {
            val range = ex.requestHeaders.getFirst("Range")!!.removePrefix("bytes=").split("-")
            val from = range[0].toLong()
            val to = minOf(range[1].toLong(), size - 1)
            val path = ex.requestURI.path.trim('/')
            requests += path to from
            if (delayMs > 0) Thread.sleep(delayMs)
            when {
                broken -> ex.sendResponseHeaders(500, -1)
                path == "v1" && from >= forbidFrom -> ex.sendResponseHeaders(403, -1)
                from >= size -> ex.sendResponseHeaders(416, -1)
                else -> {
                    val length = (to - from + 1).toInt()
                    ex.responseHeaders.add("Content-Range", "bytes $from-$to/$size")
                    ex.sendResponseHeaders(206, length.toLong())
                    val cut = cuts.getAndUpdate { if (it > 0) it - 1 else 0 } > 0
                    ex.responseBody.write(data, from.toInt(), if (cut) length / 2 else length)
                    ex.responseBody.flush()
                }
            }
        } catch (_: java.io.IOException) {
            // клиент прервал запрос
        } finally {
            ex.close()
        }
    }

    override fun close() = server.stop(0)
}

/** Часы «плеера»: позиция идёт в реальном времени, пока играет. */
class FakeClock {
    private var base = 0L
    private var since = System.nanoTime()
    @get:Synchronized var playing = true
        private set

    @Synchronized fun position(): Long = base + if (playing) (System.nanoTime() - since) / 1_000_000 else 0
    @Synchronized fun seek(ms: Long) { base = ms; since = System.nanoTime() }
    @Synchronized fun pause() { base = position(); playing = false }
    @Synchronized fun resume() { since = System.nanoTime(); playing = true }
}

fun waitFor(timeoutMs: Long = 5_000, what: String = "условие", condition: () -> Boolean) {
    val until = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        check(System.currentTimeMillis() < until) { "не дождались: $what" }
        Thread.sleep(10)
    }
}
