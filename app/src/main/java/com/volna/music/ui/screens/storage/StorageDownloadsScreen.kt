package com.volna.music.ui.screens.storage

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.data.storage.DownloadedFile
import com.volna.music.domain.model.AudioQuality
import com.volna.music.ui.components.BackButton
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.EmptyState
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.PlayingBars
import com.volna.music.ui.components.ScrollingText
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.components.glass
import com.volna.music.ui.components.title
import com.volna.music.ui.components.tracksCountText
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.theme.Motion
import com.volna.music.ui.theme.volna

@Composable
fun StorageDownloadsScreen(vm: StorageDownloadsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    StorageDownloadsContent(
        ui, onBack = { if (ui.selecting) vm.clearSelection() else nav.back() },
        onSort = vm::sort, onToggle = vm::toggle, onSelectAll = vm::selectAll, onClearSelection = vm::clearSelection, onDelete = vm::delete,
        onPlay = vm::play, nowVideoId = now.videoId, nowPlaying = now.isPlaying,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StorageDownloadsContent(
    ui: DownloadsUi,
    onBack: () -> Unit,
    onSort: (DownloadSort) -> Unit,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDelete: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
    onPlay: (String) -> Unit = {},
    nowVideoId: String? = null,
    nowPlaying: Boolean = false,
) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = LocalChromeBottomPadding.current
    var confirm by remember { mutableStateOf<Set<String>?>(null) }
    val colors = MaterialTheme.colorScheme

    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = top, bottom = bottom + if (ui.selecting) 96.dp else 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BackButton(onBack)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Скачанное", style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold))
                        if (ui.loaded && ui.tracks.isNotEmpty()) Text(
                            "${tracksCountText(ui.tracks.size)} · ${formatBytes(ui.totalBytes)}",
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        )
                    }
                    if (ui.tracks.isNotEmpty()) TextButton(onClick = if (ui.selecting) onClearSelection else onSelectAll) { Text(if (ui.selecting) "Снять" else "Выбрать все") }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    DownloadSort.entries.forEach { s ->
                        FilterChip(selected = ui.sort == s, onClick = { onSort(s) }, label = { Text(s.label) })
                    }
                }
            }
            if (ui.loaded && ui.tracks.isEmpty()) item {
                EmptyState(Icons.Rounded.Storage, "Пока ничего не скачано", "Скачанные треки появятся здесь с размерами.", Modifier.padding(top = 48.dp))
            }
            items(ui.sorted, key = { it.videoId }) { t ->
                val selected = t.videoId in ui.selected
                TrackLine(
                    t, selected, ui.selecting,
                    Modifier.padding(horizontal = 16.dp, vertical = 3.dp)
                        .combinedClickable(onLongClick = { onToggle(t.videoId) }) { if (ui.selecting) onToggle(t.videoId) else onPlay(t.videoId) },
                    onCheck = { onToggle(t.videoId) },
                    onDelete = { confirm = setOf(t.videoId) },
                    isCurrent = t.videoId == nowVideoId, isPlaying = nowPlaying,
                )
            }
        }

        AnimatedVisibility(
            ui.selecting, Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(Motion.Short)) + slideInVertically(tween(Motion.Medium, easing = Motion.Emphasized)) { it / 2 },
            exit = fadeOut(tween(Motion.Short)) + slideOutVertically(tween(Motion.Short)) { it / 2 },
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = bottom + 12.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), density = 0.7f).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Выбрано: ${ui.selected.size}", style = MaterialTheme.typography.titleSmall)
                    Text(formatBytes(ui.selectedBytes), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = onClearSelection) { Text("Отмена") }
                TextButton(onClick = { confirm = ui.selected }) { Text("Удалить", color = colors.error) }
            }
        }
    }

    confirm?.let { ids ->
        val picked = ui.tracks.filter { it.videoId in ids }
        ConfirmDialog(
            if (picked.size == 1) "Удалить «${picked.first().title}»?" else "Удалить выбранное?",
            "${tracksCountText(picked.size)}, ${formatBytes(picked.sumOf { it.bytes })}. Офлайн они перестанут играть.",
            "Удалить", { onDelete(ids); confirm = null }, { confirm = null },
        )
    }
}

@Composable
private fun TrackLine(
    t: DownloadedFile, selected: Boolean, selecting: Boolean, modifier: Modifier, onCheck: () -> Unit,
    onDelete: () -> Unit, isCurrent: Boolean, isPlaying: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).glass(RoundedCornerShape(20.dp), density = if (selected) 0.8f else 0.35f)
            .padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = if (selecting) 10.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Checkbox(selected, onCheckedChange = { onCheck() })
            Spacer(Modifier.width(4.dp))
        }
        Box(contentAlignment = Alignment.Center) {
            Cover(t.coverUrl, t.videoId, Modifier.size(48.dp), RoundedCornerShape(10.dp))
            if (isCurrent) Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) { PlayingBars(isPlaying, color = Color.White) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ScrollingText(
                t.title, style = MaterialTheme.typography.titleSmall,
                color = if (isCurrent) MaterialTheme.volna.accentText else colors.onSurface, active = isCurrent,
            )
            val q = runCatching { AudioQuality.valueOf(t.quality).title }.getOrDefault(t.quality)
            Text(
                listOf(t.artist.takeIf { it.isNotBlank() }, q).filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatBytes(t.bytes), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        if (!selecting) IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.DeleteOutline, "Удалить загрузку ${t.title}", tint = colors.onSurfaceVariant)
        }
    }
}
