package com.volna.music.data.innertube.parse

import com.volna.music.domain.model.LikeStatus

/**
 * Куда парсеры сообщают реально встреченные лайк-статусы (не дефолты). Подключается репозиторием;
 * без подключения (тесты парсеров) ничего не делает.
 */
internal object LikeSink {
    @Volatile var target: ((videoId: String, status: LikeStatus) -> Unit)? = null

    fun report(videoId: String, status: LikeStatus) {
        try { target?.invoke(videoId, status) } catch (_: Exception) { /* парсинг не должен падать */ }
    }
}
