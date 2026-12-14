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
    /** Байт в секунду звука (для размера Range-кусков и предзагрузки); 0 — неизвестно. */
    val bytesPerSecond: Long = 0L,
)

/**
 * Качество, зафиксированное на время «жизни» трека: при смене Wi-Fi↔мобильная внутри трека
 * повторные open() не должны выбирать другой itag (смещение/ключ кэша относятся к прежнему).
 * Небольшой LRU: старые треки вытесняются, закреплённое значение живёт не дольше [ttlMs].
 */
class QualityPins(
    private val maxSize: Int = 4,
    private val ttlMs: Long = 10 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Pin(val quality: AudioQuality, val at: Long)

    private val map = object : LinkedHashMap<String, Pin>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pin>?) = size > maxSize
    }

    @Synchronized
    fun get(videoId: String, pick: () -> AudioQuality): AudioQuality {
        val now = clock()
        map[videoId]?.takeIf { now - it.at < ttlMs }?.let { return it.quality }
        val q = pick()
        map[videoId] = Pin(q, now)
        return q
    }

    @Synchronized
    fun release(videoId: String) { map.remove(videoId) }
}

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
    private val streamCache: StreamCache,
) {
    private val pins = QualityPins()
    private val lastTickets = java.util.concurrent.ConcurrentHashMap<String, StreamTicket>()

    /** Качество трека, зафиксированное при первом открытии. */
    fun qualityFor(videoId: String): AudioQuality = pins.get(videoId) { currentQuality() }

    fun rememberTicket(ticket: StreamTicket) { lastTickets[ticket.videoId] = ticket }

    /**
     * Офлайн: если трек целиком лежит в кэше стриминга (по последнему резолву videoId:itag) — билет для проигрывания из кэша.
     * Вызывается с потока загрузки (кэш создаётся лениво).
     */
    fun offlineCachedTicket(videoId: String): StreamTicket? {
        val ticket = lastTickets[videoId] ?: return null
        val cache = streamCache.cache
        val key = "$videoId:${ticket.itag}"
        val total = ticket.totalLength
            ?: androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(key)).takeIf { it > 0 }
            ?: return null
        return if (cache.isCached(key, 0, total)) ticket.copy(totalLength = total) else null
    }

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
