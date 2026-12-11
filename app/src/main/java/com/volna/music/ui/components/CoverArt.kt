package com.volna.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.PI
import kotlin.math.absoluteValue
import kotlin.math.sin
import kotlin.random.Random

/** Палитра обложки: фон + три акцента. */
class ArtPalette(val bg: Color, val a: Color, val b: Color, val c: Color)

private val Palettes = listOf(
    ArtPalette(Color(0xFFF3E9D8), Color(0xFFFF5A3C), Color(0xFF2A3BE0), Color(0xFFF2B705)),
    ArtPalette(Color(0xFF0E2A3A), Color(0xFF2EE6C5), Color(0xFF4FB2F5), Color(0xFF8B7CFF)),
    ArtPalette(Color(0xFF2A0F2E), Color(0xFFFF3E96), Color(0xFFFF8A5C), Color(0xFF5B4BFF)),
    ArtPalette(Color(0xFF0F2A22), Color(0xFF3DDC97), Color(0xFFF2E6B1), Color(0xFF1F9C84)),
    ArtPalette(Color(0xFF0B0F24), Color(0xFF5B6CFF), Color(0xFFB9C3FF), Color(0xFF3B44A8)),
    ArtPalette(Color(0xFF241012), Color(0xFFFF6A3D), Color(0xFFFFC857), Color(0xFFB3262E)),
    ArtPalette(Color(0xFF1A1030), Color(0xFFB388FF), Color(0xFFFF9BD2), Color(0xFF5E35B1)),
    ArtPalette(Color(0xFF0D1B2A), Color(0xFF9AD1FF), Color(0xFFE0F2FF), Color(0xFF3A78C9)),
    ArtPalette(Color(0xFF1B1F0E), Color(0xFFD4FF3D), Color(0xFFFF9BC8), Color(0xFF2A3BFF)),
)

/** Перемешанный хэш строки: близкие названия дают разные палитры и стили. */
private fun mix(seed: String): Int {
    var h = seed.hashCode() * -1640531535
    h = h xor (h ushr 15)
    h *= 0x2c1b3c6d
    h = h xor (h ushr 12)
    return h.absoluteValue
}

internal fun artPalette(seed: String): ArtPalette = Palettes[mix(seed) % Palettes.size]

private const val STYLES = 6

/**
 * Сгенерированная обложка: градиенты и геометрические формы, детерминированно по [seed].
 * Показывается, пока нет (или не загрузилась) настоящая обложка.
 */
@Composable
fun CoverArt(seed: String, modifier: Modifier = Modifier) {
    val h = remember(seed) { mix(seed) }
    val p = remember(seed) { artPalette(seed) }
    val style = (h / Palettes.size) % STYLES
    val rnd = remember(seed) { Random(h) }
    val jx = remember(seed) { rnd.nextFloat() }
    val jy = remember(seed) { rnd.nextFloat() }
    Canvas(modifier) {
        when (style) {
            0 -> quarters(p)
            1 -> sunset(p, jx)
            2 -> rings(p, jx, jy)
            3 -> blocks(p, jx)
            4 -> orbs(p, jx, jy)
            else -> waves(p, jx)
        }
    }
}

private fun DrawScope.quarters(p: ArtPalette) {
    val w = size.width; val hh = size.height
    drawRect(p.bg)
    clipRect(0f, 0f, w / 2, hh / 2) { drawCircle(p.a, w / 2, Offset(0f, 0f)) }
    clipRect(w / 2, 0f, w, hh / 2) { drawCircle(p.b, w / 2, Offset(w / 2, hh / 2)) }
    clipRect(0f, hh / 2, w / 2, hh) {
        drawCircle(p.c, w / 4, Offset(w / 4, hh * 0.75f))
        drawCircle(p.bg, w / 10, Offset(w / 4, hh * 0.75f))
    }
    clipRect(w / 2, hh / 2, w, hh) { drawCircle(p.a, w / 2, Offset(w, hh)) }
}

