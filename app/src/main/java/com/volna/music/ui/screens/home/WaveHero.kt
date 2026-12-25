package com.volna.music.ui.screens.home

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.volna.music.R
import com.volna.music.ui.components.PlayPauseIcon
import com.volna.music.ui.components.WaveBlobs
import com.volna.music.domain.model.LikeStatus
import androidx.compose.animation.core.Animatable
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import com.volna.music.ui.components.rememberLivePhase
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.graphicsLayer
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.glass
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.volna
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Всплеск реакции на лайк/дизлайк. Если корутину отменили (трек сменился, пришёл новый лайк) на полпути, в `finally`
 * значение и реакция сбрасываются — иначе [pulse] застревает на промежуточном значении.
 */
internal suspend fun playWaveReaction(pulse: Animatable<Float, *>, r: WaveReaction, setReaction: (WaveReaction?) -> Unit) {
    setReaction(r)
    try {
        pulse.snapTo(1f)
        pulse.animateTo(0f, tween(if (r == WaveReaction.Like) 1400 else 1100, easing = LinearEasing))
    } finally {
        withContext(NonCancellable) { pulse.snapTo(0f); setReaction(null) }
    }
}

/**
 * Блок «Моя волна» в духе «Ауры»: стеклянная плашка, живая капля-орб со звездой Lyra,
 * кнопка play и «Настроить».
 */
@Composable
fun WaveHero(
    ui: WaveUi,
    onPlayPause: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 312.dp,
    /** Только для кадров-скриншотов: зафиксировать реакцию и её прогресс (1 — начало, 0 — конец). */
    reactionFrame: Pair<WaveReaction, Float>? = null,
) {
    val colors = MaterialTheme.volna
    val shape = RoundedCornerShape(38.dp)
    Box(
        modifier.fillMaxWidth().height(height).clip(shape),
    ) {
        val phase = rememberLivePhase(ui.playing)
        // реакция на лайк/дизлайк ТЕКУЩЕГО трека волны: всплеск активности (лайк) или короткое затухание (дизлайк)
        val motion = LocalMotionEnabled.current
        val pulse = remember { Animatable(0f) }
        var reaction by remember { mutableStateOf<WaveReaction?>(null) }
        val prev = remember { arrayOfNulls<Pair<String?, LikeStatus>>(1) }
        LaunchedEffect(ui.trackId, ui.like) {
            val r = waveReaction(prev[0], ui.trackId, ui.like)
            prev[0] = ui.trackId to ui.like
            if (r != null && motion) playWaveReaction(pulse, r) { reaction = it }
            else { pulse.snapTo(0f); reaction = null }
        }
        WaveHeroBackground(ui.playing, Modifier.fillMaxSize(), phase)
        val rx = reactionFrame?.first ?: reaction
        val rv = { reactionFrame?.second ?: pulse.value }
        WaveBlobs(ui.playing, phase, Modifier.fillMaxSize(), tinted = ui.active, boost = { if (rx == WaveReaction.Like) rv() else 0f })
        // затемнение снизу и слева — под текстом и кнопками (градиент остаётся ярким сверху)
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Transparent, 1f to Color(0xFF0A0420).copy(alpha = 0.55f)),
            ),
        )
        Box(Modifier.fillMaxSize().border(1.dp, Color.White.copy(alpha = 0.28f), shape))
        WaveOrb(
            ui.playing,
            Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 6.dp).size(156.dp),
            phase,
            boost = { if (rx == WaveReaction.Like) rv() else 0f },
            starHide = { if (rx == null) 0f else reactionAlpha(rv()) },
        )
        // дизлайк: карточка на миг «гаснет»
        if (rx == WaveReaction.Dislike) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = 0.5f * rv() }.background(Color(0xFF0A0420)))
        }
        ReactionIcon(rx, rv, Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 6.dp).size(156.dp))
        LiveBadge(ui.active, Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 22.dp))

        Column(Modifier.align(Alignment.BottomStart).padding(start = 22.dp, end = 22.dp, bottom = 22.dp)) {
            Text(
                "Моя волна", style = MaterialTheme.typography.displayMedium.copy(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold),
                color = colors.onMedia,
            )
            Spacer(Modifier.height(4.dp))
            AnimatedContent(
                targetState = if (ui.active && ui.trackTitle != null) "${ui.trackTitle} · ${ui.trackArtist}" else ui.settings.summary(),
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
                label = "heroSubtitle",
            ) { text ->
                Text(
                    text, style = MaterialTheme.typography.bodyLarge, color = colors.onMediaVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsButton(onSettings)
                Spacer(Modifier.weight(1f))
                PlayButton(ui, onPlayPause)
            }
        }
    }
}

/** Реакция карточки на смену оценки текущего трека. */
enum class WaveReaction { Like, Dislike }

/**
 * Реакция на смену оценки: только если трек тот же (смена трека не считается), а новый статус — LIKE или DISLIKE.
 * [prev] — предыдущая пара (videoId, оценка), null — первое наблюдение.
 */
internal fun waveReaction(prev: Pair<String?, LikeStatus>?, trackId: String?, like: LikeStatus): WaveReaction? {
    if (prev == null || trackId == null || prev.first != trackId || prev.second == like) return null
    return when (like) {
        LikeStatus.LIKE -> WaveReaction.Like
        LikeStatus.DISLIKE -> WaveReaction.Dislike
        else -> null
    }
}

/** Видимость значка реакции по оставшемуся прогрессу (1 → 0): держится, затем тает. */
internal fun reactionAlpha(left: Float): Float = if (left <= 0f) 0f else if (left > 0.5f) 1f else (left / 0.5f).coerceIn(0f, 1f)

