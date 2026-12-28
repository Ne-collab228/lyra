package com.volna.music.desktop.remote

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.volna.music.desktop.ui.coverColors
import com.volna.music.ui.components.CoverPalette
import com.volna.music.ui.components.artPalette
import com.volna.music.ui.components.aura
import com.volna.music.ui.components.fallbackPalette
import com.volna.music.ui.components.toBackgroundTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO

/** Картинка в пикселях ARGB. */
internal class Pixels(val width: Int, val height: Int, val argb: IntArray)

/** Тот же загрузчик и кэш Coil, что у интерфейса. */
internal suspend fun loadFromImageCache(url: String, size: Int): Pixels? = withContext(Dispatchers.IO) {
    val context = coil3.PlatformContext.INSTANCE
    val request = ImageRequest.Builder(context).data(url).size(size).build()
    val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@withContext null
    val bitmap = result.image.toBitmap()
    val argb = IntArray(bitmap.width * bitmap.height)
    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) argb[y * bitmap.width + x] = bitmap.getColor(x, y)
    Pixels(bitmap.width, bitmap.height, argb)
}

internal data class RemoteColors(val background: String, val accent: String)

/**
 * Обложки и их цвета. Клиент знает только ключи, выданные здесь же: адресов он не видит и своих подставить не может.
 * Там, где у трека нет картинки, Lyra рисует свою по строке-зерну — мод получает такую же по цветам.
 */
internal class RemoteCovers(private val load: suspend (String, Int) -> Pixels?) {
    private class Source(val url: String?, val seed: String)

    private val sources = Lru<String, Source>(12_000)
    private val colors = Lru<String, RemoteColors>(500)
    private val png = LinkedHashMap<String, String>(32, 0.75f, true)
    private var pngChars = 0

    fun key(url: String?, seed: String): String {
        val real = url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val digest = MessageDigest.getInstance("SHA-256").digest((real ?: "seed:$seed").toByteArray())
        val key = digest.take(12).joinToString("") { "%02x".format(it) }
        sources[key] = Source(real, seed)
        return key
    }

    /** PNG в base64, квадрат [size]; null — ключ не выдавался. */
    suspend fun png(key: String, size: Int): String? {
        val source = sources[key] ?: return null
        val cacheKey = "$key/$size"
        synchronized(png) { png[cacheKey] }?.let { return it }
        val image = if (source.url == null) generated(source.seed, size) else {
            val pixels = load(source.url, size) ?: throw RemoteError("failed", "Не удалось загрузить обложку")
            square(pixels, size)
        }
        val text = encode(image)
        synchronized(png) {
            png.put(cacheKey, text)?.let { pngChars -= it.length }
            pngChars += text.length
            val eldest = png.entries.iterator()
            while (pngChars > PNG_CACHE_CHARS && png.size > 1) { pngChars -= eldest.next().value.length; eldest.remove() }
        }
        return text
    }

    /** Цвета, если их можно назвать сразу (посчитаны раньше или картинки нет). */
    fun knownColors(url: String?, seed: String): RemoteColors? =
        if (url.isNullOrBlank()) colorsOf(fallbackPalette(seed)) else colors[url]

    fun placeholderColors(seed: String): RemoteColors = colorsOf(fallbackPalette(seed))

    /** Посчитать цвета обложки так же, как это делает интерфейс (`rememberCoverPalette`). */
    suspend fun loadColors(url: String, seed: String): RemoteColors {
        colors[url]?.let { return it }
        val pixels = try { load(url, 160) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        // не загрузилась — не запоминаем: в следующий раз попробуем снова
        if (pixels == null) return placeholderColors(seed)
        val (dominant, vibrant) = coverColors(pixels.argb)
        val result = colorsOf(CoverPalette(Color(dominant), Color(vibrant)))
        colors[url] = result
        return result
    }

    private fun colorsOf(p: CoverPalette) = RemoteColors(p.dominant.toBackgroundTone(0.13f, 0.5f).hex(), p.vibrant.aura(0.58f, 0.85f).hex())

    private fun Color.hex() = "#%06X".format(toArgb() and 0xFFFFFF)

    private fun generated(seed: String, size: Int): BufferedImage {
        val p = artPalette(seed)
        fun Color.awt() = java.awt.Color(toArgb(), false)
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, p.bg.awt(), size.toFloat(), size.toFloat(), p.a.awt())
        g.fillRect(0, 0, size, size)
        val h = seed.hashCode() and 0x7fffffff
        g.color = p.b.awt()
        g.fillOval(size / 8 + h % (size / 3), size / 8 + (h / 7) % (size / 3), size / 2, size / 2)
        g.color = p.c.awt()
        g.fillRect(0, size - size / 5 - (h / 11) % (size / 8), size, size / 12)
        g.dispose()
        return image
    }

    /** Середина картинки квадратом. */
    private fun square(p: Pixels, size: Int): BufferedImage {
        val source = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, p.width, p.height, p.argb, 0, p.width)
        val side = minOf(p.width, p.height)
        val x = (p.width - side) / 2
        val y = (p.height - side) / 2
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(source, 0, 0, size, size, x, y, x + side, y + side, null)
        g.dispose()
        return out
    }

    /** Строка ответа не длиннее 1 МиБ: шумная крупная картинка огрубляется по цвету, пока не поместится. */
    private fun encode(image: BufferedImage): String {
        for (dropBits in 0..6) {
            if (dropBits > 0) {
                val mask = (0xFF shl dropBits and 0xFF)
                val rgb = mask shl 16 or (mask shl 8) or mask
                for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, image.getRGB(x, y) and rgb)
            }
            val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
            val text = Base64.getEncoder().encodeToString(bytes)
            if (text.length < MAX_SERVER_LINE - 1024) return text
        }
        throw RemoteError("failed", "Обложка слишком большая")
    }

    private companion object { const val PNG_CACHE_CHARS = 8 * 1024 * 1024 }
}

/** Ограниченный потокобезопасный LRU. */
internal class Lru<K, V>(private val max: Int) {
    private val map = object : LinkedHashMap<K, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > max
    }
    @Synchronized operator fun get(key: K): V? = map[key]
    @Synchronized operator fun set(key: K, value: V) { map[key] = value }
}
