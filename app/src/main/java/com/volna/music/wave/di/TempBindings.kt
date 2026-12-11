// TEMP: удалить при интеграции
package com.volna.music.wave.di

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File
import javax.inject.Singleton

/** Фейки чужих интерфейсов, чтобы Hilt собирал граф в worktree модуля wave. */
@Module
@InstallIn(SingletonComponent::class)
object TempBindings {
    @Provides @Singleton fun music(): MusicRepository = TempMusicRepository()
    @Provides @Singleton fun downloads(): DownloadRepository = TempDownloadRepository()
    @Provides @Singleton fun network(): NetworkMonitor = object : NetworkMonitor {
        override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
        override val isWifi: StateFlow<Boolean> = MutableStateFlow(true)
    }
    @Provides @Singleton fun settings(): SettingsRepository = object : SettingsRepository {
        private val s = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = s
        override suspend fun update(transform: (AppSettings) -> AppSettings) { s.value = transform(s.value) }
    }
}

/** Точка входа, чтобы Dagger проверял граф движка. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WaveEntryPoint {
    fun waveEngine(): WaveEngine
}

private class TempDownloadRepository : DownloadRepository {
    override val downloads: StateFlow<List<DownloadItem>> = MutableStateFlow(emptyList())
    override fun status(videoId: String): Flow<DownloadStatus?> = emptyFlow()
    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {}
    override suspend fun remove(videoIds: List<String>) {}
    override suspend fun usedBytes(): Long = 0
    override suspend fun localFile(videoId: String): File? = null
    override suspend fun downloadedTracks(): List<Track> = emptyList()
}

private class TempMusicRepository : MusicRepository {
    override suspend fun home(continuation: String?) = Page<Section>(emptyList())
    override suspend fun search(query: String, filter: SearchFilter, continuation: String?) = SearchResults(emptyList())
    override suspend fun searchSuggestions(query: String): List<String> = emptyList()
    override suspend fun artist(id: String) = Artist(id, id)
    override suspend fun album(id: String) = Album(id, null, id, emptyList(), tracks = emptyList())
    override suspend fun playlist(id: String, continuation: String?) = Playlist(id, id, tracks = emptyList())
    override suspend fun browse(endpoint: BrowseEndpoint): List<Section> = emptyList()
    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?) = Page<Track>(emptyList())
    override suspend fun related(videoId: String): List<Section> = emptyList()
    override suspend fun lyrics(videoId: String): Lyrics? = null
    override suspend fun track(videoId: String) = Track(videoId, videoId)
    override suspend fun moodsAndGenres(): List<MoodCategory> = emptyList()
    override suspend fun newReleases(): List<Section> = emptyList()
    override suspend fun charts(): List<Section> = emptyList()
    override suspend fun likedSongs(continuation: String?): Page<Track> = throw NotLoggedInException()
    override suspend fun history(): List<Section> = throw NotLoggedInException()
    override suspend fun libraryPlaylists(): List<PlaylistSummary> = throw NotLoggedInException()
    override suspend fun libraryAlbums(): List<AlbumSummary> = throw NotLoggedInException()
    override suspend fun libraryArtists(): List<ArtistSummary> = throw NotLoggedInException()
    override suspend fun rate(videoId: String, status: LikeStatus) {}
    override suspend fun createPlaylist(title: String): String = ""
    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {}
    override suspend fun removeFromPlaylist(playlistId: String, track: Track) {}
}
