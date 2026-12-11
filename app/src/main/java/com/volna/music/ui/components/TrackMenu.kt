package com.volna.music.ui.components

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlayerController
import com.volna.music.domain.WaveSeed
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Track
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.UiCoordinator
import com.volna.music.ui.theme.volna
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TrackMenuViewModel @Inject constructor(
    val coordinator: UiCoordinator,
    private val player: PlayerController,
    private val music: MusicRepository,
    private val bus: PlaybackEventBus,
) : ViewModel() {
    private val _playlists = MutableStateFlow<Load<List<PlaylistSummary>>>(Load.Loading)
    val playlists: StateFlow<Load<List<PlaylistSummary>>> = _playlists

    fun playNext(t: Track) { player.playNext(t); coordinator.message("Будет играть следующим") }
    fun addToQueue(t: Track) { player.addToQueue(listOf(t)); coordinator.message("Добавлено в очередь") }
    fun wave(t: Track) = player.playWave(WaveSeed.ByTrack(t))
    fun download(t: Track) = coordinator.download(listOf(t), t.title)
    fun toggleLike(t: Track) = coordinator.toggleLike(t)

    fun loadPlaylists() {
        _playlists.value = Load.Loading
        viewModelScope.launch {
            _playlists.value = runCatching { music.libraryPlaylists() }
                .fold({ Load.Ready(it) }, { Load.Error(it.userMessage()) })
        }
    }

    fun addTo(playlist: PlaylistSummary, t: Track) {
        viewModelScope.launch {
            runCatching { music.addToPlaylist(playlist.id, listOf(t.videoId)) }
                .onSuccess {
                    bus.emit(PlaybackEvent.AddedToPlaylist(t, player.state.value.source))
                    coordinator.message("Добавлено в «${playlist.title}»")
                }
                .onFailure { coordinator.message(it.userMessage()) }
        }
    }

    fun createAndAdd(title: String, t: Track) {
        viewModelScope.launch {
            runCatching {
                val id = music.createPlaylist(title)
                music.addToPlaylist(id, listOf(t.videoId))
            }.onSuccess {
                bus.emit(PlaybackEvent.AddedToPlaylist(t, player.state.value.source))
                coordinator.message("Плейлист «$title» создан")
            }.onFailure { coordinator.message(it.userMessage()) }
        }
    }
}

/** Хост меню трека и выбора плейлиста: ставится один раз в корне. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenuHost(vm: TrackMenuViewModel = hiltViewModel()) {
    val coordinator = vm.coordinator
    val track by coordinator.menuTrack.collectAsStateWithLifecycle()
    val addTo by coordinator.addToPlaylist.collectAsStateWithLifecycle()
    val likes by coordinator.likes.collectAsStateWithLifecycle()
    val context = LocalContext.current

    track?.let { t ->
        val liked = coordinator.effectiveLike(t, likes) == LikeStatus.LIKE
        ModalBottomSheet(
            onDismissRequest = coordinator::dismissTrackMenu,
            sheetState = rememberModalBottomSheetState(),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(t.thumbnailUrl, t.title, Modifier.size(56.dp), RoundedCornerShape(12.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artistsText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val close = coordinator::dismissTrackMenu
                MenuItem(Icons.Rounded.PlaylistPlay, "Играть следом") { vm.playNext(t); close() }
                MenuItem(Icons.Rounded.QueueMusic, "Добавить в очередь") { vm.addToQueue(t); close() }
                MenuItem(com.volna.music.ui.components.WaveIcon, "Волна по треку") { vm.wave(t); close() }
                MenuItem(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Убрать из «Мне нравится»" else "В «Мне нравится»") { vm.toggleLike(t); close() }
                MenuItem(Icons.Rounded.Download, "Скачать") { vm.download(t); close() }
                MenuItem(Icons.Rounded.PlaylistAdd, "Добавить в плейлист") { close(); vm.loadPlaylists(); coordinator.showAddToPlaylist(t) }
                t.artists.firstOrNull { it.id != null }?.let { a ->
                    MenuItem(Icons.Rounded.Person, "К артисту: ${a.name}") { close(); coordinator.navigate(Route.Artist(a.id!!)) }
                }
                t.album?.let { al ->
                    MenuItem(Icons.Rounded.Album, "К альбому: ${al.title}") { close(); coordinator.navigate(Route.Album(al.id)) }
                }
                MenuItem(Icons.Rounded.Share, "Поделиться") {
                    close()
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "${t.title} — ${t.artistsText}\nhttps://music.youtube.com/watch?v=${t.videoId}")
                    }
                    context.startActivity(Intent.createChooser(send, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    addTo?.let { t -> AddToPlaylistSheet(t, vm) }
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddToPlaylistSheet(track: Track, vm: TrackMenuViewModel) {
    val state by vm.playlists.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    val close = vm.coordinator::dismissAddToPlaylist
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Text("Добавить в плейлист", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            MenuItem(Icons.Rounded.Add, "Новый плейлист") { creating = true }
            when (val s = state) {
                Load.Loading -> ListSkeleton(3)
                is Load.Error -> ErrorState(s.message, vm::loadPlaylists)
                is Load.Ready -> LazyColumn {
                    items(s.data, key = { it.id }) { p ->
                        EntityRow(p.thumbnailUrl, p.title, p.subtitle, RoundedCornerShape(12.dp), { vm.addTo(p, track); close() })
                    }
                }
            }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("Новый плейлист") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Название") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.createAndAdd(name.trim(), track); creating = false; close() }) { Text("Создать") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Отмена") } },
        )
    }
}
