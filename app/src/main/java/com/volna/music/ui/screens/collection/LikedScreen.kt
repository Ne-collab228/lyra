package com.volna.music.ui.screens.collection

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.LastKnownLibrary
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.Load
import com.volna.music.ui.components.OverflowAction
import com.volna.music.ui.components.TracksDetailScreen
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.components.userMessage
import com.volna.music.ui.navigation.ActionsViewModel
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LikedUi(val tracks: List<Track> = emptyList(), val load: Load<Unit> = Load.Loading, val guest: Boolean = false, val expired: Boolean = false)

@HiltViewModel
class LikedViewModel @Inject constructor(
    private val music: MusicRepository,
    private val auth: AuthRepository,
    coordinator: com.volna.music.ui.navigation.UiCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow(LikedUi())
    val state: StateFlow<LikedUi> = _state
    private var continuation: String? = null
    private var loadingMore = false
    /** Растёт при каждой перезагрузке: ответы прежней отбрасываются. */
    private var epoch = 0
    /** Последняя загрузка не удалась: на экране прошлый список или ошибка. */
    private var failed = false

    init {
        load()
        // cookie обновились или вернулась связь: то, что не загрузилось, перечитывается
        viewModelScope.launch { coordinator.syncTick.drop(1).collect { if (failed) load(keepShown = true) } }
        viewModelScope.launch { auth.sessionChanges.distinctUntilChanged().drop(1).collect { load() } }
        // «вход не действует» может выясниться позже, без смены сессии (проверка при запуске), и исчезнуть после «Забыть вход»
        viewModelScope.launch { auth.sessionExpired.drop(1).collect { if (_state.value.guest) _state.value = _state.value.copy(expired = it) } }
    }

    fun load() = load(keepShown = false)

    private fun load(keepShown: Boolean) {
        val started = ++epoch
        continuation = null
        loadingMore = false
        failed = false
        if (!keepShown) _state.value = LikedUi()
        viewModelScope.launch {
            // сначала список с прошлого раза; продолжение — только из свежего ответа
            (music as? LastKnownLibrary)?.lastLiked()?.takeIf { it.isNotEmpty() }?.let {
                if (started == epoch) _state.value = LikedUi(it, Load.Ready(Unit))
            }
            val result = runCatching { music.likedSongs() }
            if (started != epoch) return@launch
            result.fold(
                { p -> continuation = p.continuation; _state.value = LikedUi(p.items, Load.Ready(Unit)) },
                { e ->
                    failed = true
                    if (_state.value.load is Load.Ready && e !is NotLoggedInException) return@fold
                    _state.value = LikedUi(load = Load.Error(e.userMessage()), guest = e is NotLoggedInException, expired = auth.sessionExpired.value)
                },
            )
        }
    }

    fun loadMore() {
        val c = continuation ?: return
        if (loadingMore) return
        loadingMore = true
        val started = epoch
        viewModelScope.launch {
            val result = runCatching { music.likedSongs(c) }
            if (started != epoch) return@launch
            result.onSuccess { p ->
                continuation = p.continuation
                _state.value = _state.value.copy(tracks = _state.value.tracks + p.items)
            }.onFailure { continuation = null }
            loadingMore = false
        }
    }
}

@Composable
fun LikedScreen(
    vm: LikedViewModel = hiltViewModel(),
    actions: ActionsViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val now by actions.now.collectAsStateWithLifecycle()
    val downloads by actions.downloads.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val tracks = state.tracks
    val source = QueueSource.Liked

    if (state.guest) {
        androidx.compose.foundation.layout.Box {
            EmptyState(
                Icons.Rounded.ThumbUp, if (state.expired) "Вход больше не действует" else "Войдите, чтобы увидеть лайки",
                "«Мне нравится» хранится в вашем аккаунте YouTube Music",
                actionLabel = if (state.expired) "Войти снова" else "Войти", onAction = { nav.push(Route.Login) },
            )
            com.volna.music.ui.components.BackButton(nav.back, androidx.compose.ui.Modifier.statusBarsPadding().padding(8.dp))
        }
        return
    }
    TracksDetailScreen(
        title = "Мне нравится", topBarTitle = "Мне нравится", coverUrl = null,
        subtitle = null,
        meta = if (state.load is Load.Ready) tracksCountText(tracks.size) else null,
        load = when (val l = state.load) { Load.Loading -> Load.Loading; is Load.Error -> l; is Load.Ready -> Load.Ready(tracks) },
        onBack = nav.back,
        onPlay = { t -> if (t == null) actions.playAll(tracks, source = source) else actions.play(t, tracks, source) },
        onShuffle = { actions.playAll(tracks, shuffle = true, source = source) },
        onDownload = if (tracks.isEmpty()) null else ({ actions.download(tracks, "Мне нравится") }),
        onTrackMenu = actions::menu,
        onRetry = vm::load,
        currentVideoId = now.videoId, isPlaying = now.isPlaying, downloads = downloads,
        numbered = false,
        onNearEnd = vm::loadMore,
        overflow = listOf(
            OverflowAction("Волна по любимому") { actions.playWave(WaveSeed.MyWave, WaveSettings(character = WaveCharacter.FAVORITE)) },
        ),
        coverIcon = Icons.Rounded.ThumbUp,
    )
}
