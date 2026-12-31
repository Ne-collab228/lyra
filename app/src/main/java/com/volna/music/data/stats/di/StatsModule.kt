package com.volna.music.data.stats.di

import android.content.Context
import com.volna.music.data.stats.StatsDao
import com.volna.music.data.stats.StatsDatabase
import com.volna.music.data.stats.TrackTagsProvider
import com.volna.music.data.stats.WaveTrackTags
import com.volna.music.data.stats.GenreCache
import com.volna.music.data.stats.GenreService
import com.volna.music.data.stats.ItunesGenres
import com.volna.music.data.stats.toRecord
import com.volna.music.di.AppScope
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StatsModule {
    @Provides @Singleton
    fun statsDatabase(@ApplicationContext context: Context): StatsDatabase = StatsDatabase.build(context)

    @Provides
    fun statsDao(db: StatsDatabase): StatsDao = db.dao()

    @Provides @Singleton
    fun genreService(
        @ApplicationContext context: Context, dao: StatsDao, settings: SettingsRepository, network: NetworkMonitor,
        http: OkHttpClient, json: Json, @AppScope scope: CoroutineScope,
    ): GenreService = GenreService(
        { dao.allListens().map { it.toRecord() } }, dao.observeCount(), settings, network,
        ItunesGenres(http, json), GenreCache(File(context.filesDir, "artist_genres.json")), scope,
    )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StatsBindingsModule {
    @Binds abstract fun bindTags(impl: WaveTrackTags): TrackTagsProvider
}
