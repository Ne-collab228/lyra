package com.volna.music.ui.screens.wave

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.outlined.ThumbDown as ThumbDownOutline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.Bands
import com.volna.music.domain.model.LikeStatus
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.CoverAccent
import com.volna.music.ui.components.LikeButton
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.rememberAppStarted
import com.volna.music.ui.components.rememberCoverPalette
import com.volna.music.ui.components.toAccent
import com.volna.music.ui.navigation.LocalNavigator
import com.volna.music.ui.screens.home.WaveReaction
import com.volna.music.ui.screens.home.WaveSettingsSheet
import com.volna.music.ui.screens.home.WaveViewModel
import com.volna.music.ui.screens.home.activeLabels
import com.volna.music.ui.screens.home.playWaveReaction
import com.volna.music.ui.screens.home.reactionAlpha
import com.volna.music.ui.screens.home.waveReaction
import com.volna.music.ui.screens.player.CoverPager
import com.volna.music.ui.screens.player.PlayerUi
import com.volna.music.ui.screens.player.PlayerViewModel
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.volna
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Действия экрана «Волна». */
class WaveCallbacks(
    val back: () -> Unit = {},
    val openPlayer: () -> Unit = {},
    /** Страница артиста; если артистов несколько — шторка выбора. */
    val openArtists: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val playPause: () -> Unit = {},
    val like: () -> Unit = {},
    val dislike: () -> Unit = {},
    val skipTo: (Int) -> Unit = {},
    val next: () -> Unit = {},
    /** Только для desktop: кнопка «предыдущий»; null на телефоне. */
    val previous: (() -> Unit)? = null,
)

