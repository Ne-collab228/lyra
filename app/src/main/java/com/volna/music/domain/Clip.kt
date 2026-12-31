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
    /**
     * [segments] найдены сравнением звука и покрывают всю песню: участок действует с его начала до начала следующего,
     * а место, выпавшее за края клипа (в нём нет начала или конца песни), берётся по кругу — картинка не пропадает.
     */
    val audioSync: Boolean = false,
    /** До ответа [ClipResolver.align] клип не показывать: по звуку может оказаться, что нужен другой или никакой. */
    val needsCheck: Boolean = false,
) {
    /** Время клипа для позиции трека; null — в этом месте показывать нечего (клип короче или вырезан). */
    fun clipPositionMs(trackPositionMs: Long): Long? {
        if (audioSync && segments.isNotEmpty()) {
            if (trackPositionMs < 0) return null
            val s = segments.lastOrNull { trackPositionMs >= it.trackStartMs } ?: segments.first()
            val pos = s.clipStartMs + (trackPositionMs - s.trackStartMs)
            val length = durationMs
            return if (length == null || length <= 0) pos.coerceAtLeast(0) else pos.mod(length)
        }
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

/** Итог сверки неточного клипа по звуку. */
sealed interface ClipCheck {
    /**
     * Показывать [stream]: с картой времени по звуку или без неё ([note] — почему, для журнала). Для клипа с
     * [ClipStream.needsCheck] это может быть и другое видео.
     */
    data class Show(val stream: ClipStream, val note: String? = null) : ClipCheck

    /** Не показывать. */
    data class Hide(val reason: String) : ClipCheck
}

/** Ищет клип трека и ссылку на его видеодорожку. */
interface ClipResolver {
    /** null — клипа нет (обычное дело, не ошибка). Сетевые ошибки бросаются. */
    suspend fun clip(track: Track): ClipStream?

    /**
     * Сверяет неточный ([ClipStream.loose]) клип с песней по звуку. Долгий (качает звук и сравнивает), результат
     * запоминается до конца работы. Ошибок не бросает.
     */
    suspend fun align(track: Track, stream: ClipStream): ClipCheck = ClipCheck.Show(stream)

    /** Ссылка перестала работать (403, истекла): следующий [clip] получит новую. */
    fun invalidate(trackId: String)
}

/** Клипов нет: заглушка для тестов и до подключения настоящего поиска. */
object NoClips : ClipResolver {
    override suspend fun clip(track: Track): ClipStream? = null
    override fun invalidate(trackId: String) = Unit
}
