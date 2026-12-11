package com.volna.music.ui.di

import com.volna.music.ui.screens.player.SleepTimer
import com.volna.music.ui.screens.player.UiSleepTimer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Привязки модуля ui. */
@Module
@InstallIn(SingletonComponent::class)
abstract class UiModule {
    @Binds abstract fun sleepTimer(impl: UiSleepTimer): SleepTimer
}
