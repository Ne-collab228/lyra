package com.volna.music.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.volna.music.domain.model.Track
import com.volna.music.ui.components.Cover
import com.volna.music.ui.components.NoClipReveal
import com.volna.music.ui.components.stageOf
import com.volna.music.ui.screens.player.fullPlayerCoverHeight
import com.volna.music.ui.theme.Dimens
import kotlinx.coroutines.launch

internal fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t

/** Скруглённый прямоугольник раскрывающегося плеера (в координатах его слоя). */
private class SheetClipShape(val left: Float, val right: Float, val bottom: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(left, 0f, right, bottom, CornerRadius(radius)))
}

/**
 * Полноэкранный плеер: «контейнерный» переход. Прямоугольник мини-плеера растёт до экрана (края, углы),
 * страница под ним затемняется, обложка летит из мини-плеера на своё место (отдельный «призрак» поверх),
 * блоки плеера проявляются по ходу раскрытия. Закрытие — свайп вниз с перетягиванием, отпускание
 * продолжает пружину с текущей скоростью. Всё читает [expansion] только в graphicsLayer/draw.
 */
@Composable
internal fun BoxWithConstraintsScope.PlayerSheetLayer(
    expansion: Animatable<Float, AnimationVector1D>,
    navInset: Dp,
    track: Track?,
    motion: Boolean,
    onExpand: (velocity: Float) -> Unit,
    onCollapse: (velocity: Float) -> Unit,
    /** Клип под приложением (0..1): пока он виден, лист прозрачный и страницу не затемняет. */
    clipReveal: () -> Float = NoClipReveal,
    content: @Composable (expansion: () -> Float, coverAlpha: () -> Float) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val heightPx = with(density) { maxHeight.toPx() }
    val widthPx = with(density) { maxWidth.toPx() }
    val miniBottomPx = with(density) { (Dimens.NavBarHeight + Dimens.MiniPlayerGap).toPx() + navInset.toPx() }
    val miniH = with(density) { Dimens.MiniPlayerHeight.toPx() }
    val miniInset = with(density) { 12.dp.toPx() }
    val miniRadius = with(density) { 30.dp.toPx() }

    // затемнение страницы под плеером
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = (expansion.value * 0.75f).coerceIn(0f, 0.75f) * (1f - clipReveal()) }.background(Color.Black))

    val dragState = rememberDraggableState { delta ->
        scope.launch { expansion.snapTo((expansion.value - delta / heightPx).coerceIn(0f, 1f)) }
    }
    val sheetColor = MaterialTheme.colorScheme.background
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                val e = expansion.value.coerceIn(0f, 1f)
                val bottom0 = heightPx - miniBottomPx
                val top = lerpF(bottom0 - miniH, 0f, e)
                val bottom = lerpF(bottom0, heightPx, e)
                val inset = lerpF(miniInset, 0f, e)
                val r = lerpF(miniRadius, 0f, e)
                translationY = top
                clip = e < 0.999f
                shape = SheetClipShape(inset, widthPx - inset, bottom - top, r)
                alpha = if (motion) stageOf(e, 0f, 0.2f) else 1f
            }
            .draggable(
                dragState, Orientation.Vertical,
                onDragStopped = { v ->
                    val threshold = with(density) { 800.dp.toPx() }
                    val ev = -v / heightPx
                    if (v > threshold || (v > -threshold && expansion.value < 0.75f)) onCollapse(ev) else onExpand(ev)
                },
            )
            .drawBehind { if (clipReveal() <= 0f) drawRect(sheetColor) },
    ) {
        content(
            { expansion.value.coerceIn(0f, 1f) },
            { if (motion) stageOf(expansion.value, 0.93f, 0.99f) else 1f },
        )
    }

    // «призрак» обложки: летит из мини-плеера в полноэкранный
    if (motion && track != null) {
        val coverH = fullPlayerCoverHeight(maxWidth, maxHeight)
        val miniCover = with(density) { 48.dp.toPx() }
        val miniCoverRadius = with(density) { 15.dp.toPx() }
        val miniCoverX = miniInset + with(density) { 10.dp.toPx() }
        Box(
            Modifier.size(maxWidth, coverH)
                .graphicsLayer {
                    val e = expansion.value
                    val p = (e * 1.06f).coerceIn(0f, 1f)
                    val bottom0 = heightPx - miniBottomPx
                    val sc = lerpF(miniCover / widthPx, 1f, p)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = sc; scaleY = sc
                    translationX = lerpF(miniCoverX, 0f, p)
                    translationY = lerpF(bottom0 - miniH + (miniH - miniCover) / 2f, 0f, p)
                    // с клипом обложка растворяется по пути: в раскрытом плеере её место занимает видео
                    alpha = (e * 12f).coerceIn(0f, 1f) * (1f - stageOf(e, 0.95f, 0.995f)) * (1f - clipReveal() * stageOf(e, 0.2f, 0.9f))
                }
                .drawWithContent {
                    val p = (expansion.value * 1.06f).coerceIn(0f, 1f)
                    val sc = lerpF(miniCover / widthPx, 1f, p)
                    // видимая область: квадрат (как обложка в мини-плеере) → вся обложка; радиус в локальных пикселях
                    val h = lerpF(size.width, size.height, p)
                    val rad = lerpF(miniCoverRadius, 0f, p) / sc
                    val path = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, h, CornerRadius(rad))) }
                    clipPath(path) { this@drawWithContent.drawContent() }
                },
        ) {
            Cover(track.thumbnailUrl, track.title, Modifier.fillMaxSize(), RectangleShape)
        }
    }
}
