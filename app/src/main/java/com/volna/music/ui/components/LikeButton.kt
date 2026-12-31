package com.volna.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp as ThumbUpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.volna.music.domain.model.LikeStatus
import com.volna.music.ui.theme.volna
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** «Палец вверх» (как в YouTube Music): контур — нет лайка, залитый акцентом — лайк; пружина, кольцо и частицы. */
@Composable
fun LikeButton(
    liked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 28.dp,
    idleTint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val scale = remember { Animatable(1f) }
    val burst = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    val haptic = LocalHapticFeedback.current
    val likeColor = MaterialTheme.volna.likedThumb.takeOrElse { MaterialTheme.colorScheme.primary }
    LaunchedEffect(liked) {
        if (first) { first = false; return@LaunchedEffect }
        if (liked) {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            burst.snapTo(0f)
            launch { burst.animateTo(1f, tween(600)) }
            scale.snapTo(0.6f)
            scale.animateTo(1f, com.volna.music.ui.theme.Motion.pop())
        } else {
            scale.snapTo(0.85f)
            scale.animateTo(1f, spring(dampingRatio = 0.6f))
        }
    }
    Box(
        modifier
            .size(size)
            .semantics {
                role = Role.Button
                contentDescription = "Нравится"
                stateDescription = if (liked) "Отмечено" else "Не отмечено"
            }
            .clickable(onClick = onClick)
            .drawBehind {
                val p = burst.value
                if (p < 1f) {
                    val c = center
                    // расходящееся кольцо
                    drawCircle(
                        likeColor.copy(alpha = 0.5f * (1f - p)), radius = this.size.minDimension * (0.25f + 0.45f * p),
                        center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx() * (1f - p) + 0.5f),
                    )
                    val n = 8
                    for (i in 0 until n) {
                        val ang = (2 * PI * i / n).toFloat()
                        val dist = this.size.minDimension * (0.35f + 0.55f * p)
                        drawCircle(
                            likeColor.copy(alpha = (1f - p).coerceIn(0f, 1f)),
                            radius = 3.dp.toPx() * (1f - p * 0.5f),
                            center = Offset(c.x + cos(ang) * dist, c.y + sin(ang) * dist),
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (liked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUpOutline,
            contentDescription = null,
            tint = if (liked) likeColor else idleTint,
            modifier = Modifier.size(iconSize).graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        )
    }
}

fun LikeStatus.isLiked() = this == LikeStatus.LIKE

/** Большой палец вверх по двойному тапу на обложке. [trigger] меняется при каждом лайке. */
@Composable
fun LikeBurst(trigger: Int, modifier: Modifier = Modifier) {
    val p = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(trigger) {
        if (first) { first = false; return@LaunchedEffect }
        p.snapTo(0f)
        p.animateTo(1f, tween(600))
    }
    if (p.value < 1f) {
        val v = p.value
        val scale = if (v < 0.3f) 0.4f + v / 0.3f * 0.9f else 1.3f - (v - 0.3f) * 0.2f
        Icon(
            Icons.Rounded.ThumbUp, null,
            tint = MaterialTheme.volna.likedThumb.takeOrElse { MaterialTheme.colorScheme.primary },
            modifier = modifier.size(96.dp).graphicsLayer {
                scaleX = scale; scaleY = scale
                alpha = if (v < 0.6f) 1f else (1f - (v - 0.6f) / 0.4f)
            },
        )
    }
}