/** Экран «Волна»: данные из плеера и волны, цвета — из обложки, уровни звука — из [WaveScreenViewModel]. */
@Composable
fun WaveScreen(
    playerVm: PlayerViewModel = hiltViewModel(),
    waveVm: WaveViewModel = hiltViewModel(),
    vm: WaveScreenViewModel = hiltViewModel(),
) {
    // позиция/буфер обновляются каждые 500 мс — для экрана они не нужны, поэтому обнуляем и режем повторы
    val ui by remember(playerVm) {
        playerVm.ui.map { it.copy(positionMs = 0, bufferedMs = 0, durationMs = 0, streamTech = null, audioOutput = null) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(PlayerUi())
    val wave by waveVm.ui.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val palette = rememberCoverPalette(ui.track?.thumbnailUrl, ui.track?.title ?: "lyra")
    val motion = LocalMotionEnabled.current
    val started = rememberAppStarted()
    // подписка на уровни — только пока играет музыка, экран виден и анимации разрешены (иначе поток останавливается)
    val silent = remember { mutableStateOf(Bands.Silent) }
    val levels: State<Bands> = if (ui.isPlaying && started && motion) vm.levels.collectAsStateWithLifecycle() else silent
    var sheet by remember { mutableStateOf(false) }

    WaveScreenContent(
        ui = ui, accent = palette.toAccent(), levels = { levels.value },
        style = wave.settings.activeLabels().joinToString(" · ").ifBlank { "Обычная волна" },
        cb = WaveCallbacks(
            back = nav.back, openPlayer = nav.openPlayer, openSettings = { sheet = true },
            openArtists = playerVm::openArtists,
            playPause = playerVm::playPause, like = playerVm::toggleLike, dislike = playerVm::dislike,
            skipTo = playerVm::skipToIndex, next = playerVm::next,
            previous = if (LocalWaveLogoFit.current) playerVm::previous else null,
        ),
    )
    if (sheet) {
        WaveSettingsSheet(
            settings = wave.settings,
            onChange = waveVm::update,
            onReset = waveVm::reset,
            onApply = { waveVm.applyAndListen(); sheet = false },
            onDismiss = { sheet = false },
        )
    }
}

@Composable
fun WaveScreenContent(
    ui: PlayerUi,
    accent: CoverAccent,
    levels: () -> Bands,
    cb: WaveCallbacks,
    modifier: Modifier = Modifier,
    /** Выбранный стиль волны (настройки из шторки), строка под заголовком. */
    style: String = "Обычная волна",
    /** Только для кадров-скриншотов: зафиксировать реакцию и её прогресс (1 — начало, 0 — конец). */
    reactionFrame: Pair<WaveReaction, Float>? = null,
) {
    val c = MaterialTheme.volna
    val motion = LocalMotionEnabled.current
    val phase = rememberWavePhase(ui.isPlaying)

    // реакция на лайк/дизлайк ТЕКУЩЕГО трека — как на карточке на главной
    val pulse = remember { Animatable(0f) }
    var reaction by remember { mutableStateOf<WaveReaction?>(null) }
    val prev = remember { arrayOfNulls<Pair<String?, LikeStatus>>(1) }
    val trackId = ui.track?.videoId
    LaunchedEffect(trackId, ui.like) {
        val r = waveReaction(prev[0], trackId, ui.like)
        prev[0] = trackId to ui.like
        if (r != null && motion) playWaveReaction(pulse, r) { reaction = it }
        else { pulse.snapTo(0f); reaction = null }
    }
    val rx = reactionFrame?.first ?: reaction
    val rv = { reactionFrame?.second ?: pulse.value }

    // центр обложки (доля высоты экрана): логотип рисуется строго вокруг неё
    var coverCenterPx by remember { mutableFloatStateOf(0f) }
    var rootH by remember { mutableFloatStateOf(0f) }
    val rootTop = remember { floatArrayOf(0f) }
    Box(
        modifier.fillMaxSize().background(Color.Black)
            .onGloballyPositioned { rootH = it.size.height.toFloat(); rootTop[0] = it.positionInWindow().y },
    ) {
        WaveLogoBackground(
            accent, ui.isPlaying, phase, levels, Modifier.fillMaxSize(), centerY = { if (rootH > 0f && coverCenterPx > 0f) coverCenterPx / rootH else 0.4f },
            boost = { if (rx == WaveReaction.Like) rv() else 0f },
            starHide = { if (rx == null) 0f else reactionAlpha(rv()) },
        )
        // дизлайк: экран на миг «гаснет»
        if (rx == WaveReaction.Dislike) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f * rv() }.background(Color.Black))
        }

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            TopBar(cb, style)
            // блок «обложка + название» центрируется в свободном месте между шапкой и кнопками
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val tall = (maxHeight / maxWidth)
            val frac = (0.62f + (tall - 1.5f) * 0.2f).coerceIn(0.62f, 0.70f)
            val compact = maxHeight < 200.dp // альбомная/низкая высота: без названия, чтобы ничего не наезжало на кнопки
            val fitLogo = LocalWaveLogoFit.current
            // desktop: обложка не выше 48% окна, чтобы лучи и кончики звезды умещались в окно и выглядывали из-за неё
            val fitCap = if (fitLogo && rootH > 0f) with(LocalDensity.current) { (rootH * 0.48f).toDp() } else Dp.Unspecified
            val coverSize0 = if (compact) minOf(maxWidth * frac, maxHeight).coerceAtLeast(56.dp)
            else minOf(maxWidth * frac, (maxHeight - (if (fitLogo) 270.dp else 120.dp)).coerceAtLeast(120.dp))
            val coverSize = if (fitCap != Dp.Unspecified) minOf(coverSize0, fitCap.coerceAtLeast(120.dp)) else coverSize0
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(coverSize)
                    .onGloballyPositioned { coverCenterPx = it.positionInWindow().y + it.size.height / 2f - rootTop[0] }
                    .shadow(28.dp, RoundedCornerShape(28.dp), ambientColor = accent.primary, spotColor = accent.primary)
                    .clip(RoundedCornerShape(28.dp))
                    .clickable(onClick = cb.openPlayer),
            ) {
                if (ui.track == null) {
                    Cover(null, "lyra", Modifier.fillMaxSize(), androidx.compose.ui.graphics.RectangleShape)
                    CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White, strokeWidth = 3.dp)
                } else {
                    CoverPager(ui = ui, onSkipTo = cb.skipTo, onNext = cb.next, onDoubleTap = { if (ui.like != LikeStatus.LIKE) cb.like() })
                }
                ThumbReaction(rx, rv, Modifier.align(Alignment.Center))
            }
            if (!compact) {
            Spacer(Modifier.height(24.dp))
            val title = ui.track?.title ?: "Запускаем волну…"
            val artist = ui.track?.artistsDisplay?.ifBlank { null } ?: " "
            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().clickable(onClick = cb.openPlayer).testTag("waveTitle"), contentAlignment = Alignment.Center) {
                AnimatedContent(title, transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) }, label = "waveTitle") { t ->
                    Text(
                        t, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, lineHeight = 30.sp),
                        color = c.onMedia, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
                }
                // артист — своя область нажатия: сразу на страницу артиста, а не в плеер
                Box(
                    Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(
                            enabled = ui.track?.artists?.any { it.id != null } == true,
                            onClickLabel = "Перейти к исполнителю", role = Role.Button, onClick = cb.openArtists,
                        )
                        .padding(horizontal = 16.dp).testTag("waveArtist"),
                    contentAlignment = Alignment.Center,
                ) {
                AnimatedContent(artist, transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) }, label = "waveArtist") { a ->
                    Text(
                        a, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = c.onMediaVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
                }
            }
            }
            if (fitLogo) { Spacer(Modifier.height(28.dp)); Controls(ui, cb) }
            }
            }
            if (!LocalWaveLogoFit.current) { Controls(ui, cb); Spacer(Modifier.height(36.dp)) }
        }
    }
}

