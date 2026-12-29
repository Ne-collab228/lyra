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
import androidx.compose.material.icons.rounded.ThumbDown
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
import com.volna.music.ui.theme.volna
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.domain.ThemeMode
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor

/** Полный плеер для широкого окна: слева обложка и управление, справа переключаемые «Очередь» и «Текст». */
@Composable
fun DesktopFullPlayer(onCollapse: () -> Unit, vm: PlayerViewModel = hiltViewModel()) {
    // Фон плеера тёмный во всех темах (как на телефоне), поэтому в светлой теме содержимое берёт тёмную схему.
    if (MaterialTheme.volna.isDark) DarkFullPlayer(onCollapse, vm)
    else VolnaTheme(ThemeMode.AURA) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { DarkFullPlayer(onCollapse, vm) }
    }
}

@Composable
private fun DarkFullPlayer(onCollapse: () -> Unit, vm: PlayerViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val container = LocalDesktopContainer.current
    var tab by remember { mutableStateOf(0) }
    var sleep by remember { mutableStateOf(false) }
    var outputMenu by remember { mutableStateOf(false) }
    var outputs by remember { mutableStateOf<List<com.volna.music.desktop.audio.OutputDevice>>(emptyList()) }
    val track = ui.track
    // длительность входит в ключ: тайминги LRCLIB сверяются с тем, что реально играет
    LaunchedEffect(track?.videoId, tab, ui.durationMs > 0) { if (tab == 1) vm.loadLyrics() }
    LaunchedEffect(outputMenu) { if (outputMenu) outputs = runCatching { container.audio.outputs() }.getOrDefault(emptyList()) }

    val palette = rememberCoverPalette(track?.thumbnailUrl, track?.title ?: "lyra")
    val auraColors = listOf(palette.dominant.aura(), palette.vibrant.aura(), palette.dominant.aura(0.26f, 0.5f))
    AuraBackground(auraColors, soft = true, modifier = Modifier.fillMaxSize()) {
      ClipBackdrop(container.clips.surface, ClipShadePlayer, Modifier.fillMaxSize())
      androidx.compose.runtime.CompositionLocalProvider(com.volna.music.ui.screens.player.LocalQueueStyle provides com.volna.music.ui.screens.player.QueueStyle(androidx.compose.ui.graphics.Color.Transparent, true)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 900.dp
            Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                // левая колонка
                Column(Modifier.weight(if (wide) 1f else 1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TipButton("Свернуть (Esc)", onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, "Свернуть плеер") }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Cover(track?.thumbnailUrl, track?.videoId ?: "lyra", Modifier.fillMaxHeight().aspectRatio(1f, matchHeightConstraintsFirst = true).widthIn(max = 640.dp), RoundedCornerShape(24.dp))
                    }
                    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(track?.title ?: "Ничего не играет", style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    track?.artistsText ?: "", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(enabled = track != null) { onCollapse(); vm.openArtists() },
                                )
                            }
                            if (track != null) {
                                TipButton("Не нравится", vm::dislike) {
                                    Icon(if (ui.like == com.volna.music.domain.model.LikeStatus.DISLIKE) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDownOffAlt, null, Modifier.size(28.dp),
                                        tint = if (ui.like == com.volna.music.domain.model.LikeStatus.DISLIKE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                }
                                LikeButton(liked = ui.like.isLiked(), onClick = vm::toggleLike, size = 52.dp, iconSize = 30.dp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        ui.streamTech?.label()?.let {
                            Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box {
                                InfoChip(ui.audioOutput.icon, ui.audioOutput?.name ?: "Устройство вывода") { outputMenu = true }
                                DropdownMenu(expanded = outputMenu, onDismissRequest = { outputMenu = false }) {
                                    DropdownMenuItem(text = { Text("Как в Windows (по умолчанию)") }, onClick = { outputMenu = false; selectOutput(container, null) })
                                    outputs.forEach { o -> DropdownMenuItem(text = { Text(o.name) }, onClick = { outputMenu = false; selectOutput(container, o.id) }) }
                                }
                            }
                            val sleepOn = ui.sleepRemainingMs != null || ui.sleepEndOfTrack
                            InfoChip(
                                Icons.Rounded.Bedtime,
                                if (sleepOn) (ui.sleepRemainingMs?.let { "Сон · ${formatDuration(it)}" } ?: "Сон · до конца трека") else "Таймер сна",
                                active = sleepOn,
                            ) { sleep = true }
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

/** Небольшая кнопка-«таблетка» с иконкой и подписью (устройство вывода, таймер сна). */
@Composable
private fun InfoChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, active: Boolean = false, onClick: () -> Unit) {
    val c = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.height(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = c)
        Text(text, style = MaterialTheme.typography.labelLarge, color = c, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
    }
}
