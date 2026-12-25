package com.volna.music.ui.screens.collection

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.CollectionTab
import com.volna.music.ui.navigation.UiCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class CollectionUi(
    val tab: CollectionTab = CollectionTab.Playlists,
    val guest: Boolean = true,
    val likedCount: Int? = null,
    val playlists: Load<List<PlaylistSummary>> = Load.Loading,
    val albums: Load<List<AlbumSummary>> = Load.Loading,
    val artists: Load<List<ArtistSummary>> = Load.Loading,
    val history: Load<List<Section>> = Load.Loading,
    /** Для вкладки пришёл NotLoggedInException. */
    val needsLogin: Set<CollectionTab> = emptySet(),
    val downloads: List<DownloadItem> = emptyList(),
    val usedBytes: Long = 0,
    val limitMb: Int = 0,
)

@HiltViewModel
class CollectionViewModel @Inject constructor(
    private val music: MusicRepository,
    private val downloadRepo: DownloadRepository,
    private val player: PlayerController,
    private val coordinator: UiCoordinator,
    settings: SettingsRepository,
    auth: AuthRepository,
) : ViewModel() {

    private val data = MutableStateFlow(CollectionUi())
    private val loaded = mutableSetOf<CollectionTab>()

    val ui: StateFlow<CollectionUi> = combine(data, auth.state, downloadRepo.downloads, settings.settings) { d, a, dl, s ->
        d.copy(guest = a is AuthState.Guest, downloads = dl, limitMb = s.storageLimitMb)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CollectionUi())

    private var lastAuth: Boolean? = null

    init {
        viewModelScope.launch {
            coordinator.collectionRequest.filterNotNull().collect { tab ->
                select(tab)
                coordinator.consumeCollectionRequest()
            }
        }
        viewModelScope.launch {
            auth.state.collect { a ->
                val loggedIn = a is AuthState.LoggedIn
                if (lastAuth != null && lastAuth != loggedIn) { loaded.clear(); data.update { CollectionUi(tab = it.tab) }; refresh() }
                lastAuth = loggedIn
            }
        }
        viewModelScope.launch { downloadRepo.downloads.collect { refreshUsed() } }
        // фоновая синхронизация с аккаунтом при входе в приложение — тихо обновляем списки
        viewModelScope.launch { coordinator.syncTick.drop(1).collect { refresh() } }
        refresh()
    }

    private fun refreshUsed() {
        viewModelScope.launch { data.update { it.copy(usedBytes = runCatching { downloadRepo.usedBytes() }.getOrDefault(0)) } }
    }

    fun select(tab: CollectionTab) {
        data.update { it.copy(tab = tab) }
        ensureLoaded(tab)
    }

    fun refresh() {
        loaded.clear()
        ensureLoaded(data.value.tab)
        viewModelScope.launch {
            runCatching { music.likedSongs() }
                .onSuccess { p -> data.update { it.copy(likedCount = p.items.size) } }
        }
    }

    fun retry() { loaded.remove(data.value.tab); ensureLoaded(data.value.tab) }

    private fun ensureLoaded(tab: CollectionTab) {
        if (tab == CollectionTab.Downloads || !loaded.add(tab)) return
        viewModelScope.launch {
            when (tab) {
                CollectionTab.Playlists -> load({ music.libraryPlaylists() }, tab) { s, v -> s.copy(playlists = v) }
                CollectionTab.Albums -> load({ music.libraryAlbums() }, tab) { s, v -> s.copy(albums = v) }
                CollectionTab.Artists -> load({ music.libraryArtists() }, tab) { s, v -> s.copy(artists = v) }
                CollectionTab.History -> load({ music.history() }, tab) { s, v -> s.copy(history = v) }
                CollectionTab.Downloads -> Unit
            }
        }
    }

    private suspend fun <T> load(block: suspend () -> T, tab: CollectionTab, set: (CollectionUi, Load<T>) -> CollectionUi) {
        data.update { set(it, Load.Loading).copy(needsLogin = it.needsLogin - tab) }
        runCatching { block() }.fold(
            { v -> data.update { set(it, Load.Ready(v)) } },
            { e ->
                data.update {
                    set(it, Load.Error(e.userMessage())).copy(needsLogin = if (e is NotLoggedInException) it.needsLogin + tab else it.needsLogin)
                }
            },
        )
    }

    fun createPlaylist(title: String) {
        viewModelScope.launch {
            runCatching { music.createPlaylist(title) }
                .onSuccess { coordinator.message("Плейлист «$title» создан"); loaded.remove(CollectionTab.Playlists); ensureLoaded(CollectionTab.Playlists) }
                .onFailure { coordinator.message(it.userMessage()) }
        }
    }

    fun playLiked() {
        viewModelScope.launch {
            runCatching { music.likedSongs() }
                .onSuccess { if (it.items.isNotEmpty()) player.playQueue(it.items, 0, QueueSource.Liked) else coordinator.message("Лайков пока нет") }
                .onFailure { coordinator.message(it.userMessage()) }
        }
    }

    fun favoriteWave() = player.playWave(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.FAVORITE))

    /** Играбельные загрузки в порядке списка. Берутся из репозитория: в [data] загрузок нет, они подмешиваются только в [ui]. */
    private fun doneDownloads() =
        downloadRepo.downloads.value.filter { it.status == com.volna.music.domain.DownloadStatus.DONE }.map { it.track }

    fun playDownload(track: Track) {
        val list = doneDownloads()
        val i = list.indexOfFirst { it.videoId == track.videoId }
        if (i >= 0) player.playQueue(list, i, QueueSource.Downloads)
    }

    fun playAllDownloads(shuffle: Boolean) {
        val list = doneDownloads()
        if (list.isNotEmpty()) player.playQueue(if (shuffle) list.shuffled() else list, 0, QueueSource.Downloads)
    }

    fun removeDownloads(ids: List<String>) {
        viewModelScope.launch {
            runCatching { downloadRepo.remove(ids) }
                .onSuccess { coordinator.message(if (ids.size == 1) "Загрузка удалена" else "Загрузки удалены") }
        }
    }

    fun menu(track: Track) = coordinator.showTrackMenu(track)
}
