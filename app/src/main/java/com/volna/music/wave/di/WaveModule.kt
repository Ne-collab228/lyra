package com.volna.music.wave.di

import android.content.Context
import com.volna.music.domain.WaveEngine
import com.volna.music.wave.WaveConfig
import com.volna.music.wave.WaveEngineImpl
import com.volna.music.wave.db.WaveDatabase
import com.volna.music.wave.store.RoomWaveStore
import com.volna.music.wave.store.WaveStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object WaveModule {
    @Provides @Singleton
    fun waveDatabase(@ApplicationContext context: Context): WaveDatabase = WaveDatabase.build(context)

    /** Параметры алгоритма: значения по умолчанию из спецификации; для подбора — меняйте здесь. */
    @Provides @Singleton
    fun waveConfig(): WaveConfig = WaveConfig()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WaveBindingsModule {
    @Binds @Singleton abstract fun bindStore(impl: RoomWaveStore): WaveStore
    @Binds @Singleton abstract fun bindEngine(impl: WaveEngineImpl): WaveEngine
}
