package com.volna.music.data.stats

import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Track

/** Состояние прослушивания, которое [com.volna.music.player.PlaybackTracker] отдаёт на запись. */
data class ListenSnapshot(
    val id: String,
    val track: Track,
    val source: QueueSource?,
    val startedAt: Long,
    val playedMs: Long,
    val durationMs: Long,
    val offline: Boolean,
)

/** Приёмник прослушиваний. Вызовы не блокируют вызывающего (запись идёт в фоне, по порядку). */
interface ListenSink {
    /** Промежуточная запись, пока трек играет (страховка от убитого процесса). */
    fun checkpoint(s: ListenSnapshot)
    /** Финальная запись: трек перестал быть текущим. */
    fun finish(s: ListenSnapshot, outcome: ListenOutcome)
}
