package com.volna.music.desktop.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbDownOffAlt
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.volna.music.desktop.clip.ClipSurface
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.theme.Motion
import kotlinx.coroutines.delay
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.formatDuration
import com.volna.music.ui.components.icon
import com.volna.music.ui.components.isLiked
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.screens.player.LocalLyricsOverClip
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

/** Панель поверх клипа в чистом виде плеера. */
enum class PlayerPanel(val title: String) { Queue("Очередь"), Lyrics("Текст") }

/** Сколько чистый вид ждёт клип следующего трека. */
internal const val CLEAN_HOLD_MS = 8_000L

/** Длительность перехода между обычным плеером и чистым видом. */
internal const val CLEAN_FADE_MS = 600

/**
 * Чистый вид развёрнутого плеера: идёт клип, и кроме меню слева и панели снизу на экране только он. Пропал клип —
 * обычный плеер возвращается сразу; сменился трек, в клипе пауза или он кончился — вид держится не дольше
 * [CLEAN_HOLD_MS]; окна не видно ([ClipSurface.away]) — вид ждёт, пока оно вернётся и клип откроется снова.
 */
@Composable
internal fun rememberCleanView(surface: ClipSurface, playerOpen: Boolean): Boolean {
    val visible = surface.visible
    val searching = surface.searching
    val away = surface.away
    val round = surface.round
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(visible, searching, away, round) {
        if (visible) held = true
        else if (!away) {
            if (searching && held) delay(CLEAN_HOLD_MS)
            held = false
        }
    }
    return playerOpen && (visible || (held && (searching || away)))
}

/**
 * Полный плеер для широкого окна: слева обложка и управление, справа переключаемые «Очередь» и «Текст». В чистом виде
 * ([clean]) всё это убрано, поверх клипа открывается только панель [panel].
 */
@Composable
fun DesktopFullPlayer(
    onCollapse: () -> Unit, vm: PlayerViewModel = hiltViewModel(),
    clean: Boolean = false, panel: PlayerPanel? = null, onClosePanel: () -> Unit = {},
    /** Вкладка справа в обычном плеере. */
    tab: PlayerPanel = PlayerPanel.Queue, onTab: (PlayerPanel) -> Unit = {},
) {
    // Фон плеера тёмный во всех темах (как на телефоне), поэтому в светлой теме содержимое берёт тёмную схему.
    if (MaterialTheme.volna.isDark) DarkFullPlayer(onCollapse, vm, clean, panel, onClosePanel, tab, onTab)
    else VolnaTheme(ThemeMode.AURA) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { DarkFullPlayer(onCollapse, vm, clean, panel, onClosePanel, tab, onTab) }
    }
}

