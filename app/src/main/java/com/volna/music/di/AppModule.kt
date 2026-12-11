package com.volna.music.di

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Корневой Hilt-модуль; провайдеры (OkHttp, Room, DataStore, плеер) добавятся позже. */
@Module
@InstallIn(SingletonComponent::class)
object AppModule
