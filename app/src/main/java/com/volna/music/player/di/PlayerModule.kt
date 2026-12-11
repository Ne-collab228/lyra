package com.volna.music.player.di

import com.volna.music.di.AppScope
import com.volna.music.domain.PlayerController
import com.volna.music.player.PlayerControllerImpl
import com.volna.music.player.SleepTimer
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PlayerBindingsModule {
    @Binds @Singleton
    abstract fun bindPlayer(impl: PlayerControllerImpl): PlayerController
}

@Module
@InstallIn(SingletonComponent::class)
object PlayerProvidesModule {
    /** Таймер сна: UI внедряет [SleepTimer] напрямую и подписывается на `state`. */
    @Provides @Singleton
    fun sleepTimer(@AppScope scope: CoroutineScope): SleepTimer = SleepTimer(scope)
}
