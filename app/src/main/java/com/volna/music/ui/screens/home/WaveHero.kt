package com.volna.music.ui.screens.home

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
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.components.glass
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.volna
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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
) {
    val colors = MaterialTheme.volna
    val shape = RoundedCornerShape(38.dp)
    Box(
        modifier.fillMaxWidth().height(height).clip(shape),
    ) {
        WaveHeroBackground(ui.playing, Modifier.fillMaxSize())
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
        )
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

@Composable
private fun LiveBadge(active: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.glass(CircleShape, density = 0.3f).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (active) Color(0xFF2EE6C5) else Color(0xFF8B8D99)))
        Spacer(Modifier.width(8.dp))
        Text(if (active) "В эфире" else "Бесконечный поток", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.volna.onMedia)
    }
}

/** Живая капля: контур «дышит» (морфинг гармоник), внутри — звезда Lyra. */
@Composable
fun WaveOrb(playing: Boolean, modifier: Modifier = Modifier) {
    val frozen = LocalWaveFrozenTime.current
    val phase: Float = if (frozen != null) frozen else {
        val t = rememberInfiniteTransition(label = "orb")
        val v by t.animateFloat(
            0f, (2 * PI).toFloat(),
            infiniteRepeatable(tween(if (playing) 6000 else 11000, easing = LinearEasing), RepeatMode.Restart),
            label = "orbPhase",
        )
        v
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { drawStarGlow(phase) }
        Icon(
            painterResource(R.drawable.ic_launcher_monochrome), null,
            tint = Color.White, modifier = Modifier.fillMaxSize(0.98f),
        )
    }
}

/** Свечение звезды Lyra: «дышащий» белый ореол и мягкая светлая капля под ней. */
private fun DrawScope.drawStarGlow(phase: Float) {
    val c = center
    val r = size.minDimension * 0.36f
    val breathe = 1f + 0.08f * sin(phase * 2f)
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
                AnimatedContent(
                    targetState = ui.playing,
                    transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(220), 0.6f)) togetherWith (fadeOut(tween(120)) + scaleOut(tween(120), 0.6f)) },
                    label = "heroPlayIcon",
                ) { playing ->
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null,
                        tint = Color(0xFF0A0A0C), modifier = Modifier.size((34 * pulse).dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    Row(
        Modifier.height(48.dp).glass(CircleShape, density = 0.3f).clickable(onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("Настроить", style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}
