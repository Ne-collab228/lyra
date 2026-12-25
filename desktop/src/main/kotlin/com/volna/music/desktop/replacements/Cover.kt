// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/Cover.kt: отличается только loadPalette (Palette и Context Android недоступны). Остальное — копия; при правках оригинала синхронизировать.
package com.volna.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.absoluteValue

/** Два цвета (акцент и второй акцент) для свечения, детерминированно по строке — когда обложки нет. */
fun seedColors(seed: String): Pair<Color, Color> {
    val p = artPalette(seed)
    // у светлой палитры «bg» не подходит для свечения — берём акценты
    return p.a to p.b
}

@Composable
fun Cover(
    url: String?,
    seed: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    contentDescription: String? = null,
    icon: ImageVector? = null,
) {
    Box(
        modifier
            .clip(shape)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        CoverArt(seed, Modifier.fillMaxSize())
        if (icon != null) {
            Icon(icon, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.fillMaxSize(0.42f))
        }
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

/** Обложка плейлиста: мозаика 2×2 из четырёх обложек (если своей обложки нет). */
@Composable
fun MosaicCover(
    url: String?,
    seed: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    if (!url.isNullOrBlank()) {
        Cover(url, seed, modifier, shape)
        return
    }
    Box(modifier.clip(shape)) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            for (row in 0..1) {
                androidx.compose.foundation.layout.Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (col in 0..1) {
                        Box(Modifier.weight(1f).fillMaxSize()) { CoverArt("$seed#${row * 2 + col}", Modifier.fillMaxSize()) }
                    }
                }
            }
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
    val fallback = remember(seed) { fallbackPalette(seed) }
    val palette by produceState(fallback, url, seed) {
        value = if (url.isNullOrBlank()) fallback else (loadPalette(url) ?: fallback)
    }
    val dominant by animateColorAsState(palette.dominant, tween(600), label = "dominant")
    val vibrant by animateColorAsState(palette.vibrant, tween(600), label = "vibrant")
    return CoverPalette(dominant, vibrant)
}

private suspend fun loadPalette(url: String): CoverPalette? = withContext(Dispatchers.IO) {
    runCatching {
        val context = coil3.PlatformContext.INSTANCE
        val request = ImageRequest.Builder(context).data(url).size(160).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@runCatching null
        val bmp = result.image.toBitmap()
        val pixels = IntArray(bmp.width * bmp.height)
        val img = org.jetbrains.skia.Image.makeFromBitmap(bmp)
        val bytes = org.jetbrains.skia.Bitmap().also { it.allocN32Pixels(bmp.width, bmp.height) }
        img.readPixels(bytes)
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) pixels[y * bmp.width + x] = bytes.getColor(x, y)
        val (dominant, vibrant) = com.volna.music.desktop.ui.coverColors(pixels)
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
