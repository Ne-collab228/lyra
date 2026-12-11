package com.volna.music.player.source

import com.volna.music.data.network.OfflineException
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.StreamInfo
import com.volna.music.domain.StreamResolver
import com.volna.music.domain.StreamUnavailableException
import com.volna.music.domain.model.AudioQuality
import com.volna.music.player.StreamQualityPolicy
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Что решил слой разрешения для конкретного открытия: нужно, чтобы обновить ссылку при 403/410. */
data class StreamTicket(
    val videoId: String,
    val quality: AudioQuality,
    val itag: Int,
    val totalLength: Long? = null,
    val chunkSize: Long = RangeSource.DEFAULT_CHUNK_SIZE,
    val expiresAtMs: Long = 0L,
)

/** Трек не скачан, а сети нет. */
class NoStreamException(val videoId: String, cause: Throwable? = null) :
    IOException("Нет сети, трек не скачан", cause)

/**
 * Единая точка доступа DataSource к остальным модулям: локальный файл → иначе поток.
 * Блокирующие методы вызываются только с потока загрузки ExoPlayer.
 */
@Singleton
class StreamAccess @Inject constructor(
    private val resolver: StreamResolver,
    private val downloads: DownloadRepository,
    private val network: NetworkMonitor,
    private val settings: SettingsRepository,
) {
    fun currentQuality(): AudioQuality = StreamQualityPolicy.pick(settings.settings.value, network.isWifi.value)

    fun localFile(videoId: String): File? = runBlocking { downloads.localFile(videoId) }

    @Throws(IOException::class)
    fun resolveBlocking(videoId: String, quality: AudioQuality): StreamInfo {
        if (!network.isOnline.value) throw NoStreamException(videoId)
        return try {
            runBlocking { resolver.resolve(videoId, quality) }
        } catch (e: StreamUnavailableException) {
            throw IOException(e.message, e)
        } catch (e: IOException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: "Не удалось получить поток", e)
        }
    }

    /** На 403/410: сбросить кэш резолвера и получить свежую ссылку на ТОТ ЖЕ itag (иначе ключ кэша не совпадёт). */
    fun refresherFor(ticket: StreamTicket): RangeSourceRefresher = RangeSourceRefresher {
        resolver.invalidate(ticket.videoId)
        val fresh = resolveBlocking(ticket.videoId, ticket.quality)
        if (fresh.itag != ticket.itag) throw IOException("После обновления ссылки сменился itag (${ticket.itag} → ${fresh.itag})")
        fresh.toRangeSource()
    }
}

fun StreamInfo.toRangeSource() = RangeSource(
    url = url,
    headers = requestHeaders,
    totalLength = contentLength,
    chunkSize = chunkSize,
    expiresAtMs = expiresAtMs,
)
