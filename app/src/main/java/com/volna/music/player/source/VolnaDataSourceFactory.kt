package com.volna.music.player.source

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Кэш стриминга: LRU ~500 МБ в cacheDir (система может очистить его сама). Один экземпляр на процесс. */
@Singleton
class StreamCache @Inject constructor(@ApplicationContext context: Context) {
    val cache: SimpleCache by lazy {
        SimpleCache(
            File(context.cacheDir, "stream_cache"),
            LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(context),
        )
    }

    companion object {
        const val MAX_BYTES = 500L * 1024 * 1024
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
) {
    fun create(): DataSource.Factory {
        val upstream = DataSource.Factory { ChunkedHttpDataSource(client, access) }
        val cached = CacheDataSource.Factory()
            .setCache(streamCache.cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val default = DefaultDataSource.Factory(context, cached)
        return ResolvingDataSource.Factory(default, VolnaDataSpecResolver(access))
    }
}
