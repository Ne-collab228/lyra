package com.volna.music.data.stream

import com.volna.music.domain.model.AudioQuality
import kotlin.math.abs

/** AudioQuality → itag (таблица в docs/research/youtube.md, §7) с фолбэком. */
object QualityMapper {
    fun priority(q: AudioQuality): List<Int> = when (q) {
        AudioQuality.LOW -> listOf(249, 139, 250, 140)
        AudioQuality.NORMAL -> listOf(140, 251, 250)
        AudioQuality.HIGH -> listOf(251, 140, 774, 141)
        AudioQuality.MAX -> listOf(774, 141, 251, 140)
    }

    private fun targetBitrate(q: AudioQuality) = when (q) {
        AudioQuality.LOW -> 50_000
        AudioQuality.NORMAL -> 128_000
        AudioQuality.HIGH -> 160_000
        AudioQuality.MAX -> 256_000
    }

    /** Последний резерв — muxed itag 18 (аудио+низкое видео), если больше ничего нет. */
    const val MUXED_FALLBACK_ITAG = 18

    /**
     * Выбор формата: сначала по приоритетному списку itag (без drc, основная звуковая дорожка),
     * затем любой прямой аудио-формат с ближайшим к целевому битрейтом, затем muxed itag 18. null — ничего нет.
     */
    fun pick(formats: List<PlayerFormat>, q: AudioQuality): PlayerFormat? {
        val audio = formats.filter { it.isAudio && it.url != null && !it.muxed }
        val clean = audio.filter { !it.isDrc && it.isDefaultTrack }.ifEmpty { audio.filter { it.isDefaultTrack }.ifEmpty { audio } }
        for (itag in priority(q)) {
            clean.firstOrNull { it.itag == itag }?.let { return it }
        }
        val target = targetBitrate(q)
        clean.minByOrNull { abs(it.effectiveBitrate - target) }?.let { return it }
        return formats.firstOrNull { it.itag == MUXED_FALLBACK_ITAG && it.url != null }
            ?: formats.firstOrNull { it.muxed && it.url != null && it.mimeType.startsWith("video/mp4") }
    }
}
