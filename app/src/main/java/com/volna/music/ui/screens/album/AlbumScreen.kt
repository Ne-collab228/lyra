package com.volna.music.ui.screens.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.Album
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.OverflowAction
import com.volna.music.ui.components.TracksDetailScreen
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.shareText
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.LocalNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AlbumViewModel @Inject constructor(private val music: MusicRepository) : ViewModel() {
    private val _state = MutableStateFlow<Load<Album>>(Load.Loading)
    val state: StateFlow<Load<Album>> = _state
    private var loadedId: String? = null

    fun load(id: String, force: Boolean = false) {
        if (!force && loadedId == id && _state.value is Load.Ready) return
        loadedId = id
        _state.value = Load.Loading
        viewModelScope.launch {
            _state.value = runCatching { music.album(id) }.fold({ Load.Ready(it) }, { Load.Error(it.userMessage()) })
        }
    }
}

@Composable
fun AlbumScreen(
    id: String,
    vm: AlbumViewModel = hiltViewModel(key = "album:$id"),
    actions: ActionsViewModel = hiltViewModel(),
) {
    LaunchedEffect(id) { vm.load(id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val now by actions.now.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val album = (state as? Load.Ready)?.data
    val tracks = album?.tracks.orEmpty()
    val source = QueueSource.Album(id)

    TracksDetailScreen(
        title = album?.title ?: "",
        topBarTitle = album?.title ?: "Альбом",
        coverUrl = album?.thumbnailUrl,
        subtitle = album?.artists?.joinToString { it.name },
        meta = album?.let {
            listOfNotNull(it.type, it.year, tracksCountText(it.tracks.size),
                it.tracks.sumOf { t -> t.durationMs ?: 0L }.takeIf { ms -> ms > 0 }?.let { ms -> "${ms / 60_000} мин" }).joinToString(" · ")
        },
        load = when (val s = state) { Load.Loading -> Load.Loading; is Load.Error -> s; is Load.Ready -> Load.Ready(s.data.tracks) },
        onBack = nav.back,
        onPlay = { t -> if (t == null) actions.playAll(tracks, source = source) else actions.play(t, tracks, source) },
        onShuffle = { actions.playAll(tracks, shuffle = true, source = source) },
        onDownload = if (tracks.isEmpty()) null else ({ actions.download(tracks, album?.title ?: "") }),
        onTrackMenu = actions::menu,
        onRetry = { vm.load(id, force = true) },
        currentVideoId = now.videoId, isPlaying = now.isPlaying, downloads = downloads,
        overflow = buildList {
            if (album != null) {
                add(OverflowAction("Волна по альбому") { actions.playWave(WaveSeed.ByAlbum(album.id, album.title)) })
                add(OverflowAction("Скачать альбом") { actions.download(tracks, album.title) })
                add(OverflowAction("Поделиться") {
                    shareText(context, "${album.title} — ${album.artists.joinToString { it.name }}\nhttps://music.youtube.com/playlist?list=${album.playlistId ?: album.id}")
                })
            }
        },
    )
}
