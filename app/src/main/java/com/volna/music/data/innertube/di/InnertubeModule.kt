package com.volna.music.data.innertube.di

import com.volna.music.data.innertube.InnertubeConfig
import com.volna.music.data.innertube.InnertubeMusicRepository
import com.volna.music.domain.MusicRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class InnertubeBindingsModule {
    @Binds @Singleton
    abstract fun bindMusicRepository(impl: InnertubeMusicRepository): MusicRepository
}

@Module
@InstallIn(SingletonComponent::class)
object InnertubeConfigModule {
    @Provides @Singleton
    fun config(): InnertubeConfig = InnertubeConfig()
}
