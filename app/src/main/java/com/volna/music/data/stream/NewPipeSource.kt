package com.volna.music.data.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo

class NewPipeResult(
    val formats: List<PlayerFormat>,
    val durationMs: Long?,
    val userAgent: String,
    /** Видеодорожки без звука (для клипа на фоне). */
    val videoFormats: List<PlayerFormat> = emptyList(),
)

fun interface NewPipeFetcher {
    suspend fun fetch(videoId: String): NewPipeResult
}

/** Запасной источник: NewPipeExtractor (независимая реализация выбора клиентов YouTube). */
class NewPipeSource(private val http: OkHttpClient) : NewPipeFetcher {

    override suspend fun fetch(videoId: String): NewPipeResult = withContext(Dispatchers.IO) {
        NewPipeRuntime.ensure(http)
        val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$videoId")
        val formats = info.audioStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.content.isNullOrEmpty() && it.isUrl }
            .map { s ->
                val item = s.itagItem
                val avg = normalizeBitrate(s.averageBitrate)
                PlayerFormat(
                    itag = s.itag,
                    mimeType = s.format?.mimeType?.let { m -> if (m.startsWith("audio/")) m else "audio/$m" } ?: "audio/mp4",
                    url = s.content,
                    bitrate = avg ?: 0,
                    averageBitrate = avg,
                    contentLength = item?.contentLength?.takeIf { it > 0 },
                    durationMs = item?.approxDurationMs?.takeIf { it > 0 },
                    isDefaultTrack = true,
                )
            }
        val video = info.videoOnlyStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.content.isNullOrEmpty() && it.isUrl }
            .map { s ->
                val item = s.itagItem
                val mime = s.format?.mimeType ?: "video/mp4"
                PlayerFormat(
                    itag = s.itag,
                    mimeType = s.codec?.takeIf { it.isNotEmpty() }?.let { "$mime; codecs=\"$it\"" } ?: mime,
                    url = s.content,
                    bitrate = s.bitrate.coerceAtLeast(0),
                    contentLength = item?.contentLength?.takeIf { it > 0 },
                    durationMs = item?.approxDurationMs?.takeIf { it > 0 },
                    width = s.width.coerceAtLeast(0),
                    height = s.height.coerceAtLeast(0),
                    fps = s.fps.coerceAtLeast(0),
                )
            }
        NewPipeResult(formats, info.duration.takeIf { it > 0 }?.times(1000), UA, video)
    }

    internal class OkDownloader(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: Request): Response {
            val body = request.dataToSend()?.toRequestBody()
            val b = okhttp3.Request.Builder().url(request.url()).method(request.httpMethod(), body ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null)
            for ((k, vs) in request.headers()) { b.removeHeader(k); vs.forEach { v -> b.addHeader(k, v) } }
            if (request.headers().keys.none { it.equals("User-Agent", true) }) b.header("User-Agent", UA)
            client.newCall(b.build()).execute().use { res ->
                if (res.code == 429) throw ReCaptchaException("429", request.url())
                val headers = HashMap<String, List<String>>()
                res.headers.toMultimap().forEach { (k, v) -> headers[k] = v }
                return Response(res.code, res.message, headers, res.body.string(), res.request.url.toString())
            }
        }
    }

    companion object {
        /** NewPipe отдаёт averageBitrate в кбит/с — приводим к бит/с (как в ответе /player). */
        internal fun normalizeBitrate(v: Int): Int? = if (v <= 0) null else if (v < 2000) v * 1000 else v

        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}

/** Единая инициализация NewPipeExtractor (общая для [NewPipeSource] и [NewPipeJsPlayer]). */
object NewPipeRuntime {
    @Volatile private var initialized = false

    fun ensure(http: OkHttpClient) {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(NewPipeSource.OkDownloader(http), Localization("en", "US"), ContentCountry("US"))
                initialized = true
            }
        }
    }
}
