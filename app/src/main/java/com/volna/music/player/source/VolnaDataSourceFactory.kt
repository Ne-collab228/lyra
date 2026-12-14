package com.volna.music.player.source

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import com.volna.music.data.storage.AdjustableLruCacheEvictor
import com.volna.music.data.storage.StoragePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Кэш стриминга: LRU в cacheDir (система может очистить его сама). Один экземпляр на процесс.
 * Лимит выбирается в «Настройки → Память» и меняется на лету через [evictor] ([StoragePrefs.streamLimitBytes]).
 */
@Singleton
class StreamCache @Inject constructor(@ApplicationContext private val context: Context) {
    val dir: File = File(context.cacheDir, "stream_cache")
    val evictor: AdjustableLruCacheEvictor by lazy { AdjustableLruCacheEvictor(StoragePrefs(context).streamLimitBytes) }

    val cache: SimpleCache by lazy {
        SimpleCache(dir, evictor, StandaloneDatabaseProvider(context))
    }
}

/**
 * Цепочка источников данных плеера:
 * `ResolvingDataSource(volna:// → файл | URL+ключ)` → `DefaultDataSource` →
 *   file → FileDataSource, http(s) → `CacheDataSource(SimpleCache)` → [ChunkedHttpDataSource] (Range-куски).
 */
@Singleton
class VolnaDataSourceFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val access: StreamAccess,
    private val streamCache: StreamCache,
    private val traffic: TrafficMode,
) {
    /** Единая сборка источников плеера и «призрака» кроссфейда: [VolnaMediaSourceFactory] поверх [create]. */
    fun createMediaSourceFactory(): VolnaMediaSourceFactory = VolnaMediaSourceFactory(create())

    /** Режим сети для [VolnaLoadControl] и политики кусков. */
    fun trafficMode(): () -> BufferPolicy.Mode = traffic::current

    /**
     * Кладёт в кэш стриминга первые секунды трека (заголовок контейнера + несколько секунд звука) — для мгновенного
     * старта и кроссфейда следующего трека. Блокирующий: вызывать с фонового потока. Возвращает скачанные байты.
     */
    fun prefetchHead(videoId: String, isCancelled: () -> Boolean = { false }): Long {
        if (access.localFile(videoId) != null) return 0
        val spec = VolnaDataSpecResolver(access).resolveDataSpec(DataSpec(VolnaDataSpecResolver.uriFor(videoId)))
        val ticket = spec.customData as? StreamTicket ?: return 0
        val bytes = BufferPolicy.headPrefetchBytes(traffic.current(), ticket.bytesPerSecond.takeIf { it > 0 } ?: BufferPolicy.FALLBACK_BYTES_PER_SECOND)
        return HeadPrefetcher.prefetch(
            cache = streamCache.cache,
            upstream = { ChunkedHttpDataSource(client, access, traffic = traffic::current) },
            spec = spec,
            bytes = bytes,
            isCancelled = isCancelled,
        )
    }

    fun create(): DataSource.Factory {
        val upstream = DataSource.Factory { ChunkedHttpDataSource(client, access, traffic = traffic::current) }
        // createDataSource() вызывается на главном потоке (поток плеера), а open() — на потоке загрузки:
        // SimpleCache (файловая работа + БД) создаём только при первом open().
        val cached = DataSource.Factory {
            LazyDataSource {
                CacheDataSource.Factory()
                    .setCache(streamCache.cache)
                    .setUpstreamDataSourceFactory(upstream)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()
            }
        }
        val default = DefaultDataSource.Factory(context, cached)
        return ResolvingDataSource.Factory(default, VolnaDataSpecResolver(access))
    }
}

/** DataSource, чей делегат создаётся при первом open() (на потоке загрузки). */
internal class LazyDataSource(private val create: () -> DataSource) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val d = delegate ?: create().also { c -> listeners.forEach(c::addTransferListener); delegate = c }
        return d.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate!!.read(buffer, offset, length)
    override fun getUri(): Uri? = delegate?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders ?: emptyMap()
    override fun close() { delegate?.close() }
}
