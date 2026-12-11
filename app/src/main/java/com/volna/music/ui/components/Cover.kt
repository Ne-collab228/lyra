package com.volna.music.ui.components

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.absoluteValue

/** Два цвета, детерминированно выбираемые по строке, — запасной вариант без обложки. */
fun seedColors(seed: String): Pair<Color, Color> {
    val h = seed.hashCode().absoluteValue
    val hue = (h % 360).toFloat()
    return Color.hsv(hue, 0.55f, 0.62f) to Color.hsv((hue + 48f) % 360f, 0.62f, 0.34f)
}

@Composable
fun Cover(
    url: String?,
    seed: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    contentDescription: String? = null,
    icon: ImageVector = Icons.Rounded.MusicNote,
) {
    val (a, b) = remember(seed) { seedColors(seed) }
    Box(
        modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(a, b)))
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null, tint = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxSize(0.38f),
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalPlatformContext.current).data(url).crossfade(300).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Цвета фона, полученные из обложки. */
@Immutable
data class CoverPalette(val dominant: Color, val vibrant: Color)

fun fallbackPalette(seed: String): CoverPalette {
    val (a, b) = seedColors(seed)
    return CoverPalette(a, b)
}

/** Приводит цвет к тёмному «фоновому» (L ≈ 0.18–0.22) с сохранением оттенка. */
fun Color.toBackgroundTone(lightness: Float = 0.2f, maxSaturation: Float = 0.6f): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[1] = hsl[1].coerceAtMost(maxSaturation)
    hsl[2] = lightness
    return Color(ColorUtils.HSLToColor(hsl))
}

@Composable
fun rememberCoverPalette(url: String?, seed: String): CoverPalette {
    val context = LocalContext.current
    val fallback = remember(seed) { fallbackPalette(seed) }
    val palette by produceState(fallback, url, seed) {
        value = if (url.isNullOrBlank()) fallback else (loadPalette(context, url) ?: fallback)
    }
    val dominant by animateColorAsState(palette.dominant, tween(600), label = "dominant")
    val vibrant by animateColorAsState(palette.vibrant, tween(600), label = "vibrant")
    return CoverPalette(dominant, vibrant)
}

private suspend fun loadPalette(context: Context, url: String): CoverPalette? = withContext(Dispatchers.IO) {
    runCatching {
        val request = ImageRequest.Builder(context).data(url).size(160).allowHardware(false).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@runCatching null
        val bmp = result.image.toBitmap()
        val p = Palette.from(bmp).maximumColorCount(16).generate()
        val dominant = p.getDominantColor(0xFF223344.toInt())
        val vibrant = p.getVibrantColor(p.getLightVibrantColor(dominant))
        CoverPalette(Color(dominant), Color(vibrant))
    }.getOrNull()
}

/** Квадратная обложка с заданной шириной. */
@Composable
fun SquareCover(
    url: String?, seed: String, modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    Cover(url, seed, modifier.fillMaxWidth().aspectRatio(1f), shape)
}
