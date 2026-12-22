package com.volna.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbDownOffAlt
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.volna.music.domain.RepeatMode
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.icon
import com.volna.music.ui.components.isLiked
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.screens.player.LyricsSheetContent
import com.volna.music.ui.screens.player.PlayerViewModel
import com.volna.music.ui.screens.player.QueueSheetContent
import com.volna.music.ui.screens.player.SeekBar
import com.volna.music.ui.screens.player.SleepTimerDialog
import com.volna.music.ui.screens.player.label

/** Полный плеер для широкого окна: слева обложка и управление, справа переключаемые «Очередь» и «Текст». */
@Composable
fun DesktopFullPlayer(onCollapse: () -> Unit, vm: PlayerViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val container = LocalDesktopContainer.current
    var tab by remember { mutableStateOf(0) }
    var sleep by remember { mutableStateOf(false) }
    var outputMenu by remember { mutableStateOf(false) }
    var outputs by remember { mutableStateOf<List<com.volna.music.desktop.audio.OutputDevice>>(emptyList()) }
    val track = ui.track
    LaunchedEffect(track?.videoId, tab) { if (tab == 1) vm.loadLyrics() }
    LaunchedEffect(outputMenu) { if (outputMenu) outputs = runCatching { container.audio.outputs() }.getOrDefault(emptyList()) }

    val palette = rememberCoverPalette(track?.thumbnailUrl, track?.title ?: "lyra")
    val auraColors = listOf(palette.dominant.aura(), palette.vibrant.aura(), palette.dominant.aura(0.26f, 0.5f))
    AuraBackground(auraColors, soft = true, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 900.dp
            Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                // левая колонка
                Column(Modifier.weight(if (wide) 1f else 1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TipButton("Свернуть (Esc)", onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, "Свернуть плеер") }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Cover(track?.thumbnailUrl, track?.videoId ?: "lyra", Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true).widthIn(max = 520.dp), RoundedCornerShape(20.dp))
                    }
                    Column(Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(track?.title ?: "Ничего не играет", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    track?.artistsText ?: "", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(enabled = track != null) { onCollapse(); vm.openArtists() },
                                )
                            }
                            if (track != null) LikeButton(liked = ui.like.isLiked(), onClick = vm::toggleLike, size = 48.dp, iconSize = 26.dp)
                        }
                        Spacer(Modifier.height(8.dp))
                        SeekBar(ui.positionMs, ui.durationMs, ui.bufferedMs, vm::seekTo)
                        Row(Modifier.fillMaxWidth()) {
                            Text(formatDuration(ui.positionMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text(ui.streamTech?.label() ?: "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text(formatDuration(ui.durationMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            TipButton("Перемешать", vm::toggleShuffle, enabled = track != null && !ui.isWave) {
                                Icon(Icons.Rounded.Shuffle, null, tint = if (ui.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TipButton("Предыдущий (Ctrl+←)", vm::previous, enabled = track != null) { Icon(Icons.Rounded.SkipPrevious, null, Modifier.size(34.dp)) }
                            Box(
                                Modifier.padding(horizontal = 8.dp).size(60.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable(enabled = track != null, onClick = vm::playPause),
                                contentAlignment = Alignment.Center,
                            ) { PlayPauseIcon(playing = ui.isPlaying, tint = MaterialTheme.colorScheme.onPrimary, size = 34.dp) }
                            TipButton("Следующий (Ctrl+→)", vm::next, enabled = track != null) { Icon(Icons.Rounded.SkipNext, null, Modifier.size(34.dp)) }
                            TipButton("Повтор", vm::cycleRepeat, enabled = track != null) {
                                Icon(
                                    if (ui.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, null,
                                    tint = if (ui.repeat != RepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            TipButton("Не нравится", vm::dislike, enabled = track != null) { Icon(Icons.Outlined.ThumbDownOffAlt, null) }
                            Box {
                                TipButton("Устройство вывода", { outputMenu = true }) { Icon(ui.audioOutput.icon, null) }
                                DropdownMenu(expanded = outputMenu, onDismissRequest = { outputMenu = false }) {
                                    DropdownMenuItem(text = { Text("Как в Windows (по умолчанию)") }, onClick = { outputMenu = false; selectOutput(container, null) })
                                    outputs.forEach { o -> DropdownMenuItem(text = { Text(o.name) }, onClick = { outputMenu = false; selectOutput(container, o.id) }) }
                                }
                            }
                            TipButton(if (ui.sleepRemainingMs != null || ui.sleepEndOfTrack) "Таймер сна (включён)" else "Таймер сна", { sleep = true }) {
                                Icon(Icons.Rounded.Bedtime, null, tint = if (ui.sleepRemainingMs != null || ui.sleepEndOfTrack) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                // правая колонка: очередь / текст
                Column(Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.volna.music.ui.components.PillChip("Очередь", tab == 0, { tab = 0 }, height = 40.dp)
                        com.volna.music.ui.components.PillChip("Текст", tab == 1, { tab = 1 }, height = 40.dp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (tab == 0) QueueSheetContent(ui, vm::playQueueItem, vm::removeFromQueue, vm::moveInQueue, vm::shake, Modifier.fillMaxSize())
                        else LyricsSheetContent(ui, lyrics, vm::seekTo, { vm.loadLyrics(force = true) }, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
    if (sleep) {
        SleepTimerDialog(
            remainingMs = ui.sleepRemainingMs, endOfTrack = ui.sleepEndOfTrack,
            onStart = { vm.startSleep(it); sleep = false }, onEndOfTrack = { vm.startSleepEndOfTrack(); sleep = false },
            onCancelTimer = { vm.cancelSleep(); sleep = false }, onDismiss = { sleep = false },
        )
    }
}

private fun selectOutput(container: com.volna.music.desktop.di.AppContainer, id: String?) {
    com.volna.music.desktop.di.DesktopPrefs(container.context).output = id
    container.audio.selectOutput(id)
    container.player.refreshOutputs()
}