@Composable
private fun TopBar(cb: WaveCallbacks, style: String) {
    val c = MaterialTheme.volna
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.Rounded.KeyboardArrowDown, "Назад", cb.back, 44, 28)
        Spacer(Modifier.weight(1f))
        Column(Modifier.weight(4f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF2EE6C5)))
                Spacer(Modifier.width(8.dp))
                Text("Моя волна", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = c.onMedia)
            }
            Text(
                style, style = MaterialTheme.typography.labelMedium, color = c.onMediaVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.weight(1f))
        RoundButton(Icons.Rounded.Tune, "Настроить волну", cb.openSettings, 44, 22)
    }
}

@Composable
private fun RoundButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit, size: Int, iconSize: Int,
    tint: Color = Color.White,
    selected: Boolean? = null,
) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
            .semantics {
                contentDescription = desc
                if (selected != null) { role = Role.Button; stateDescription = if (selected) "Отмечено" else "Не отмечено" }
            }.clickableScale(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(iconSize.dp)) }
}

@Composable
private fun Controls(ui: PlayerUi, cb: WaveCallbacks) {
    val haptic = LocalHapticFeedback.current
    val prev = cb.previous
    // desktop: кнопки собраны в центре под названием, добавлены «предыдущий» и «следующий»
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 36.dp),
        horizontalArrangement = if (prev != null) Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally) else Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val disliked = ui.like == LikeStatus.DISLIKE
        // как в полном плеере: неактивный — контур нейтрального цвета, активный — залитый акцентный (ошибка)
        RoundButton(
            if (disliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDownOutline, "Не нравится",
            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); cb.dislike() }, 60, 26,
            selected = disliked,
            tint = if (disliked) MaterialTheme.colorScheme.error else Color.White.copy(alpha = 0.85f),
        )
        if (prev != null) RoundButton(Icons.Rounded.SkipPrevious, "Предыдущий", prev, 48, 26)
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.size(92.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)))
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(Color.White)
                    .semantics { contentDescription = if (ui.isPlaying) "Пауза" else "Играть" }
                    .clickableScale(onClick = cb.playPause),
                contentAlignment = Alignment.Center,
            ) {
                if (ui.isBuffering && !ui.isPlaying) CircularProgressIndicator(Modifier.size(32.dp), color = Color(0xFF0A0A0C), strokeWidth = 3.dp)
                else PlayPauseIcon(ui.isPlaying, Color(0xFF0A0A0C), size = 42.dp)
            }
        }
        if (prev != null) RoundButton(Icons.Rounded.SkipNext, "Следующий", cb.next, 48, 26)
        Box(Modifier.size(60.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            LikeButton(liked = ui.like == LikeStatus.LIKE, onClick = cb.like, size = 60.dp, iconSize = 28.dp, idleTint = Color.White)
        }
    }
}

/** Крупный палец вверх/вниз поверх обложки: быстро «выскакивает», держится и тает. Звезда фона в этот момент прячется. */
@Composable
private fun ThumbReaction(reaction: WaveReaction?, progress: () -> Float, modifier: Modifier = Modifier) {
    if (reaction == null) return
    val up = reaction == WaveReaction.Like
    Box(modifier.size(150.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f * reactionAlpha(progress()) }.clip(CircleShape).background(Color.Black))
        Icon(
            if (up) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbDown, null, tint = Color.White,
            modifier = Modifier.size(84.dp).graphicsLayer {
                val left = progress()
                val v = 1f - left
                val scale = if (v < 0.2f) 0.4f + v / 0.2f * 0.9f else 1.3f - (v - 0.2f) * 0.25f
                scaleX = scale; scaleY = scale
                alpha = reactionAlpha(left)
            },
        )
    }
}