@Composable
private fun DarkFullPlayer(
    onCollapse: () -> Unit, vm: PlayerViewModel, clean: Boolean, panel: PlayerPanel?, onClosePanel: () -> Unit,
    tab: PlayerPanel, onTab: (PlayerPanel) -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val container = LocalDesktopContainer.current
    var sleep by remember { mutableStateOf(false) }
    val track = ui.track
    // длительность входит в ключ: тайминги LRCLIB сверяются с тем, что реально играет
    val lyricsOpen = (if (clean) panel else tab) == PlayerPanel.Lyrics
    LaunchedEffect(track?.videoId, lyricsOpen, ui.durationMs > 0) { if (lyricsOpen) vm.loadLyrics() }
    val cleanAmount = animateFloatAsState(if (clean) 1f else 0f, tween(CLEAN_FADE_MS), label = "clean")

    val palette = rememberCoverPalette(track?.thumbnailUrl, track?.title ?: "lyra")
    val auraColors = listOf(palette.dominant.aura(), palette.vibrant.aura(), palette.dominant.aura(0.26f, 0.5f))
    // под клипом снега не видно
    AuraBackground(auraColors, soft = true, modifier = Modifier.fillMaxSize(), snow = !container.clips.surface.visible) {
      ClipBackdrop(container.clips.surface, ClipShadePlayer, Modifier.fillMaxSize(), clean = { cleanAmount.value }, fit = true)
      androidx.compose.runtime.CompositionLocalProvider(com.volna.music.ui.screens.player.LocalQueueStyle provides com.volna.music.ui.screens.player.QueueStyle(androidx.compose.ui.graphics.Color.Transparent, true)) {
        // погасшее содержимое не остаётся в композиции: его не нажать и фокус на нём не стоит
        if (!clean || cleanAmount.value < 1f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - cleanAmount.value }) {
          BoxWithConstraints(Modifier.fillMaxSize()) {
              Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                  // левая колонка
                  Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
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
                                  DislikeButton(ui, vm::dislike)
                                  LikeButton(liked = ui.like.isLiked(), onClick = vm::toggleLike, size = 52.dp, iconSize = 30.dp)
                              }
                          }
                          Spacer(Modifier.height(12.dp))
                          ui.streamTech?.label()?.let {
                              Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                              Spacer(Modifier.height(8.dp))
                          }
                          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                              OutputChip(ui)
                              SleepChip(ui) { sleep = true }
                          }
                      }
                  }
                  // правая колонка: очередь / текст
                  Column(Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp)) {
                      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                          com.volna.music.ui.components.PillChip("Очередь", tab == PlayerPanel.Queue, { onTab(PlayerPanel.Queue) }, height = 40.dp)
                          com.volna.music.ui.components.PillChip("Текст", tab == PlayerPanel.Lyrics, { onTab(PlayerPanel.Lyrics) }, height = 40.dp)
                      }
                      Spacer(Modifier.height(8.dp))
                      Box(Modifier.weight(1f).fillMaxWidth()) {
                          if (tab == PlayerPanel.Queue) QueueSheetContent(ui, vm::playQueueItem, vm::removeFromQueue, vm::moveInQueue, vm::shake, Modifier.fillMaxSize())
                          else LyricsSheetContent(ui, lyrics, vm::seekTo, { vm.loadLyrics(force = true) }, Modifier.fillMaxSize())
                      }
                  }
              }
          }
          // пока гаснет, мышь до кнопок уже не доходит
          if (clean) Box(Modifier.fillMaxSize().pointerInput(Unit) {})
        }
        CleanPanel(panel.takeIf { clean }, ui, vm, lyrics, onClosePanel) { sleep = true }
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

@Composable
private fun OutputChip(ui: PlayerUi, modifier: Modifier = Modifier) {
    val container = LocalDesktopContainer.current
    var menu by remember { mutableStateOf(false) }
    var outputs by remember { mutableStateOf<List<com.volna.music.desktop.audio.OutputDevice>>(emptyList()) }
    LaunchedEffect(menu) { if (menu) outputs = runCatching { container.audio.outputs() }.getOrDefault(emptyList()) }
    Box(modifier) {
        InfoChip(ui.audioOutput.icon, ui.audioOutput?.name ?: "Устройство вывода") { menu = true }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Как в Windows (по умолчанию)") }, onClick = { menu = false; selectOutput(container, null) })
            outputs.forEach { o -> DropdownMenuItem(text = { Text(o.name) }, onClick = { menu = false; selectOutput(container, o.id) }) }
        }
    }
}

@Composable
private fun SleepChip(ui: PlayerUi, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val on = ui.sleepRemainingMs != null || ui.sleepEndOfTrack
    Box(modifier) {
        InfoChip(
            Icons.Rounded.Bedtime,
            if (on) (ui.sleepRemainingMs?.let { "Сон · ${formatDuration(it)}" } ?: "Сон · до конца трека") else "Таймер сна",
            active = on, onClick = onClick,
        )
    }
}