/** «Pop» пальца вверх/вниз поверх звезды: быстро вырастает, держится и тает. */
@Composable
private fun ReactionIcon(reaction: WaveReaction?, progress: () -> Float, modifier: Modifier = Modifier) {
    if (reaction == null) return
    val up = reaction == WaveReaction.Like
    Box(modifier, contentAlignment = Alignment.Center) {
        Icon(
            if (up) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbDown, null, tint = Color.White,
            modifier = Modifier.size(64.dp).graphicsLayer {
                val left = progress() // 1 → 0
                val v = 1f - left
                val scale = if (v < 0.2f) 0.4f + v / 0.2f * 0.9f else 1.3f - (v - 0.2f) * 0.25f
                scaleX = scale; scaleY = scale
                alpha = reactionAlpha(left)
            },
        )
    }
}

@Composable
private fun LiveBadge(active: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.glass(CircleShape, density = 0.3f, onMedia = true).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (active) Color(0xFF2EE6C5) else Color(0xFF8B8D99)))
        Spacer(Modifier.width(8.dp))
        Text(if (active) "В эфире" else "Бесконечный поток", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.volna.onMedia)
    }
}

/** Живая звезда Lyra: ореол и сама звезда «дышат» в такт общей фазе блока (медленно в паузе, активнее при игре). */
@Composable
fun WaveOrb(playing: Boolean, modifier: Modifier = Modifier, livePhase: State<Float>? = null, boost: () -> Float = { 0f }, starHide: () -> Float = { 0f }) {
    val phase = livePhase ?: rememberLivePhase(playing)
    val energy by animateFloatAsState(if (playing) 1f else 0f, tween(1200), label = "orbEnergy")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { drawStarGlow(phase.value, (energy + boost()).coerceAtMost(2f)) }
        Icon(
            painterResource(R.drawable.ic_launcher_monochrome), null,
            tint = Color.White,
            modifier = Modifier.fillMaxSize(0.98f).graphicsLayer {
                val s = 1f + (0.015f + 0.025f * energy) * sin(phase.value * 3f) + 0.12f * boost()
                scaleX = s; scaleY = s
                alpha = 1f - starHide()
            },
        )
    }
}

/** Свечение звезды Lyra: «дышащий» белый ореол и мягкая светлая капля под ней. */
private fun DrawScope.drawStarGlow(phase: Float, energy: Float) {
    val c = center
    val r = size.minDimension * 0.36f
    val breathe = 1f + (0.05f + 0.06f * energy) * sin(phase * 3f)
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.75f), Color.White.copy(alpha = 0.22f), Color.Transparent), c, r * 1.7f * breathe), r * 1.7f * breathe, c)
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), c, r * 0.9f), r * 0.9f, c)
}

@Suppress("unused")
private fun DrawScope.drawOrb(phase: Float) {
    val c = center
    val r = size.minDimension * 0.36f
    fun blobPath(scale: Float, ph: Float): Path {
        val p = Path()
        val n = 72
        for (i in 0..n) {
            val th = (i.toFloat() / n) * 2f * PI.toFloat()
            val rr = r * scale * (1f + 0.09f * sin(3 * th + ph) + 0.06f * sin(2 * th - 1.3f * ph) + 0.035f * sin(5 * th + 0.7f * ph))
            val x = c.x + rr * cos(th); val y = c.y + rr * sin(th)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }
    // мягкий ореол
    drawCircle(Brush.radialGradient(listOf(Aura.Brand[1].copy(alpha = 0.40f), Color.Transparent), c, r * 1.55f), r * 1.55f, c)
    // внешняя капля — смещена по фазе
    drawPath(
        blobPath(1.0f, phase + 1.4f),
        Brush.linearGradient(listOf(Aura.Brand[0].copy(alpha = 0.95f), Aura.Brand[2].copy(alpha = 0.55f)), Offset(c.x - r, c.y - r), Offset(c.x + r, c.y + r)),
    )
    // основная капля
    drawPath(
        blobPath(0.9f, phase),
        Brush.linearGradient(
            listOf(Aura.Brand[0], Aura.Brand[1], Aura.Brand[2]),
            Offset(c.x - r, c.y - r * 0.8f), Offset(c.x + r * 0.9f, c.y + r),
        ),
    )
    // блик
    val hl = Offset(c.x - r * 0.35f, c.y - r * 0.45f)
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), hl, r * 0.85f), r * 0.85f, hl)
    drawPath(blobPath(0.9f, phase), Color.White.copy(alpha = 0.35f), style = Stroke(1.2.dp.toPx()))
}

@Composable
private fun PlayButton(ui: WaveUi, onClick: () -> Unit) {
    val desc = if (ui.playing) "Пауза" else "Слушать «Мою волну»"
    val pulse by animateFloatAsState(if (ui.playing) 1.04f else 1f, tween(300), label = "playPulse")
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(78.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f)))
        Box(
            Modifier.size(64.dp)
                .clip(CircleShape)
                .background(Color.White)
                .semantics { contentDescription = desc }
                .clickableScale(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (ui.loading) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF0A0A0C), strokeWidth = 3.dp)
            } else {
                PlayPauseIcon(ui.playing, Color(0xFF0A0A0C), size = (36 * pulse).dp)
            }
        }
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    Row(
        Modifier.height(48.dp).glass(CircleShape, density = 0.3f, onMedia = true).clickable(onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("Настроить", style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}
