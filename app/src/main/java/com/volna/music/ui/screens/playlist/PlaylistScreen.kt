package com.volna.music.ui.screens.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Playlist
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.OverflowAction
import com.volna.music.ui.components.TracksDetailScreen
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

data class PlaylistUi(val saved: Boolean = false, val playlist: Playlist? = null, val tracks: List<Track> = emptyList(), val load: Load<Unit> = Load.Loading, val loadingMore: Boolean = false)

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val music: MusicRepository,
    private val coordinator: com.volna.music.ui.navigation.UiCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow(PlaylistUi())
    val state: StateFlow<PlaylistUi> = _state
    private var loadedId: String? = null
    private var continuation: String? = null

    fun load(id: String, force: Boolean = false) {
        if (!force && loadedId == id && _state.value.load is Load.Ready) return
        loadedId = id
        _state.value = PlaylistUi()
        viewModelScope.launch {
            runCatching { music.playlist(id) }.fold(
                { p ->
                    continuation = p.continuation
                    _state.value = PlaylistUi(playlist = p, tracks = p.tracks, load = Load.Ready(Unit))
                },
                { _state.value = PlaylistUi(load = Load.Error(it.userMessage())) },
            )
        }
    }

    /** «В библиотеку» / «Убрать»: like/like с playlistId. Состояние известно только в рамках экрана. */
    fun toggleSaved() {
        val st = _state.value
        val p = st.playlist ?: return
        val target = !st.saved
        _state.value = st.copy(saved = target)
        viewModelScope.launch {
            runCatching { music.rateAlbumOrPlaylist(p.id, if (target) LikeStatus.LIKE else LikeStatus.NONE) }
                .onSuccess { coordinator.message(if (target) "Плейлист добавлен в библиотеку" else "Плейлист убран из библиотеки") }
                .onFailure { e ->
                    _state.value = _state.value.copy(saved = !target)
                    coordinator.message(if (e is com.volna.music.domain.NotLoggedInException) "Войдите в аккаунт, чтобы пополнять библиотеку" else e.userMessage())
                }
        }
    }

    fun loadMore() {
        val id = loadedId ?: return
        val c = continuation ?: return
        if (_state.value.loadingMore) return
        _state.value = _state.value.copy(loadingMore = true)
        viewModelScope.launch {
            runCatching { music.playlist(id, c) }.fold(
                { p ->
                    continuation = p.continuation
                    _state.value = _state.value.copy(tracks = _state.value.tracks + p.tracks, loadingMore = false)
                },
                { continuation = null; _state.value = _state.value.copy(loadingMore = false) },
            )
        }
    }
}

@Composable
fun PlaylistScreen(
    id: String,
    vm: PlaylistViewModel = hiltViewModel(key = "playlist:$id"),
    actions: ActionsViewModel = hiltViewModel(),
) {
    LaunchedEffect(id) { vm.load(id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val now by actions.now.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val p = state.playlist
    val source = QueueSource.Playlist(id)
    val tracks = state.tracks

    TracksDetailScreen(
        title = p?.title ?: "",
        topBarTitle = p?.title ?: "Плейлист",
        coverUrl = p?.thumbnailUrl ?: tracks.firstOrNull()?.thumbnailUrl,
        subtitle = p?.author,
        meta = p?.let { it.trackCountText ?: tracksCountText(tracks.size) },
        load = when (val l = state.load) { Load.Loading -> Load.Loading; is Load.Error -> l; is Load.Ready -> Load.Ready(tracks) },
        onBack = nav.back,
        onPlay = { t -> if (t == null) actions.playAll(tracks, source = source) else actions.play(t, tracks, source) },
        onShuffle = { actions.playAll(tracks, shuffle = true, source = source) },
        onDownload = if (tracks.isEmpty() || !com.volna.music.ui.Features.downloads) null else ({ actions.download(tracks, p?.title ?: "") }),
        onTrackMenu = actions::menu,
        onRetry = { vm.load(id, force = true) },
        currentVideoId = now.videoId, isPlaying = now.isPlaying, downloads = downloads,
        numbered = false,
        onNearEnd = vm::loadMore,
        overflow = buildList {
            if (p != null) {
                add(OverflowAction("Волна по плейлисту") { actions.playWave(WaveSeed.ByPlaylist(p.id, p.title)) })
                if (!p.isEditable) add(OverflowAction(if (state.saved) "Убрать из библиотеки" else "Добавить в библиотеку") { vm.toggleSaved() })
                if (com.volna.music.ui.Features.downloads) add(OverflowAction("Скачать плейлист") { actions.download(tracks, p.title) })
                add(OverflowAction("Поделиться") { shareText(context, "${p.title}\nhttps://music.youtube.com/playlist?list=${p.id}") })
            }
        },
    )
}
