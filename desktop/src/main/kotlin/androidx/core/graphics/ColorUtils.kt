// ПОДМЕНА androidx.core.graphics.ColorUtils: только то, что используют общие файлы (HSL <-> ARGB, смешивание), алгоритм как в AOSP.
package androidx.core.graphics

object ColorUtils {
    @JvmStatic
    fun colorToHSL(color: Int, outHsl: FloatArray) {
        val r = (color shr 16 and 0xFF) / 255f
        val g = (color shr 8 and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        var h: Float
        val s: Float
        val l = (max + min) / 2f
        if (max == min) { h = 0f; s = 0f } else {
            h = when (max) { r -> ((g - b) / d) % 6f; g -> (b - r) / d + 2f; else -> (r - g) / d + 4f }
            s = d / (1f - kotlin.math.abs(2f * l - 1f))
        }
        h = (h * 60f) % 360f
        if (h < 0) h += 360f
        outHsl[0] = h.coerceIn(0f, 360f); outHsl[1] = s.coerceIn(0f, 1f); outHsl[2] = l.coerceIn(0f, 1f)
    }

    @JvmStatic
    fun HSLToColor(hsl: FloatArray): Int {
        val h = hsl[0]; val s = hsl[1]; val l = hsl[2]
        val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
        val m = l - 0.5f * c
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val (r, g, b) = when ((h.toInt() / 60) % 6) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        fun ch(v: Float) = ((v + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    @JvmStatic
    fun blendARGB(color1: Int, color2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        fun mix(shift: Int) = ((color1 ushr shift and 0xFF) * inv + (color2 ushr shift and 0xFF) * ratio).toInt()
        return (mix(24) shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