@Composable
private fun DislikeButton(ui: PlayerUi, onClick: () -> Unit) {
    val disliked = ui.like == com.volna.music.domain.model.LikeStatus.DISLIKE
    TipButton("Не нравится", onClick, Modifier.onClip()) {
        Icon(
            if (disliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDownOffAlt, "Не нравится", Modifier.size(28.dp),
            tint = if (disliked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Панель «Очередь» или «Текст» справа поверх клипа; сверху то, что в обычном плеере стоит под обложкой. */
@Composable
private fun CleanPanel(
    panel: PlayerPanel?, ui: PlayerUi, vm: PlayerViewModel, lyrics: LyricsUi,
    onClose: () -> Unit, onSleep: () -> Unit,
) {
    var last by remember { mutableStateOf(panel ?: PlayerPanel.Queue) }
    if (panel != null) last = panel
    // «Очередь» стоит на плотной подложке, «Текст» лежит прямо на клипе: кадр виден целиком и не сдвигается
    val overClip = last == PlayerPanel.Lyrics
    val surface = LocalDesktopContainer.current.clips.surface
    // вплотную к правому краю окна: ни полоски клипа сбоку, ни просвета под списком
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        val width = minOf(420.dp, maxWidth)
        androidx.compose.animation.AnimatedVisibility(
            visible = panel == PlayerPanel.Lyrics, modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(Motion.Medium)), exit = fadeOut(tween(Motion.Fast)),
        ) { ClipTextShade(surface, width, Modifier.fillMaxSize()) }
        androidx.compose.animation.AnimatedVisibility(
            visible = panel != null,
            enter = fadeIn(tween(Motion.Short)) + slideInHorizontally(tween(Motion.Medium, easing = Motion.Emphasized)) { it / 4 },
            exit = fadeOut(tween(Motion.Fast)),
        ) {
            androidx.compose.runtime.CompositionLocalProvider(LocalLyricsOverClip provides overClip) { Column(
                Modifier.width(width).fillMaxHeight()
                    .then(if (overClip) Modifier else Modifier.clip(RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)).background(PanelColor))
                    .pointerInput(Unit) {}.padding(top = 12.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutputChip(ui, Modifier.weight(1f, fill = false))
                        SleepChip(ui, onClick = onSleep)
                    }
                    Row {
                        if (ui.track != null) DislikeButton(ui, vm::dislike)
                        TipButton("Закрыть (Esc)", onClose, Modifier.onClip()) { Icon(Icons.Rounded.Close, "Закрыть панель") }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (last == PlayerPanel.Queue) QueueSheetContent(ui, vm::playQueueItem, vm::removeFromQueue, vm::moveInQueue, vm::shake, Modifier.fillMaxSize())
                    else LyricsSheetContent(ui, lyrics, vm::seekTo, { vm.loadLyrics(force = true) }, Modifier.fillMaxSize())
                }
            } }
        }
    }
}

/** Своя тёмная подложка кнопки, лежащей прямо на клипе: видна и на белом кадре, сплошной полосы нет. */
@Composable
private fun Modifier.onClip(): Modifier = if (LocalLyricsOverClip.current) clip(CircleShape).background(ON_CLIP) else this

private val ON_CLIP = Color.Black.copy(alpha = 0.62f)

/** Подложка панели непрозрачная: надписи клипа под списком и текстом песни не читаются. */
private val PanelColor = Color(0xFF0B0C10)

private fun selectOutput(container: com.volna.music.desktop.di.AppContainer, id: String?) {
    com.volna.music.desktop.di.DesktopPrefs(container.context).output = id
    container.audio.selectOutput(id)
    container.player.refreshOutputs()
}

/** Небольшая кнопка-«таблетка» с иконкой и подписью (устройство вывода, таймер сна). */
@Composable
private fun InfoChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, active: Boolean = false, onClick: () -> Unit) {
    val onClip = LocalLyricsOverClip.current
    val c = if (active) MaterialTheme.colorScheme.primary else if (onClip) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.height(40.dp).clip(CircleShape).background(if (onClip) ON_CLIP else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = c)
        Text(text, style = MaterialTheme.typography.labelLarge, color = c, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
    }
}
