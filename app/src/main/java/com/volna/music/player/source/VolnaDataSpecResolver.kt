package com.volna.music.player.source

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import java.io.IOException

/**
 * Превращает `volna://<videoId>` в то, что умеют читать нижние слои:
 *  - трек скачан → `file://…` (читает FileDataSource, кэш стриминга не используется);
 *  - иначе → реальный URL из StreamResolver, ключ кэша `videoId:itag`, заголовки потока, [StreamTicket].
 */
class VolnaDataSpecResolver(private val access: StreamAccess) : ResolvingDataSource.Resolver {

    @Throws(IOException::class)
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        if (dataSpec.uri.scheme != SCHEME) return dataSpec
        val videoId = videoIdOf(dataSpec.uri) ?: throw IOException("Некорректный адрес трека: ${dataSpec.uri}")

        access.localFile(videoId)?.let { file ->
            return dataSpec.buildUpon().setUri(Uri.fromFile(file)).setKey(null).build()
        }

        val quality = access.qualityFor(videoId)
        val info = try {
            access.resolveBlocking(videoId, quality)
        } catch (e: NoStreamException) {
            // Офлайн, но трек целиком в кэше стриминга — играем из него (сетевой слой не понадобится).
            val cached = access.offlineCachedTicket(videoId) ?: throw e
            return dataSpec.buildUpon()
                .setUri(Uri.parse("https://offline.invalid/$videoId"))
                .setKey("$videoId:${cached.itag}")
                .setCustomData(cached)
                .build()
        }
        val ticket = StreamTicket(
            videoId, quality, info.itag, info.contentLength, info.chunkSize, info.expiresAtMs,
            bytesPerSecond = BufferPolicy.bytesPerSecond(info.bitrate, info.contentLength, info.durationMs),
        )
        access.rememberTicket(ticket)
        return dataSpec.buildUpon()
            .setUri(info.url)
            .setKey("$videoId:${info.itag}")
            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + info.requestHeaders)
            .setCustomData(ticket)
            .build()
    }

    companion object {
        const val SCHEME = "volna"

        fun uriFor(videoId: String): Uri = Uri.parse("$SCHEME://$videoId")

        fun videoIdOf(uri: Uri): String? = uri.host?.takeIf { it.isNotEmpty() }
            ?: uri.schemeSpecificPart?.trimStart('/')?.takeIf { it.isNotEmpty() }
    }
}
