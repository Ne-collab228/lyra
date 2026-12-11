package com.volna.music.player.source

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Имитация googlevideo: отдаёт [data] по Range (206 + Content-Range).
 * Настраивается: пути, которые отвечают 403 N раз, игнорирование Range, обрыв соединения.
 */
class RangeTestServer(private val data: ByteArray) : AutoCloseable {
    /** Все пришедшие запросы: путь + заголовок Range. */
    val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    val userAgents = CopyOnWriteArrayList<String?>()

    /** path → сколько ближайших запросов к нему вернуть 403. */
    val forbidden = HashMap<String, Int>()
    /** path → HTTP-код, которым отвечать всегда (например 500/404). */
    val alwaysCode = HashMap<String, Int>()
    var ignoreRange = false
    /** Сколько ближайших 206-ответов оборвать посреди тела (после половины). */
    @Volatile var dropMidBodyTimes = 0
    /** Отвечать без total в Content-Range. */
    var hideTotal = false

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        start()
    }

    fun url(path: String = "/audio"): String = server.url(path).toString()

    val rangeHeaders: List<String?> get() = requests.map { it.second }

    private fun handle(req: RecordedRequest): MockResponse {
        val path = req.url.encodedPath
        val range = req.headers["Range"]
        requests += path to range
        userAgents += req.headers["User-Agent"]
        alwaysCode[path]?.let { return MockResponse.Builder().code(it).build() }
        synchronized(forbidden) {
            val left = forbidden[path] ?: 0
            if (left > 0) {
                forbidden[path] = left - 1
                return MockResponse.Builder().code(403).build()
            }
        }
        if (range == null || ignoreRange) {
            return MockResponse.Builder().code(200).body(Buffer().write(data)).build()
        }
        val m = Regex("bytes=(\\d+)-(\\d*)").matchEntire(range) ?: return MockResponse.Builder().code(400).build()
        val start = m.groupValues[1].toLong()
        if (start >= data.size) return MockResponse.Builder().code(416).addHeader("Content-Range", "bytes */${data.size}").build()
        val endReq = m.groupValues[2].toLongOrNull() ?: (data.size - 1L)
        val end = minOf(endReq, data.size - 1L)
        val slice = data.copyOfRange(start.toInt(), end.toInt() + 1)
        val total = if (hideTotal) "*" else data.size.toString()
        val builder = MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes $start-$end/$total")
            .body(Buffer().write(slice))
        if (dropMidBodyTimes > 0) {
            dropMidBodyTimes--
            builder.onResponseBody(mockwebserver3.SocketEffect.CloseSocket())
        }
        return builder.build()
    }

    override fun close() = server.close()

    companion object {
        fun bytes(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }
    }
}
