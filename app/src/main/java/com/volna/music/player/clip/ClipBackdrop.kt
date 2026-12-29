package com.volna.music.player.clip

import android.content.Context
import android.graphics.Matrix
import android.view.TextureView
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.ui.components.stageOf
import com.volna.music.ui.theme.LocalMotionEnabled
import com.volna.music.ui.theme.Motion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Затемнение под списками экранов: белый текст читается и на белом клипе. */
private const val DIM_SCREENS = 0.68f
/** Под плеером: сверху (обложка сама закрывает кадр), в середине и под кнопками. */
private const val DIM_PLAYER_TOP = 0.42f
private const val DIM_PLAYER_MIDDLE = 0.56f
private const val DIM_PLAYER_BOTTOM = 0.74f

/** Сколько видео ещё живёт после того, как показывать стало негде (свернули плеер в светлой теме). */
private const val SURFACE_LINGER_MS = 10_000L

/** Прозрачность экранов под плеером: с клипом они уступают место, чтобы не просвечивать сквозь плеер. */
internal fun screensAlpha(reveal: Float, expansion: Float): Float =
    if (reveal > 0f) 1f - stageOf(expansion, 0f, 0.35f) else 1f

@Stable
internal class ClipReveal(
    /** 0 — градиент, 1 — видео. */
    val value: () -> Float,
    /** Нужен ли слой видео в композиции. */
    val needed: Boolean,
)

/**
 * Сообщает контроллеру, на экране ли приложение и есть ли где показывать клип, и превращает
 * «кадр есть» в плавную долю [ClipReveal.value].
 */
@Composable
internal fun rememberClipReveal(controller: ClipController, surfaceVisible: Boolean): ClipReveal {
    val reveal = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var stops by remember { mutableIntStateOf(0) }
    // onStop приходит и при погашенном экране: плеер освобождается сразу, без ожидания рекомпозиции
    LifecycleStartEffect(controller) {
        controller.setConditions { it.copy(foreground = true) }
        onStopOrDispose {
            controller.setConditions { it.copy(foreground = false) }
            stops++
            // кадра после возврата не будет, пока плеер не откроется заново: начинаем с градиента
            scope.launch(start = CoroutineStart.UNDISPATCHED) { reveal.snapTo(0f) }
        }
    }
    LaunchedEffect(controller, surfaceVisible) {
        if (!surfaceVisible) delay(SURFACE_LINGER_MS)
        controller.setConditions { it.copy(surfaceVisible = surfaceVisible) }
    }
    val visible by controller.visible.collectAsState()
    val active by controller.active.collectAsStateWithLifecycle()
    val motion = LocalMotionEnabled.current
    LaunchedEffect(visible, motion, stops) {
        val target = if (visible) 1f else 0f
        if (motion) reveal.animateTo(target, tween(Motion.Medium * 2)) else reveal.snapTo(target)
    }
    val showing by remember { derivedStateOf { reveal.value > 0f } }
    return remember(active, showing) { ClipReveal({ reveal.value }, active || showing) }
}

/**
 * Слой клипа под всем приложением: видео [video] и затемнение поверх него. Один и тот же слой виден и под
 * экранами, и под раскрытым плеером, поэтому раскрытие плеера не пересоздаёт и не двигает картинку.
 */
@Composable
internal fun ClipBackdrop(
    reveal: () -> Float,
    expansion: () -> Float,
    /** false (светлая тема) — под экранами клипа нет, он проявляется только вместе с плеером. */
    underScreens: Boolean,
    modifier: Modifier = Modifier,
    video: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxSize().graphicsLayer { alpha = if (underScreens) 1f else stageOf(expansion(), 0f, 0.35f) * reveal() }) {
        video()
        Box(
            Modifier.fillMaxSize().drawBehind {
                val e = expansion().coerceIn(0f, 1f)
                fun dim(player: Float) = Color.Black.copy(alpha = DIM_SCREENS + (player - DIM_SCREENS) * e)
                drawRect(Brush.verticalGradient(0f to dim(DIM_PLAYER_TOP), 0.55f to dim(DIM_PLAYER_MIDDLE), 1f to dim(DIM_PLAYER_BOTTOM)))
            },
        )
    }
}

/** Картинка клипа. TextureView: участвует в прозрачности и анимациях, в отличие от SurfaceView. */
@Composable
internal fun ClipVideo(controller: ClipController, modifier: Modifier = Modifier) {
    val size by controller.videoSize.collectAsStateWithLifecycle()
    val holder = remember { arrayOfNulls<ClipTextureView>(1) }
    AndroidView(
        factory = { context -> ClipTextureView(context).also { holder[0] = it } },
        modifier = modifier.fillMaxSize(),
        update = { it.videoSize = size },
    )
    DisposableEffect(controller) {
        val output = holder[0]?.let(::TextureViewOutput)
        output?.let(controller::attach)
        onDispose { output?.let(controller::detach) }
    }
}

/** TextureView растягивает кадр на весь себя — возвращаем пропорции: «cover» по центру. */
internal class ClipTextureView(context: Context) : TextureView(context) {
    var videoSize = ClipVideoSize(16, 9)
        set(value) {
            if (field == value) return
            field = value
            applyCover()
        }

    init {
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyCover()
    }

    private fun applyCover() {
        val (sx, sy) = coverScale(width, height, videoSize.width, videoSize.height, videoSize.pixelRatio)
        setTransform(Matrix().apply { setScale(sx, sy, width / 2f, height / 2f) })
    }
}
