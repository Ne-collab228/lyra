package com.volna.music.data.stats.di

import android.content.Context
import com.volna.music.data.stats.StatsDao
import com.volna.music.data.stats.StatsDatabase
import com.volna.music.data.stats.TrackTagsProvider
import com.volna.music.data.stats.WaveTrackTags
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
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StatsBindingsModule {
    @Binds abstract fun bindTags(impl: WaveTrackTags): TrackTagsProvider
}
