package com.volna.music.ui.screens.collection

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.LastKnownLibrary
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    /** Гость потому, что YouTube перестал принимать вход. */
    val sessionExpired: Boolean = false,
    /** Сохранённый вход ещё проверяется. */
    val checking: Boolean = false,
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

    /** Растёт при смене сессии: ответы, запрошенные прежней, отбрасываются. */
    private var epoch = 0
    private val lastKnown = music as? LastKnownLibrary

    val ui: StateFlow<CollectionUi> = combine(data, auth.state, downloadRepo.downloads, settings.settings, auth.sessionExpired) { d, a, dl, s, expired ->
        d.copy(guest = a is AuthState.Guest, sessionExpired = expired, downloads = dl, limitMb = s.storageLimitMb)
    }.combine(auth.sessionChecking) { d, checking -> d.copy(checking = checking && d.guest) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CollectionUi())

    init {
        viewModelScope.launch {
            coordinator.collectionRequest.filterNotNull().collect { tab ->
                select(tab)
                coordinator.consumeCollectionRequest()
            }
        }
        viewModelScope.launch { downloadRepo.downloads.collect { refreshUsed() } }
        // фоновая синхронизация с аккаунтом при входе в приложение — тихо обновляем списки
        viewModelScope.launch { coordinator.syncTick.drop(1).collect { refresh() } }
        viewModelScope.launch {
            // восстановление входа при запуске — не смена сессии
            auth.awaitRestored()
            // не auth.state: повторный вход в тот же аккаунт его не меняет
            launch(start = CoroutineStart.UNDISPATCHED) {
                auth.sessionChanges.distinctUntilChanged().drop(1).collect {
                    epoch++
                    data.update { CollectionUi(tab = it.tab) }
                    showLastKnown()
                    refresh()
                }
            }
            showLastKnown()
            refresh()
        }
    }

    /** Плейлисты и число лайков с прошлого раза, пока идёт запрос. */
    private suspend fun showLastKnown() {
        val cache = lastKnown ?: return
        val started = epoch
        val playlists = cache.lastPlaylists()
        val liked = cache.lastLiked()
        if (started != epoch) return
        data.update { s ->
            s.copy(
                playlists = if (playlists != null && s.playlists !is Load.Ready) Load.Ready(playlists) else s.playlists,
                likedCount = s.likedCount ?: liked?.size,
            )
        }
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
        val started = epoch
        viewModelScope.launch {
            runCatching { music.likedSongs() }
                .onSuccess { p -> if (started == epoch) data.update { it.copy(likedCount = p.items.size) } }
        }
    }

    fun retry() { loaded.remove(data.value.tab); ensureLoaded(data.value.tab) }

    private fun ensureLoaded(tab: CollectionTab) {
        if (tab == CollectionTab.Downloads || !loaded.add(tab)) return
        viewModelScope.launch {
            when (tab) {
                CollectionTab.Playlists -> load({ music.libraryPlaylists() }, tab, { it.playlists }) { s, v -> s.copy(playlists = v) }
                CollectionTab.Albums -> load({ music.libraryAlbums() }, tab, { it.albums }) { s, v -> s.copy(albums = v) }
                CollectionTab.Artists -> load({ music.libraryArtists() }, tab, { it.artists }) { s, v -> s.copy(artists = v) }
                CollectionTab.History -> load({ music.history() }, tab, { it.history }) { s, v -> s.copy(history = v) }
                CollectionTab.Downloads -> Unit
            }
        }
    }

    private suspend fun <T> load(block: suspend () -> T, tab: CollectionTab, get: (CollectionUi) -> Load<T>, set: (CollectionUi, Load<T>) -> CollectionUi) {
        val started = epoch
        // уже показанный список остаётся на месте, пока не придёт новый
        data.update { (if (get(it) is Load.Ready) it else set(it, Load.Loading)).copy(needsLogin = it.needsLogin - tab) }
        val result = runCatching { block() }
        if (started != epoch) return
        result.fold(
            { v -> data.update { set(it, Load.Ready(v)) } },
            { e ->
                data.update {
                    if (get(it) is Load.Ready && e !is NotLoggedInException) it
                    else set(it, Load.Error(e.userMessage())).copy(needsLogin = if (e is NotLoggedInException) it.needsLogin + tab else it.needsLogin)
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
