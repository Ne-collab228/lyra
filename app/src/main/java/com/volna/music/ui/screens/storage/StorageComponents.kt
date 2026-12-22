package com.volna.music.ui.screens.storage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.volna.music.data.storage.StorageCategory
import com.volna.music.ui.components.formatBytes
import com.volna.music.ui.theme.Lagoon
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion

/** Цвет категории на полосе, в легенде и в карточках. */
val StorageCategory.color: Color
    get() = when (this) {
        StorageCategory.DOWNLOADS -> Lagoon.Aqua
        StorageCategory.STREAM -> Lagoon.Blue
        StorageCategory.IMAGES -> Lagoon.Violet
        StorageCategory.APP_DATA -> Lagoon.Coral
        StorageCategory.OTHER -> Color(0xFF8A8D9A)
    }

/** Байты, плавно «докручиваемые» до значения (появление цифр). */
@Composable
fun animatedBytes(target: Long): Long {
    val enabled = LocalMotionEnabled.current
    val v by animateFloatAsState(
        target.toFloat(), tween(if (enabled) Motion.Long else 0, easing = Motion.Emphasized), label = "bytes",
    )
    return v.toLong()
}

@Composable
fun AnimatedBytesText(bytes: Long, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium, color: Color = Color.Unspecified) {
    Text(formatBytes(animatedBytes(bytes)), modifier, style = style, color = color)
}

/** Сегментированная полоса: сегменты «вырастают» слева направо. */
@Composable
fun UsageBar(segments: List<Pair<Color, Long>>, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 16.dp, track: Color = com.volna.music.ui.components.faintLine(0.08f)) {
    val enabled = LocalMotionEnabled.current
    val progress = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(Unit) { if (enabled) progress.animateTo(1f, tween(Motion.Long, easing = Motion.Emphasized)) }
    val total = segments.sumOf { it.second }.coerceAtLeast(1L)
    Canvas(modifier.fillMaxWidth().height(height).clip(CircleShape).background(track)) {
        val gap = 2.dp.toPx()
        var x = 0f
        val visible = segments.filter { it.second > 0 }
        visible.forEachIndexed { i, (color, bytes) ->
            val w = size.width * bytes / total * progress.value
            val drawW = (w - if (i < visible.lastIndex) gap else 0f).coerceAtLeast(0f)
            // Мелкие сегменты не должны исчезать совсем.
            val minW = if (w > 0f) minOf(size.height, w) else 0f
            if (drawW > 0f || minW > 0f) drawRoundRect(color, Offset(x, 0f), Size(maxOf(drawW, minW), size.height), CornerRadius(size.height / 2))
            x += w
        }
    }
}

/** Тонкая полоса «занято/всего» одним цветом. */
@Composable
fun FractionBar(fraction: Float, color: Color, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 6.dp) {
    val enabled = LocalMotionEnabled.current
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(if (enabled) Motion.Long else 0, easing = Motion.Emphasized), label = "fraction")
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(com.volna.music.ui.components.faintLine(0.08f))) {
        Box(Modifier.fillMaxWidth(f).height(height).clip(CircleShape).background(color))
    }
}

@Composable
fun LegendDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(10.dp).clip(CircleShape).background(color))
}

/** Строка-вход в разделе «Настройки» (в группе «Загрузки»): открывает «Память». */
@Composable
fun StorageEntryRow(usedBytes: Long, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Lagoon.Aqua.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Storage, null, Modifier.size(20.dp), tint = Lagoon.Aqua) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Память", style = MaterialTheme.typography.titleMedium)
            Text(
                "Скачано ${formatBytes(usedBytes)} · кэш, лимиты, SD-карта",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
            )
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal val streamLimitOptions: List<Pair<Long, String>> = listOf(
    128L * 1024 * 1024 to "128 МБ",
    256L * 1024 * 1024 to "256 МБ",
    512L * 1024 * 1024 to "512 МБ",
    1024L * 1024 * 1024 to "1 ГБ",
    Long.MAX_VALUE to "Без лимита",
)

internal fun streamLimitLabel(bytes: Long) = streamLimitOptions.firstOrNull { it.first == bytes }?.second
    ?: if (bytes == Long.MAX_VALUE) "Без лимита" else formatBytes(bytes)

internal val downloadLimitOptions = listOf(0, 500, 1024, 2048, 5120, 10240, 20480)

internal fun downloadLimitLabel(mb: Int) = when {
    mb == 0 -> "Без ограничений"
    mb >= 1024 -> "${mb / 1024} ГБ"
    else -> "$mb МБ"
}

