package com.volna.music.player.source

import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.volna.music.domain.StreamUnavailableException

/**
 * Не повторять загрузку там, где это бессмысленно: нет сети/трек не скачан, поток недоступен, клиентские 4xx
 * (после нашего собственного обновления ссылки на 403/410 повтор ExoPlayer ничего не даст).
 * Так ошибка быстро доходит до PlayerController, и он переходит к следующему доступному треку.
 */
class VolnaLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val chain = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }
        if (chain.any { it is NoStreamException || it is StreamUnavailableException }) return C.TIME_UNSET
        val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        if (http != null && http.responseCode in 400..499 && http.responseCode != 408 && http.responseCode != 429) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