private fun DrawScope.sunset(p: ArtPalette, j: Float) {
    val w = size.width; val hh = size.height
    drawRect(Brush.verticalGradient(listOf(p.bg, p.a.copy(alpha = 0.85f)), 0f, hh))
    val c = Offset(w * (0.38f + 0.24f * j), hh * 0.46f)
    drawCircle(Brush.radialGradient(listOf(p.c.copy(alpha = 0.5f), Color.Transparent), c, w * 0.55f), w * 0.55f, c)
    drawCircle(Brush.verticalGradient(listOf(p.c, p.b), c.y - w * 0.24f, c.y + w * 0.24f), w * 0.24f, c)
    for (i in 0 until 3) {
        val base = hh * (0.66f + 0.12f * i)
        val path = Path().apply {
            moveTo(0f, hh)
            lineTo(0f, base)
            var x = 0f
            while (x <= w + 4) {
                lineTo(x, base + sin(x / w * 2 * PI.toFloat() * (1.2f + i * 0.5f) + i * 1.7f + j * 4) * hh * 0.035f)
                x += 4f
            }
            lineTo(w, hh)
            close()
        }
        drawPath(path, listOf(p.bg, p.c, p.b)[i].copy(alpha = 0.9f - 0.1f * i))
    }
}

private fun DrawScope.rings(p: ArtPalette, jx: Float, jy: Float) {
    val w = size.width; val hh = size.height
    drawRect(Brush.linearGradient(listOf(p.bg, p.c.copy(alpha = 0.55f)), Offset.Zero, Offset(w, hh)))
    val c = Offset(w * (0.35f + 0.3f * jx), hh * (0.4f + 0.2f * jy))
    for (i in 6 downTo 1) {
        val r = w * 0.13f * i
        val col = if (i % 2 == 0) p.a else p.b
        drawCircle(col.copy(alpha = 0.18f + 0.1f * (7 - i) / 6f), r, c)
        drawCircle(col.copy(alpha = 0.75f), r, c, style = Stroke(w * 0.012f))
    }
    drawCircle(Brush.radialGradient(listOf(Color.White, p.a), c, w * 0.09f), w * 0.09f, c)
}

private fun DrawScope.blocks(p: ArtPalette, j: Float) {
    val w = size.width; val hh = size.height
    drawRect(p.bg)
    val tri = Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(0f, hh * (0.6f + 0.2f * j)); close() }
    drawPath(tri, p.a)
    val tri2 = Path().apply { moveTo(w, hh); lineTo(w, hh * 0.3f); lineTo(w * (0.3f + 0.2f * j), hh); close() }
    drawPath(tri2, p.b)
    drawCircle(p.c, w * 0.2f, Offset(w * 0.5f, hh * 0.52f))
    drawCircle(p.bg, w * 0.07f, Offset(w * 0.5f, hh * 0.52f))
    for (i in 0 until 4) drawRect(p.c.copy(alpha = 0.9f), Offset(w * 0.08f, hh * (0.74f + i * 0.055f)), Size(w * 0.32f, hh * 0.022f))
}

private fun DrawScope.orbs(p: ArtPalette, jx: Float, jy: Float) {
    val w = size.width; val hh = size.height
    drawRect(p.bg)
    fun orb(col: Color, cx: Float, cy: Float, r: Float, a: Float) {
        val c = Offset(w * cx, hh * cy)
        drawCircle(Brush.radialGradient(listOf(col.copy(alpha = a), Color.Transparent), c, w * r), w * r, c)
    }
    orb(p.a, 0.25f + 0.3f * jx, 0.3f + 0.2f * jy, 0.75f, 0.95f)
    orb(p.b, 0.75f - 0.25f * jx, 0.72f - 0.1f * jy, 0.7f, 0.8f)
    orb(p.c, 0.5f, 0.5f, 0.45f, 0.6f)
    val c = Offset(w * 0.5f, hh * 0.5f)
    drawCircle(Color.White.copy(alpha = 0.55f), w * 0.2f, c, style = Stroke(w * 0.006f))
    drawCircle(Color.White.copy(alpha = 0.25f), w * 0.3f, c, style = Stroke(w * 0.004f))
}

private fun DrawScope.waves(p: ArtPalette, j: Float) {
    val w = size.width; val hh = size.height
    drawRect(Brush.verticalGradient(listOf(p.c.copy(alpha = 0.7f), p.bg), 0f, hh))
    drawCircle(p.b.copy(alpha = 0.9f), w * 0.14f, Offset(w * (0.7f + 0.1f * j), hh * 0.24f))
    for (i in 0 until 5) {
        val base = hh * (0.38f + 0.13f * i)
        val path = Path().apply {
            moveTo(0f, hh); lineTo(0f, base)
            var x = 0f
            while (x <= w + 4) {
                lineTo(x, base + sin(x / w * 2 * PI.toFloat() * 1.6f + i * 1.3f + j * 5) * hh * 0.045f)
                x += 4f
            }
            lineTo(w, hh); close()
        }
        drawPath(path, Brush.verticalGradient(listOf(p.a.copy(alpha = 0.95f - i * 0.14f), p.bg), base - hh * 0.05f, hh))
    }
}
