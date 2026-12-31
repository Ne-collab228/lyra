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
import com.volna.music.domain.model.displayNames
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.OverflowAction
import com.volna.music.ui.components.TracksDetailScreen
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.shareText
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AlbumViewModel @Inject constructor(
    private val music: MusicRepository,
    private val coordinator: com.volna.music.ui.navigation.UiCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow<Load<Album>>(Load.Loading)
    val state: StateFlow<Load<Album>> = _state
    private var loadedId: String? = null
    private var loading: Job? = null

    fun load(id: String, force: Boolean = false) {
        if (!force && loadedId == id && _state.value is Load.Ready) return
        loadedId = id
        _state.value = Load.Loading
        loading?.cancel()
        loading = viewModelScope.launch {
            val album = runCatchingCancellable { music.album(id) }.getOrElse { _state.value = Load.Error(it.userMessage()); return@launch }
            // альбом показываем сразу; песни вместо клипов — это второй запрос, строки подменятся, когда он придёт.
            // Нажатый раньше клип всё равно заиграет песней: плеер спросит сам
            _state.value = Load.Ready(album)
            val tracks = runCatchingCancellable { music.withSongs(album).tracks }.getOrNull() ?: return@launch
            (_state.value as? Load.Ready)?.data?.takeIf { it.id == album.id }?.let { _state.value = Load.Ready(it.copy(tracks = tracks)) }
        }
    }

    /** «Скачать» до ответа о песнях ждёт его: иначе скачались бы клипы. */
    fun whenSongs(action: (List<Track>) -> Unit) {
        viewModelScope.launch {
            loading?.join()
            (_state.value as? Load.Ready)?.data?.let { action(it.tracks) }
        }
    }

    /** «В библиотеку» / «Убрать из библиотеки»: like/like с playlistId альбома. */
    fun toggleLibrary() {
        val cur = (_state.value as? Load.Ready)?.data ?: return
        val playlistId = cur.playlistId ?: run { coordinator.message("Этот альбом нельзя добавить в библиотеку"); return }
        val target = !cur.isLiked
        _state.value = Load.Ready(cur.copy(isLiked = target))
        viewModelScope.launch {
            runCatching { music.rateAlbumOrPlaylist(playlistId, if (target) LikeStatus.LIKE else LikeStatus.NONE) }
                .onSuccess { coordinator.message(if (target) "Альбом добавлен в библиотеку" else "Альбом убран из библиотеки") }
                .onFailure { e ->
                    (_state.value as? Load.Ready)?.data?.takeIf { it.id == cur.id }?.let { _state.value = Load.Ready(it.copy(isLiked = !target)) }
                    coordinator.message(if (e is com.volna.music.domain.NotLoggedInException) "Войдите в аккаунт, чтобы пополнять библиотеку" else e.userMessage())
                }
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
        subtitle = album?.artists?.displayNames(),
        onSubtitleClick = album?.artists?.takeIf { l -> l.any { it.id != null } }?.let { l -> { actions.openArtists(l) } },
        meta = album?.let {
            listOfNotNull(it.type, it.year, tracksCountText(it.tracks.size),
                it.tracks.sumOf { t -> t.durationMs ?: 0L }.takeIf { ms -> ms > 0 }?.let { ms -> "${ms / 60_000} мин" }).joinToString(" · ")
        },
        load = when (val s = state) { Load.Loading -> Load.Loading; is Load.Error -> s; is Load.Ready -> Load.Ready(s.data.tracks) },
        onBack = nav.back,
        onPlay = { t -> if (t == null) actions.playAll(tracks, source = source) else actions.play(t, tracks, source) },
        onShuffle = { actions.playAll(tracks, shuffle = true, source = source) },
        onDownload = if (tracks.isEmpty() || !com.volna.music.ui.Features.downloads) null else ({ vm.whenSongs { actions.download(it, album?.title ?: "") } }),
        onTrackMenu = actions::menu,
        onRetry = { vm.load(id, force = true) },
        currentVideoId = now.videoId, isPlaying = now.isPlaying, downloads = downloads,
        overflow = buildList {
            if (album != null) {
                add(OverflowAction("Волна по альбому") { actions.playWave(WaveSeed.ByAlbum(album.id, album.title)) })
                add(OverflowAction(if (album.isLiked) "Убрать из библиотеки" else "Добавить в библиотеку") { vm.toggleLibrary() })
                if (com.volna.music.ui.Features.downloads) add(OverflowAction("Скачать альбом") { vm.whenSongs { actions.download(it, album.title) } })
                add(OverflowAction("Поделиться") {
                    shareText(context, "${album.title} — ${album.artists.joinToString { it.name }}\nhttps://music.youtube.com/playlist?list=${album.playlistId ?: album.id}")
                })
            }
        },
    )
}
