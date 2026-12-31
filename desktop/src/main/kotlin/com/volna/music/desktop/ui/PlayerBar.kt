package com.volna.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.volna.music.ui.theme.volna
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.desktop.di.LocalServiceRegistry
import com.volna.music.desktop.player.DesktopPlayerController
import com.volna.music.domain.RepeatMode
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.isLiked
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.screens.player.PlayerViewModel
import com.volna.music.ui.screens.player.SeekBar

/** Ширина четырёх кнопок справа без подписей: «Очередь», «Текст», звук и плеер. */
private val BUTTONS_WIDTH = 184.dp

/** Нижняя панель плеера: трек слева, управление и перемотка по центру, громкость справа. */
@Composable
fun PlayerBar(
    vm: PlayerViewModel, playerOpen: Boolean, onTogglePlayer: () -> Unit, modifier: Modifier = Modifier,
    /** Что из «Очереди» и «Текста» сейчас на экране; [clean] — клип во весь плеер: есть и «Очередь», повторное нажатие закрывает. */
    selected: PlayerPanel? = null, clean: Boolean = false, onPanel: (PlayerPanel) -> Unit = {},
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val controller = LocalServiceRegistry.current.get<DesktopPlayerController>()
    val volume by controller.volume.collectAsStateWithLifecycle()
    val track = ui.track
    val nav = LocalNavigator.current
    Row(
        modifier.fillMaxWidth().height(92.dp).background(if (MaterialTheme.volna.isDark) Color.Black.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // трек
        Row(Modifier.weight(1f).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            if (track != null) {
                Cover(track.thumbnailUrl, track.videoId, Modifier.size(60.dp), RoundedCornerShape(10.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        track.artistsText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { vm.openArtists() },
                    )
                    // например «Нет устройства вывода звука»: позиция в этом случае стоит, и это должно быть видно
                    ui.error?.let { err ->
                        Text(err, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.error)
                    }
                }
                LikeButton(liked = ui.like.isLiked(), onClick = vm::toggleLike, size = 44.dp, iconSize = 24.dp)
            } else {
                Text("Выберите трек, чтобы начать", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // управление
        Column(Modifier.weight(1.6f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TipButton("Перемешать", onClick = vm::toggleShuffle, enabled = track != null && !ui.isWave) {
                    Icon(Icons.Rounded.Shuffle, "Перемешать", tint = if (ui.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TipButton("Предыдущий (Ctrl+←)", onClick = vm::previous, enabled = track != null) { Icon(Icons.Rounded.SkipPrevious, "Предыдущий", Modifier.size(30.dp)) }
                Box(
                    Modifier.size(46.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable(enabled = track != null, onClick = vm::playPause),
                    contentAlignment = Alignment.Center,
                ) { PlayPauseIcon(playing = ui.isPlaying, tint = MaterialTheme.colorScheme.onPrimary, size = 28.dp) }
                TipButton("Следующий (Ctrl+→)", onClick = vm::next, enabled = track != null) { Icon(Icons.Rounded.SkipNext, "Следующий", Modifier.size(30.dp)) }
                TipButton("Повтор", onClick = vm::cycleRepeat, enabled = track != null) {
                    Icon(
                        if (ui.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Повтор",
                        tint = if (ui.repeat != RepeatMode.OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatDuration(ui.positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp))
                Box(Modifier.weight(1f)) {
                    SeekBar(
                        positionMs = ui.positionMs, durationMs = ui.durationMs, bufferedMs = ui.bufferedMs, onSeek = vm::seekTo,
                        activeColor = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    formatDuration(ui.durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(44.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End,
                )
            }
        }
        // громкость и полный плеер
        BoxWithConstraints(Modifier.weight(1f)) {
            // в узком окне подписи прячутся, кнопки остаются, ползунок становится короче
            val labels = maxWidth >= 420.dp
            val sliderWidth = (maxWidth - BUTTONS_WIDTH).coerceIn(40.dp, 110.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                // «Текст» есть всегда, когда есть трек; «Очередь» появляется слева от него, и он не сдвигается
                if (track != null) {
                    if (clean) PanelButton(PlayerPanel.Queue, Icons.Rounded.QueueMusic, selected, clean, labels, onPanel)
                    PanelButton(PlayerPanel.Lyrics, Icons.Rounded.Lyrics, selected, clean, labels, onPanel)
                }
                var lastVolume by remember { mutableStateOf(0.8f) }
                TipButton("Выключить звук", onClick = { if (volume > 0f) { lastVolume = volume; controller.setVolume(0f) } else controller.setVolume(lastVolume) }) {
                    Icon(if (volume <= 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "Громкость", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                VolumeSlider(volume, controller::setVolume, Modifier.width(sliderWidth))
                TipButton(if (playerOpen) "Свернуть плеер" else "Открыть плеер", onClick = onTogglePlayer, enabled = track != null) {
                    Icon(if (playerOpen) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp, if (playerOpen) "Свернуть плеер" else "Открыть плеер")
                }
            }
        }
    }
}

@Composable
private fun PanelButton(
    target: PlayerPanel, icon: androidx.compose.ui.graphics.vector.ImageVector, open: PlayerPanel?, closable: Boolean, label: Boolean,
    onClick: (PlayerPanel) -> Unit,
) {
    val selected = open == target
    // в светлой теме primary на своей же подложке читается плохо (как в боковом меню)
    val accent = if (MaterialTheme.volna.isDark) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimaryContainer
    val color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
    Tip(if (selected && closable) "${target.title}: закрыть (Esc)" else target.title) {
        Row(
            Modifier.height(40.dp).clip(CircleShape).background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
                .selectable(selected, role = Role.Tab) { onClick(target) }.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, target.title, Modifier.size(22.dp), tint = color)
            if (label) {
                Spacer(Modifier.width(6.dp))
                Text(target.title, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1)
            }
        }
    }
}
