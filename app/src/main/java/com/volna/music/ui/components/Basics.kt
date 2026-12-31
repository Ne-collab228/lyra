package com.volna.music.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Собственная иконка «Волна»: три синусоидальные ленты. */
val WaveIcon: ImageVector by lazy {
    ImageVector.Builder("VolnaWave", 24.dp, 24.dp, 24f, 24f).apply {
        for ((y, w) in listOf(6.5f to 1.8f, 12f to 2.2f, 17.5f to 1.8f)) {
            path(
                stroke = SolidColor(Color.Black), strokeLineWidth = w, strokeLineCap = StrokeCap.Round,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(2.5f, y)
                curveTo(5.5f, y - 3.2f, 8.5f, y - 3.2f, 12f, y)
                curveTo(15.5f, y + 3.2f, 18.5f, y + 3.2f, 21.5f, y)
            }
        }
    }.build()
}

/** Состояние загрузки данных экрана. */
@Immutable
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Error(val message: String) : Load<Nothing>
    data class Ready<T>(val data: T) : Load<T>
}

fun <T> Load<T>.dataOrNull(): T? = (this as? Load.Ready<T>)?.data

/** Человекочитаемая ошибка по исключению (всегда по-русски, без технических подробностей). */
fun Throwable.userMessage(): String = when (this) {
    is com.volna.music.domain.NotLoggedInException -> "Войдите в аккаунт, чтобы увидеть это"
    is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException,
    is java.net.SocketException, is javax.net.ssl.SSLException,
    is com.volna.music.data.innertube.InnertubeNetworkException -> "Нет соединения с сетью. Проверьте интернет и попробуйте снова"
    is com.volna.music.data.innertube.InnertubeHttpException -> when (code) {
        401 -> "Нужно войти в аккаунт"
        403 -> "YouTube Music отказал в доступе (403). Попробуйте позже или войдите в аккаунт заново"
        404 -> "Страница не найдена"
        429 -> "Слишком много запросов. Подождите минуту и повторите"
        in 500..599 -> "Сервис YouTube Music временно недоступен. Повторите позже"
        else -> "Ошибка YouTube Music (HTTP $code)"
    }
    is com.volna.music.data.innertube.InnertubeException -> message ?: "Не удалось получить данные от YouTube Music"
    is com.volna.music.domain.StreamUnavailableException -> "Не удалось получить аудио этого трека. Попробуйте другой или повторите позже"
    is java.io.IOException -> "Нет соединения с сетью. Проверьте интернет и попробуйте снова"
    is UnsupportedOperationException -> "Эта функция пока недоступна"
    else -> message?.takeIf { m -> m.any { it in 'А'..'я' || it == 'ё' || it == 'Ё' } } ?: "Что-то пошло не так. Попробуйте ещё раз"
}

// ───────────── Shimmer / скелетоны ─────────────

fun Modifier.shimmer(): Modifier = composed {
    val motion = com.volna.music.ui.theme.LocalMotionEnabled.current
    // desktop, «меньше нагрузки»: ровный блок без бегущего блика, кадры не запрашиваются
    val progress = if (motion && !DesktopMotion.still) {
        val running by rememberInfiniteTransition(label = "shimmer").animateFloat(
            initialValue = -1f, targetValue = 2f,
            animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
            label = "shimmerX",
        )
        running
    } else 0.5f
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    drawBehind {
        val w = size.width.coerceAtLeast(1f)
        val x = progress * w
        drawRect(
            Brush.linearGradient(
                colors = listOf(base, highlight, base),
                start = Offset(x - w * 0.5f, 0f),
                end = Offset(x + w * 0.5f, size.height * 0.4f),
            ),
        )
    }
}

@Composable
fun SkeletonBox(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(12.dp)) {
    Box(modifier.clip(shape).shimmer())
}

@Composable
fun ShelfSkeleton(modifier: Modifier = Modifier, circle: Boolean = false) {
    Column(modifier) {
        SkeletonBox(Modifier.padding(horizontal = 16.dp).width(160.dp).height(22.dp))
        Spacer(Modifier.height(12.dp))
        androidx.compose.foundation.layout.Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(3) {
                Column {
                    SkeletonBox(Modifier.size(140.dp), if (circle) CircleShape else RoundedCornerShape(16.dp))
                    Spacer(Modifier.height(8.dp))
                    SkeletonBox(Modifier.width(110.dp).height(14.dp))
                    Spacer(Modifier.height(6.dp))
                    SkeletonBox(Modifier.width(70.dp).height(12.dp))
                }
            }
        }
    }
}

@Composable
fun TrackRowSkeleton(modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkeletonBox(Modifier.size(52.dp), RoundedCornerShape(12.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            SkeletonBox(Modifier.fillMaxWidth(0.6f).height(14.dp))
            Spacer(Modifier.height(8.dp))
            SkeletonBox(Modifier.fillMaxWidth(0.35f).height(12.dp))
        }
    }
}

@Composable
fun ListSkeleton(rows: Int = 8, modifier: Modifier = Modifier) {
    Column(modifier) { repeat(rows) { TrackRowSkeleton() } }
}

// ───────────── Пустые состояния и ошибки ─────────────

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (text != null) {
            Text(
                text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    EmptyState(
        icon = Icons.Rounded.CloudOff,
        title = "Не получилось",
        text = message,
        modifier = modifier,
        actionLabel = if (onRetry != null) "Повторить" else null,
        onAction = onRetry,
    )
}

// ───────────── Нажатие ─────────────

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.clickableScale(
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) com.volna.music.ui.theme.Motion.PressScale else 1f, com.volna.music.ui.theme.Motion.press(), label = "press")
    graphicsLayer { scaleX = scale; scaleY = scale }
        .combinedClickable(
            interactionSource = source, indication = null, enabled = enabled,
            onLongClick = onLongClick, onClick = onClick,
        )
}

/** Крупный заголовок корневого экрана. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    androidx.compose.foundation.layout.Column(modifier.fillMaxWidth()) {
    com.volna.music.ui.season.SeasonGarland()
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold),
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.titleLarge,
        modifier = modifier.padding(horizontal = 16.dp),
    )
}

