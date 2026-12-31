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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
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
 *
 * [clean] — доля «чистого вида» развёрнутого плеера (0..1). Слой плеера ([fit]) переводит кадр из всего окна в свои границы
 * (справа от меню, над нижней панелью) и почти снимает затемнение; слой основного окна уходит в чёрный под меню и панелью.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ClipBackdrop(
    surface: ClipSurface, shade: (brightness: Float) -> Brush, modifier: Modifier = Modifier,
    clean: () -> Float = { 0f }, fit: Boolean = false,
) {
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
            val k = clean().coerceIn(0f, 1f)
            val a = alpha
            // чёрные поля вписанного кадра появляются вместе с ним; пока клипа нет, виден градиент трека под слоем
            if (fit && k * a > 0f) drawRect(Color.Black, alpha = k * a)
            val frame = if (a <= 0f) null else {
                surface.serial // новый кадр — повод перерисовать
                surface.image?.takeUnless { it.isClosed }
            }
            if (frame != null) {
                // в проверках без окна размер окна неизвестен: тогда кадр ложится на сам слой
                val w = window.containerSize.width.toFloat().takeIf { it > 0 } ?: size.width
                val h = window.containerSize.height.toFloat().takeIf { it > 0 } ?: size.height
                var target = clipPlace(frame.width, frame.height, w, h).translate(-origin)
                if (fit && k > 0f) target = lerp(target, cleanPlace(frame.width, frame.height, size.width, size.height), k)
                paint.alpha = (a * 255).toInt()
                drawIntoCanvas {
                    it.nativeCanvas.drawImageRect(
                        frame, Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()),
                        Rect.makeXYWH(target.left, target.top, target.width, target.height),
                        FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE), paint, true,
                    )
                }
                drawRect(shade(level.value), alpha = if (fit) a * (1f - k) else a)
                if (fit && k > 0f) drawRect(Color.Black, alpha = CLEAN_SHADE * a * k)
            }
            if (!fit && k > 0f) drawRect(Color.Black, alpha = k)
        },
    )
}

/**
 * Затемнение под текстом, лежащим прямо на клипе: только справа, где строки шириной [textWidth], с плавным краем —
 * прямоугольника не видно. Чем светлее клип, тем плотнее; без кадра его нет.
 */
@Composable
fun ClipTextShade(surface: ClipSurface, textWidth: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val alpha by rememberFade(surface.visible)
    val level = remember { Animatable(surface.brightness) }
    LaunchedEffect(surface) { snapshotFlow { surface.brightness }.collectLatest { level.animateTo(it, tween(1_500)) } }
    Box(
        modifier.graphicsLayer().drawBehind {
            if (alpha <= 0f) return@drawBehind
            val dense = Color.Black.copy(alpha = clipShade(level.value, limit = TEXT_LIMIT, floor = TEXT_FLOOR) * alpha)
            val text = textWidth.toPx()
            drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to dense, startX = size.width - text * 1.45f, endX = size.width - text * 0.8f))
        },
    )
}

private const val TEXT_LIMIT = 0.5f
private const val TEXT_FLOOR = 0.12f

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

/** Кадр [frameW]×[frameH] с обрезкой по центру на всю область. */
internal fun clipPlace(frameW: Int, frameH: Int, areaW: Float, areaH: Float): androidx.compose.ui.geometry.Rect =
    centered(frameW, frameH, areaW, areaH, maxOf(areaW / frameW, areaH / frameH))

/** Кадр чистого вида: с обрезкой по центру, а если пришлось бы срезать больше [MAX_CROP] — целиком с полями. */
internal fun cleanPlace(frameW: Int, frameH: Int, areaW: Float, areaH: Float): androidx.compose.ui.geometry.Rect {
    val cover = maxOf(areaW / frameW, areaH / frameH)
    val contain = minOf(areaW / frameW, areaH / frameH)
    val crop = 1f - contain / cover
    return centered(frameW, frameH, areaW, areaH, if (crop > MAX_CROP) contain else cover)
}

private fun centered(frameW: Int, frameH: Int, areaW: Float, areaH: Float, scale: Float) =
    androidx.compose.ui.geometry.Rect(Offset((areaW - frameW * scale) / 2, (areaH - frameH * scale) / 2), Size(frameW * scale, frameH * scale))

private const val MAX_CROP = 0.12f

/** Затемнение клипа в чистом виде: текста поверх него нет. */
private const val CLEAN_SHADE = 0.05f
