package com.volna.music.ui.screens.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.volna.music.ui.components.WaveBackground
import com.volna.music.ui.components.WaveIcon
import com.volna.music.ui.components.clickableScale
import com.volna.music.ui.theme.volna

/** Большой блок «Моя волна». Кнопка «Настроить» видна всегда. */
@Composable
fun WaveHero(
    ui: WaveUi,
    onPlayPause: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 280.dp,
) {
    val colors = MaterialTheme.volna
    Box(
        modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(28.dp)),
    ) {
        WaveBackground(
            Modifier.fillMaxSize(),
            c1 = colors.waveStart, c2 = colors.waveMid, c3 = colors.waveEnd,
            level = if (ui.playing) 0.6f else 0.25f,
            animate = true,
        )
        // затемнение сверху для читаемости текста
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent, Color(0x55000000)))))

        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(WaveIcon, null, tint = colors.onMedia, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Моя волна", style = MaterialTheme.typography.headlineMedium, color = colors.onMedia)
            }
            Spacer(Modifier.height(2.dp))
            AnimatedContent(
                targetState = if (ui.active && ui.trackTitle != null) "${ui.trackTitle} — ${ui.trackArtist}" else ui.settings.summary(),
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) },
                label = "heroSubtitle",
            ) { text ->
                Text(
                    text, style = MaterialTheme.typography.bodyLarge, color = colors.onMediaVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                PlayButton(ui, onPlayPause)
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsButton(onSettings)
                Spacer(Modifier.width(10.dp))
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ui.settings.activeLabels().forEach { label ->
                        Box(
                            Modifier.clip(CircleShape).background(Color(0x33FFFFFF)).clickable(onClick = onSettings)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) { Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onMedia, maxLines = 1) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayButton(ui: WaveUi, onClick: () -> Unit) {
    val desc = if (ui.playing) "Пауза" else "Слушать «Мою волну»"
    val pulse by animateFloatAsState(if (ui.playing) 1.04f else 1f, tween(300), label = "playPulse")
    Box(
        Modifier.size(76.dp)
            .clip(CircleShape)
            .background(Color.White)
            .semantics { contentDescription = desc }
            .clickableScale(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (ui.loading) {
            CircularProgressIndicator(Modifier.size(32.dp), color = Color(0xFF04201B), strokeWidth = 3.dp)
        } else {
            AnimatedContent(
                targetState = ui.playing,
                transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(220), 0.6f)) togetherWith (fadeOut(tween(120)) + scaleOut(tween(120), 0.6f)) },
                label = "heroPlayIcon",
            ) { playing ->
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null,
                    tint = Color(0xFF04201B), modifier = Modifier.size((38 * pulse).dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    Row(
        Modifier.height(44.dp).clip(CircleShape).background(Color(0x66000000))
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tune, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Настроить", style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}
