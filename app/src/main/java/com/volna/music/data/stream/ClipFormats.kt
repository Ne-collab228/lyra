package com.volna.music.data.stream

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Выбор видеодорожки клипа: только видео без звука, до 720p (у вертикальных ограничена короткая сторона). */
object ClipFormats {
    private const val MAX_SHORT_SIDE = 720
    private const val MIN_SHORT_SIDE = 360

    /** Широкоэкранное «360p» — это 640×266: по длинной стороне тоже годится. */
    private const val MIN_LONG_SIDE = 640

    private val PREFERRED = listOf(136, 298, 247, 302)

    /** 0 — H.264 (декодируется везде), 1 — VP9, 2 — AV1 (только если больше ничего нет); null — не берём (HDR и прочее). */
    private fun codecRank(mime: String): Int? {
        val m = mime.lowercase()
        return when {
            "vp9.2" in m || "vp09.02" in m -> null
            "avc1" in m -> 0
            "vp9" in m || "vp09" in m -> 1
            "av01" in m -> 2
            m.startsWith("video/mp4") -> 0
            m.startsWith("video/webm") -> 1
            else -> null
        }
    }

    /**
     * Самая лёгкая звуковая дорожка для сравнения с песней. Сначала Opus: у него точное начало, а AAC добавляет
     * в начале тишину кодера. null — звука нет.
     */
    fun pickSound(formats: List<PlayerFormat>): PlayerFormat? {
        val sound = formats.filter { it.isAudio && !it.muxed && it.isUsable }
        val usual = sound.filter { it.isDefaultTrack && !it.isDrc }.ifEmpty { sound.filter { it.isDefaultTrack } }.ifEmpty { sound }
        return usual.filter { "opus" in it.mimeType }.ifEmpty { usual }.minByOrNull { it.effectiveBitrate }
    }

    /** null — подходящей дорожки нет. */
    fun pick(formats: List<PlayerFormat>): PlayerFormat? {
        val fit = formats.filter { f ->
            val short = min(f.width, f.height)
            f.mimeType.startsWith("video/") && !f.muxed && f.isUsable && codecRank(f.mimeType) != null &&
                short in 1..MAX_SHORT_SIDE && (short >= MIN_SHORT_SIDE || max(f.width, f.height) >= MIN_LONG_SIDE)
        }
        val usual = fit.filter { codecRank(it.mimeType)!! < 2 }.ifEmpty { fit }
        val top = usual.maxOfOrNull { min(it.width, it.height) } ?: return null
        return usual.filter { min(it.width, it.height) == top }.minWithOrNull(
            compareBy<PlayerFormat> { codecRank(it.mimeType) }
                .thenBy { it.contentLength == null }
                .thenBy { PREFERRED.indexOf(it.itag).let { i -> if (i < 0) PREFERRED.size else i } }
                .thenBy { it.effectiveBitrate },
        )
    }

    /**
     * Статичная картинка вместо клипа (обложка, «official audio»). Замеры при 720p: обложки 720×720 — 47–220 кбит/с,
     * неподвижные 1280×720 — около 75 кбит/с, настоящие клипы — от 250 до 2500 кбит/с. Поэтому квадрат считаем
     * статичным ниже 350 кбит/с (квадратное видео с движением остаётся), прочее — ниже 150 кбит/с (AV1 — ниже 90).
     * Пороги масштабируются по числу точек. Битрейт неизвестен — считаем, что картинка движется.
     */
    fun isStatic(f: PlayerFormat, durationMs: Long?): Boolean {
        val bitrate = f.effectiveBitrate.takeIf { it > 0 }
            ?: f.contentLength?.let { len -> durationMs?.takeIf { it > 0 }?.let { (len * 8_000 / it).toInt() } }
            ?: return false
        val pixels = f.width.toLong() * f.height
        if (pixels <= 0) return false
        val square = abs(f.width - f.height) * 50 <= f.width
        val limit = when {
            square -> 350_000L * pixels / (720L * 720)
            codecRank(f.mimeType) == 2 -> 90_000L * pixels / (1280L * 720)
            else -> 150_000L * pixels / (1280L * 720)
        }
        return bitrate < limit
    }
}
