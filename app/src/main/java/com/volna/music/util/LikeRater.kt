package com.volna.music.util

import com.volna.music.di.AppScope
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Единый путь оценок (лайк/дизлайк/снятие) для UI и уведомления.
 *
 * - Запросы по одному videoId выполняются строго по очереди; если пока ждали поставили более новую оценку,
 *   устаревшая на сервер не уходит (уходит только последнее состояние) — ретраи не переставят LIKE и NONE.
 * - События `Liked/Disliked/Unliked` уходят в шину только после успеха сервера и по реальному переходу
 *   серверного состояния (волна и автоскачивание не расходятся с аккаунтом).
 * - При ошибке вызывается [rate]'s `onFailure` с последним подтверждённым состоянием (для отката UI).
 */
@Singleton
class LikeRater @Inject constructor(
    private val music: MusicRepository,
    private val bus: PlaybackEventBus,
    @AppScope private val scope: CoroutineScope,
    private val store: com.volna.music.data.likes.LikeStateStore? = null,
) {
    private class Entry(var confirmed: LikeStatus) {
        val mutex = Mutex()
        var version = 0
        var pending = 0
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    /** @param previous состояние до оптимистичного изменения (серверное, если для трека нет активной серии запросов). */
    fun rate(
        track: Track,
        status: LikeStatus,
        previous: LikeStatus,
        source: QueueSource?,
        onFailure: (rollbackTo: LikeStatus, error: Throwable) -> Unit = { _, _ -> },
    ) {
        val id = track.videoId
        store?.recordRated(id, status) // оптимистично; источник правды для UI/плеера/уведомления
        val at = System.currentTimeMillis()
        val entry: Entry
        val version: Int
        synchronized(lock) {
            entry = entries.getOrPut(id) { Entry(previous) }
            version = ++entry.version
            entry.pending++
        }
        scope.launch {
            try {
                entry.mutex.withLock {
                    if (synchronized(lock) { entry.version } != version) return@withLock // устарело — отправит более новый
                    val result = runCatchingCancellable { music.rate(id, status) }
                    val error = result.exceptionOrNull()
                    if (error == null) {
                        if (synchronized(lock) { entry.version } == version) store?.recordRated(id, status)
                        val old = synchronized(lock) { entry.confirmed.also { entry.confirmed = status } }
                        when {
                            status == LikeStatus.LIKE && old != LikeStatus.LIKE -> bus.emit(PlaybackEvent.Liked(track, source, at))
                            status == LikeStatus.DISLIKE && old != LikeStatus.DISLIKE -> bus.emit(PlaybackEvent.Disliked(track, source, at))
                            status == LikeStatus.NONE && old == LikeStatus.LIKE -> bus.emit(PlaybackEvent.Unliked(track, source, at))
                        }
                    } else {
                        val rollback = synchronized(lock) { if (entry.version == version) entry.confirmed else null }
                        if (rollback != null) {
                            store?.recordRated(id, rollback)
                            onFailure(rollback, error)
                        }
                    }
                }
            } finally {
                synchronized(lock) { if (--entry.pending == 0) entries.remove(id) }
            }
        }
    }
}
