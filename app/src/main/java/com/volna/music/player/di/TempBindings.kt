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
    fun streamResolver(): StreamResolver = object : StreamResolver {
        override suspend fun resolve(videoId: String, quality: AudioQuality, forDownload: Boolean): StreamInfo =
            throw StreamUnavailableException(listOf(StreamAttempt("TEMP", false, "заглушка")))
        override fun invalidate(videoId: String) {}
        override suspend fun diagnose(videoId: String): List<StreamAttempt> = emptyList()
    }

    @Provides @Singleton
    fun playbackReporter(): PlaybackReporter = object : PlaybackReporter {
        override suspend fun reportStart(videoId: String) {}
        override suspend fun reportProgress(videoId: String, positionMs: Long) {}
        override suspend fun reportEnd(videoId: String, positionMs: Long) {}
    }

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

    @Provides @Singleton
    fun musicRepository(): MusicRepository = object : MusicRepository {
        private fun todo(): Nothing = throw UnsupportedOperationException("TEMP: MusicRepository не подключён")
        override suspend fun home(continuation: String?) = todo()
        override suspend fun search(query: String, filter: SearchFilter, continuation: String?) = todo()
        override suspend fun searchSuggestions(query: String) = todo()
        override suspend fun artist(id: String) = todo()
        override suspend fun album(id: String) = todo()
        override suspend fun playlist(id: String, continuation: String?) = todo()
        override suspend fun browse(endpoint: BrowseEndpoint) = todo()
        override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?) = todo()
        override suspend fun related(videoId: String) = todo()
        override suspend fun lyrics(videoId: String) = todo()
        override suspend fun track(videoId: String) = todo()
        override suspend fun moodsAndGenres() = todo()
        override suspend fun newReleases() = todo()
        override suspend fun charts() = todo()
        override suspend fun likedSongs(continuation: String?) = todo()
        override suspend fun history() = todo()
        override suspend fun libraryPlaylists() = todo()
        override suspend fun libraryAlbums() = todo()
        override suspend fun libraryArtists() = todo()
        override suspend fun rate(videoId: String, status: LikeStatus) {}
        override suspend fun createPlaylist(title: String) = todo()
        override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) = todo()
        override suspend fun removeFromPlaylist(playlistId: String, track: Track) = todo()
    }
}
