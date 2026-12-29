package com.volna.music.domain

import com.volna.music.domain.model.Track

/** Участок соответствия времени: песня (аудио) ↔ клип. Вступление или вставка в клипе сдвигают время. */
data class ClipSegment(val trackStartMs: Long, val clipStartMs: Long, val durationMs: Long)

/** Видеодорожка клипа без звука для фона (до 720p). Только поток: на диск ничего не пишется. */
data class ClipStream(
    /** Трек, для которого искали клип. */
    val trackId: String,
    /** Видео на YouTube, из которого берётся картинка. */
    val clipVideoId: String,
    val url: String,
    val itag: Int,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val contentLength: Long?,
    val durationMs: Long?,
    val expiresAtMs: Long,
    val requestHeaders: Map<String, String> = emptyMap(),
    /** Пусто — время клипа совпадает со временем трека. */
    val segments: List<ClipSegment> = emptyList(),
    /** Время клипа приблизительное (длина не совпадает с песней): идёт с позиции трека, короткий — по кругу. */
    val loose: Boolean = false,
) {
    /** Время клипа для позиции трека; null — в этом месте показывать нечего (клип короче или вырезан). */
    fun clipPositionMs(trackPositionMs: Long): Long? {
        if (loose) {
            if (trackPositionMs < 0) return null
            val length = durationMs
            return if (length == null || length <= 0) trackPositionMs else trackPositionMs % length
        }
        val pos = if (segments.isEmpty()) trackPositionMs
        else segments.firstOrNull { trackPositionMs >= it.trackStartMs && trackPositionMs < it.trackStartMs + it.durationMs }
            ?.let { it.clipStartMs + (trackPositionMs - it.trackStartMs) } ?: return null
        return pos.takeIf { it >= 0 && (durationMs == null || it < durationMs) }
    }
}

/** Ищет клип трека и ссылку на его видеодорожку. */
interface ClipResolver {
    /** null — клипа нет (обычное дело, не ошибка). Сетевые ошибки бросаются. */
    suspend fun clip(track: Track): ClipStream?

    /** Ссылка перестала работать (403, истекла): следующий [clip] получит новую. */
    fun invalidate(trackId: String)
}

/** Клипов нет: заглушка для тестов и до подключения настоящего поиска. */
object NoClips : ClipResolver {
    override suspend fun clip(track: Track): ClipStream? = null
    override fun invalidate(trackId: String) = Unit
}
