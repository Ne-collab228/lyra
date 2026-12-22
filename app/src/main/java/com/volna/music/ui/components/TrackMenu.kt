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
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp as ThumbUpOutline
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.outlined.ThumbDown as ThumbDownOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.model.AudioQuality
import com.volna.music.ui.theme.SheetShape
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
    private val settingsRepo: SettingsRepository,
) : ViewModel() {
    private val _playlists = MutableStateFlow<Load<List<PlaylistSummary>>>(Load.Loading)
    val playlists: StateFlow<Load<List<PlaylistSummary>>> = _playlists

    fun playNext(t: Track) { player.playNext(t); coordinator.message("Будет играть следующим") }
    fun addToQueue(t: Track) { player.addToQueue(listOf(t)); coordinator.message("Добавлено в очередь") }
    fun markDropout() { player.markDropout(); coordinator.message("Отмечено в журнале") }
    fun wave(t: Track) = player.playWave(WaveSeed.ByTrack(t))
    fun download(t: Track) = coordinator.download(listOf(t), t.title)
    fun toggleLike(t: Track) = coordinator.toggleLike(t)
    fun dislike(t: Track) {
        coordinator.rate(t, LikeStatus.DISLIKE)
        coordinator.message("Трек скрыт, такие реже", "Отменить") { coordinator.rate(t, LikeStatus.NONE) }
    }

    val settings = settingsRepo.settings
    fun setStreamQuality(wifi: Boolean, q: AudioQuality) {
        viewModelScope.launch {
            settingsRepo.update { if (wifi) it.copy(streamQualityWifi = q) else it.copy(streamQualityMobile = q) }
        }
    }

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
    var streamQuality by remember { mutableStateOf(false) }
    if (streamQuality) StreamQualityDialog(vm) { streamQuality = false }

    track?.let { t ->
        val liked = coordinator.effectiveLike(t, likes) == LikeStatus.LIKE
        ModalBottomSheet(
            onDismissRequest = coordinator::dismissTrackMenu,
            sheetState = rememberModalBottomSheetState(),
            containerColor = com.volna.music.ui.theme.sheetContainerColor, shape = SheetShape,
        ) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(t.thumbnailUrl, t.title, Modifier.size(60.dp), RoundedCornerShape(16.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        ScrollingText(t.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold))
                        Text(t.artistsDisplay, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val close = coordinator::dismissTrackMenu
                MenuItem(Icons.Rounded.PlaylistPlay, "Играть следом", 1) { vm.playNext(t); close() }
                MenuItem(Icons.Rounded.QueueMusic, "Добавить в очередь", 2) { vm.addToQueue(t); close() }
                MenuItem(com.volna.music.ui.components.WaveIcon, "Волна по треку", 3) { vm.wave(t); close() }
                MenuItem(if (liked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUpOutline, if (liked) "Убрать из «Мне нравится»" else "В «Мне нравится»", 4) { vm.toggleLike(t); close() }
                if (com.volna.music.ui.Features.downloads) MenuItem(Icons.Rounded.Download, "Скачать", 5) { vm.download(t); close() }
                MenuItem(Icons.Rounded.PlaylistAdd, "Добавить в плейлист", 6) { close(); vm.loadPlaylists(); coordinator.showAddToPlaylist(t) }
                if (t.artists.any { it.id != null }) {
                    val label = if (t.artists.size == 1) "К исполнителю: ${t.artists[0].name}" else "К исполнителю"
                    MenuItem(Icons.Rounded.Person, label, 7) { close(); coordinator.openArtists(t.artists) }
                }
                t.album?.let { al ->
                    MenuItem(Icons.Rounded.Album, "К альбому: ${al.title}", 8) { close(); coordinator.navigate(Route.Album(al.id)) }
                }
                MenuItem(Icons.Outlined.ThumbDownOutline, "Не нравится", 9) { vm.dislike(t); close() }
                MenuItem(Icons.Rounded.GraphicEq, "Качество потока", 10) { close(); streamQuality = true }
                MenuItem(Icons.Rounded.Flag, "Отметить обрыв звука", 11) { vm.markDropout(); close() }
                MenuItem(Icons.Rounded.Share, "Поделиться", 12) {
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
private fun MenuItem(icon: ImageVector, label: String, index: Int = 0, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().staggerIn(index).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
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
        containerColor = com.volna.music.ui.theme.sheetContainerColor, shape = SheetShape,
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
            modifier = Modifier.popIn(),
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

/** Качество потока: отдельно для Wi-Fi и мобильной сети (то же, что в настройках). */
@Composable
private fun StreamQualityDialog(vm: TrackMenuViewModel, onDismiss: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    AlertDialog(
        modifier = Modifier.popIn(),
        onDismissRequest = onDismiss,
        title = { Text("Качество потока") },
        text = {
            Column {
                QualityGroup("По Wi-Fi", settings.streamQualityWifi) { vm.setStreamQuality(true, it) }
                Spacer(Modifier.height(12.dp))
                QualityGroup("По мобильной сети", settings.streamQualityMobile) { vm.setStreamQuality(false, it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } },
    )
}

@Composable
private fun QualityGroup(title: String, selected: AudioQuality, onSelect: (AudioQuality) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
        AudioQuality.entries.forEach { q ->
            PillChip(q.title, q == selected, { onSelect(q) }, Modifier, height = 36.dp)
        }
    }
}
