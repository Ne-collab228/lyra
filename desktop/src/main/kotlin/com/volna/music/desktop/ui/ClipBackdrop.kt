package com.volna.music.desktop.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import com.volna.music.desktop.clip.ClipSurface
import com.volna.music.desktop.clip.clipShade
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect

/**
 * Клип на месте фона: кадр растянут с обрезкой по центру на всё окно (в полном плеере виден тот же участок, что и вокруг),
 * поверх — затемнение [shade] по яркости клипа (тёмный виден, на белом читается текст), меняется за 1,5 с.
 * Новый кадр перерисовывает только этот слой.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ClipBackdrop(surface: ClipSurface, shade: (brightness: Float) -> Brush, modifier: Modifier = Modifier) {
    val alpha by rememberFade(surface.visible)
    val level = remember { Animatable(surface.brightness) }
    LaunchedEffect(surface) {
        snapshotFlow { surface.brightness }.collectLatest {
            // пока клипа не видно, переходить не от чего
            if (alpha <= 0.05f) level.snapTo(it) else level.animateTo(it, tween(1_500))
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val window = LocalWindowInfo.current
    val paint = remember { Paint() }
    Box(
        modifier.onGloballyPositioned { origin = it.positionInWindow() }.clipToBounds().graphicsLayer().drawBehind {
            val a = alpha
            if (a <= 0f) return@drawBehind
            surface.serial // новый кадр — повод перерисовать
            val frame = surface.image?.takeUnless { it.isClosed } ?: return@drawBehind
            // в проверках без окна размер окна неизвестен: тогда кадр ложится на сам слой
            val w = window.containerSize.width.toFloat().takeIf { it > 0 } ?: size.width
            val h = window.containerSize.height.toFloat().takeIf { it > 0 } ?: size.height
            val scale = maxOf(w / frame.width, h / frame.height)
            val left = (w - frame.width * scale) / 2 - origin.x
            val top = (h - frame.height * scale) / 2 - origin.y
            paint.alpha = (a * 255).toInt()
            drawIntoCanvas {
                it.nativeCanvas.drawImageRect(
                    frame, Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()),
                    Rect.makeXYWH(left, top, frame.width * scale, frame.height * scale),
                    FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE), paint, true,
                )
            }
            drawRect(shade(level.value), alpha = a)
        },
    )
}

@Composable
private fun rememberFade(visible: Boolean) = animateFloatAsState(if (visible) 1f else 0f, tween(600), label = "clip")

/**
 * Затемнение клипа под основным окном: на белом кадре 75 %, на тёмном 40 %. Боковая и нижняя панели получаются плотнее
 * за счёт своих подложек.
 */
val ClipShadeMain: (Float) -> Brush = { level -> SolidColor(Color.Black.copy(alpha = clipShade(level, limit = 0.25f, floor = 0.40f))) }

/** В полном плеере слабее: слева под обложкой клип виден лучше, справа под очередью и текстом темнее. */
val ClipShadePlayer: (Float) -> Brush = { level ->
    val left = Color.Black.copy(alpha = clipShade(level, limit = 0.40f, floor = 0.30f))
    val right = Color.Black.copy(alpha = clipShade(level, limit = 0.28f, floor = 0.38f))
    Brush.horizontalGradient(0f to left, 0.45f to left, 0.62f to right, 1f to right)
}
