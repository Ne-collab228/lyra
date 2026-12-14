package com.volna.music.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.volna.music.domain.DownloadItem
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.ItemActions
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Что сейчас играет — для подсветки строк в списках (без обновлений каждые 500 мс). */
data class NowPlaying(val videoId: String? = null, val isPlaying: Boolean = false)

/** Что экраны могут «попросить» у навигации. */
@Stable
class Navigator(
    val push: (Route) -> Unit = {},
    val selectTab: (Tab) -> Unit = {},
    val back: () -> Unit = {},
    val openPlayer: () -> Unit = {},
) {
    fun openArtist(id: String) = push(Route.Artist(id))
    fun openAlbum(id: String) = push(Route.Album(id))
    fun openPlaylist(id: String) = push(Route.Playlist(id))
}

val LocalNavigator = compositionLocalOf { Navigator() }

/** Общие действия над контентом (воспроизведение, меню, скачивание), доступные любому экрану. */
@HiltViewModel
class ActionsViewModel @Inject constructor(
    val coordinator: UiCoordinator,
    private val player: PlayerController,
    downloadRepo: DownloadRepository,
) : ViewModel() {

    val now: StateFlow<NowPlaying> = player.state
        .map { NowPlaying(it.current?.videoId, it.isPlaying) }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NowPlaying())

    val downloads: StateFlow<Map<String, DownloadItem>> = downloadRepo.downloads
        .map { list -> list.associateBy { it.track.videoId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun play(track: Track, queue: List<Track>, source: QueueSource = QueueSource.Other) {
        val tracks = queue.ifEmpty { listOf(track) }
        val i = tracks.indexOfFirst { it.videoId == track.videoId }.coerceAtLeast(0)
        player.playQueue(tracks, i, source)
    }

    fun playAll(tracks: List<Track>, shuffle: Boolean = false, source: QueueSource = QueueSource.Other) {
        if (tracks.isEmpty()) return
        val list = if (shuffle) tracks.shuffled() else tracks
        player.setShuffle(false)
        player.playQueue(list, 0, source)
    }

    fun playWave(seed: WaveSeed, settings: com.volna.music.domain.WaveSettings? = null) = player.playWave(seed, settings)

    fun menu(track: Track) = coordinator.showTrackMenu(track)
    fun download(tracks: List<Track>, title: String = "") = coordinator.download(tracks, title)
    fun openArtists(artists: List<com.volna.music.domain.model.ArtistRef>) = coordinator.openArtists(artists)
}

@Composable
fun rememberItemActions(source: QueueSource = QueueSource.Other): ItemActions {
    val nav = LocalNavigator.current
    val vm = hiltViewModel<ActionsViewModel>()
    return remember(nav, vm, source) {
        ItemActions(
            playTrack = { t, q -> vm.play(t, q, source) },
            openAlbum = nav::openAlbum,
            openArtist = nav::openArtist,
            openPlaylist = nav::openPlaylist,
            openMore = { s -> s.more?.let { nav.push(Route.Browse(it.browseId, it.params, s.title)) } },
            trackMenu = vm::menu,
            openArtists = vm::openArtists,
        )
    }
}
