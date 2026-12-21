package com.volna.music.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException

/** Чистая логика очереди контроллера (без Android/ExoPlayer) — чтобы проверять юнит-тестами. */
internal object QueueLogic {
    /**
     * Индекс трека [videoId] на момент выполнения отложенного действия: очередь могла сместиться
     * (dropUpcomingWave, trimWaveHistory, removeFromQueue), поэтому абсолютный индекс с момента нажатия ненадёжен.
     * При дублях берётся ближайший к прежнему [hint]. null — трека в очереди больше нет.
     */
    fun resolveIndex(ids: List<String>, videoId: String, hint: Int): Int? =
        ids.indices.filter { ids[it] == videoId }.minByOrNull { kotlin.math.abs(it - hint) }

    /** Индексы впереди текущего [current], где стоит [videoId] (для удаления из очереди волны). */
    fun upcomingIndices(ids: List<String>, current: Int, videoId: String): List<Int> =
        ids.indices.filter { it > current && ids[it] == videoId }

    /** Сбой декодера на Opus-потоке: повторить трек с AAC, а не пропускать. */
    fun isOpusDecoderFailure(errorCode: Int, rendererMime: String?, currentCodec: String?): Boolean {
        val decoderCode = errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
        return decoderCode && (rendererMime == MimeTypes.AUDIO_OPUS || currentCodec == "opus")
    }
}
