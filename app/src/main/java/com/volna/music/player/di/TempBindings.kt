// TEMP: удалить при интеграции
package com.volna.music.player.di

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/** Фейки чужих интерфейсов, чтобы Hilt собрал граф в worktree модуля player. */
@Module
@InstallIn(SingletonComponent::class)
object TempBindingsModule {

    @Provides @Singleton
    fun settingsRepository(): SettingsRepository = object : SettingsRepository {
        private val s = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = s.asStateFlow()
        override suspend fun update(transform: (AppSettings) -> AppSettings) { s.value = transform(s.value) }
    }

    @Provides @Singleton
    fun waveEngine(): WaveEngine = object : WaveEngine {
        private val s = MutableStateFlow(WaveState())
        override val state: StateFlow<WaveState> = s.asStateFlow()
        override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> =
            throw UnsupportedOperationException("TEMP: волна не подключена")
        override suspend fun next(count: Int): List<Track> = emptyList()
        override suspend fun shake() {}
        override suspend fun updateSettings(settings: WaveSettings) {}
        override fun stop() {}
        override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {}
        override suspend fun importFromAccount() {}
        override suspend fun resetProfile() {}
    }

}
