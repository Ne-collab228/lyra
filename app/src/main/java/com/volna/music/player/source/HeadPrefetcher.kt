package com.volna.music.player.source

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter

/** Предзагрузка начала трека в кэш стриминга (через ту же цепочку CacheDataSource → Range-источник, тот же ключ кэша). */
object HeadPrefetcher {
    /**
     * Блокирующий вызов (фоновый поток).
     * @param spec уже разрешённый [DataSpec] (реальный URL, ключ `videoId:itag`, заголовки, билет)
     * @return сколько байт реально скачано (уже лежащие в кэше повторно не качаются)
     */
    fun prefetch(
        cache: Cache,
        upstream: DataSource.Factory,
        spec: DataSpec,
        bytes: Long,
        isCancelled: () -> Boolean = { false },
    ): Long {
        val source = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        val limited = spec.buildUpon().setPosition(0).setLength(bytes).build()
        var downloaded = 0L
        lateinit var writer: CacheWriter
        writer = CacheWriter(source, limited, ByteArray(16 * 1024)) { _, _, newBytes ->
            downloaded += newBytes
            if (isCancelled()) writer.cancel()
        }
        writer.cache()
        return downloaded
    }
}
