package com.volna.music.ui.components

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.graphics.toArgb
import com.volna.music.ui.theme.Aura
import com.volna.music.ui.theme.Lagoon

/**
 * Слой, в который записан контент экрана под «стеклом». Стеклянные плашки рисуют из него размытую копию
 * (RenderEffect, API 31+). Если слоя нет или API ниже 31 — полупрозрачная заливка.
 */
val LocalBackdrop = compositionLocalOf<GraphicsLayer?> { null }

@Composable
fun rememberBackdrop(): GraphicsLayer = rememberGraphicsLayer()

/** Источник для «стекла»: контент этого узла записывается в [layer] и рисуется как обычно. */
fun Modifier.backdropSource(layer: GraphicsLayer): Modifier = drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/**
 * «Жидкое стекло»: размытый фон под плашкой + полупрозрачная светлая заливка + тонкая обводка со
 * светлым верхним краем.
 */
fun Modifier.glass(
    shape: Shape = CircleShape,
    /** Насколько плотная заливка: 0 — лёгкое стекло, 1 — почти матовое. */
    density: Float = 0.5f,
    blurRadius: Float = 28f,
    tint: Color = Color.White,
): Modifier = composed {
    val backdrop = LocalBackdrop.current
    val blurLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val canBlur = backdrop != null && Build.VERSION.SDK_INT >= 31
    this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .drawBehind {
            val outline = shape.createOutline(size, layoutDirection, this)
            val clip = outline.toPath()
            if (canBlur && backdrop != null) {
                blurLayer.renderEffect = BlurEffect(blurRadius, blurRadius, TileMode.Clamp)
                blurLayer.record(size = IntSize(size.width.toInt(), size.height.toInt())) {
                    translate(-origin.x, -origin.y) { drawLayer(backdrop) }
                }
                clipPath(clip) {
                    drawLayer(blurLayer)
                    drawRect(Color.Black.copy(alpha = 0.30f + 0.4f * density))
                }
            } else {
                clipPath(clip) { drawRect(Color(0xFF15151A).copy(alpha = 0.82f + 0.16f * density)) }
            }
            clipPath(clip) {
                drawRect(
                    Brush.linearGradient(
                        listOf(tint.copy(alpha = 0.16f), tint.copy(alpha = 0.05f)),
                        start = Offset.Zero, end = Offset(size.width, size.height),
                    ),
                )
            }
            val w = 1.dp.toPx()
            drawPath(
                clip,
                Brush.linearGradient(
                    listOf(tint.copy(alpha = 0.40f), tint.copy(alpha = 0.08f), tint.copy(alpha = 0.16f)),
                    start = Offset.Zero, end = Offset(size.width, size.height),
                ),
                style = Stroke(w),
            )
        }
}

private fun Outline.toPath(): Path = when (this) {
    is Outline.Rectangle -> Path().apply { addRect(rect) }
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
    is Outline.Generic -> path
}

/** Стеклянная капсула-контейнер для ряда кнопок. */
@Composable
fun GlassCapsule(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    density: Float = 0.5f,
    content: @Composable RowScope.() -> Unit,
) {
    Row(modifier.glass(shape, density), verticalAlignment = Alignment.CenterVertically, content = content)
}

/** Круглая стеклянная кнопка с иконкой. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    description: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    tint: Color = Color.White,
    density: Float = 0.5f,
) {
    Box(
        modifier.size(size).glass(CircleShape, density)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .clickableScale(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(iconSize), tint = tint) }
}

// ───────────── Фон-свечение ─────────────

/** Приглушённая версия цвета для фонового свечения. */
fun Color.aura(lightness: Float = 0.34f, maxSaturation: Float = 0.62f): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[1] = hsl[1].coerceAtMost(maxSaturation)
    hsl[2] = lightness
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Брендовые цвета для спокойных экранов. */
val BrandAura = listOf(Color(0xFF1F8F86), Color(0xFF2F5FA8), Color(0xFF5A4BB8))

/**
 * Фон «Ауры»: почти чёрная база и три мягких цветовых пятна. Цвета анимируются при смене трека.
 * Пятна — радиальные градиенты (без blur), поэтому одинаково работают на любом API.
 */
@Composable
fun AuraBackground(
    colors: List<Color>,
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
    base: Color = Aura.Base,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val c1 by animateColorAsState(colors.getOrElse(0) { BrandAura[0] }, tween(700), label = "aura1")
    val c2 by animateColorAsState(colors.getOrElse(1) { colors.getOrElse(0) { BrandAura[1] } }, tween(700), label = "aura2")
    val c3 by animateColorAsState(colors.getOrElse(2) { colors.getOrElse(1) { BrandAura[2] } }, tween(700), label = "aura3")
    Box(
        modifier.background(base).drawBehind {
            val w = size.width
            val h = size.height
            fun blob(color: Color, cx: Float, cy: Float, r: Float, a: Float) {
                val center = Offset(w * cx, h * cy)
                drawCircle(
                    Brush.radialGradient(listOf(color.copy(alpha = a * intensity), Color.Transparent), center, r),
                    radius = r, center = center,
                )
            }
            blob(c1, 0.05f, 0.02f, w * 1.15f, 0.55f)
            blob(c2, 1.0f, 0.38f, w * 1.0f, 0.38f)
            blob(c3, 0.1f, 0.88f, w * 1.05f, 0.30f)
            // затемнение к низу — под навигацией и мини-плеером фон почти чёрный
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, base.copy(alpha = 0.55f)), startY = h * 0.45f, endY = h))
        },
        content = content,
    )
}

/** Растворяет правый край (и левый при [start]) контента — для горизонтально прокручиваемых рядов. */
fun Modifier.fadeEdge(end: Dp = 28.dp, start: Dp = 0.dp): Modifier =
    this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = size.width
            if (end > 0.dp) drawRect(
                Brush.horizontalGradient(0f to Color.Black, ((w - end.toPx()) / w).coerceIn(0f, 1f) to Color.Black, 1f to Color.Transparent),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
            if (start > 0.dp) drawRect(
                Brush.horizontalGradient(0f to Color.Transparent, (start.toPx() / w).coerceIn(0f, 1f) to Color.Black),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
        }
