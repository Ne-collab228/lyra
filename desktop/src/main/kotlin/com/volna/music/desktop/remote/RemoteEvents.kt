package com.volna.music.desktop.remote

import com.volna.music.domain.PlayerState
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.LikeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/** Пороги событий; в тестах уменьшаются. */
internal data class EventTiming(
    /** Не чаще: не более 10 событий в секунду. */
    val minGapMs: Long = 100,
    /** Во время игры состояние шлётся хотя бы так часто. */
    val heartbeatMs: Long = 5_000,
    /** Расхождение позиции с ходом времени больше этого — перемотка. */
    val seekJumpMs: Long = 1_500,
)

/**
 * События `state` и `queue`. Обычное движение позиции события не вызывает: мод сам ведёт время.
 * Пока клиентов нет, ничего не считается.
 */
internal class RemoteEvents(
    private val views: RemoteViews,
    private val covers: RemoteCovers,
    private val player: StateFlow<PlayerState>,
    private val volume: StateFlow<Float>,
    private val canLike: () -> Boolean,
    private val likes: StateFlow<Map<String, LikeStatus>>,
    private val wave: () -> WaveSettings,
    changes: List<Flow<*>>,
    private val scope: CoroutineScope,
    private val timing: EventTiming = EventTiming(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Any()
    private val links = HashSet<RemoteLink>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private var lastState: JsonObject? = null
    private var lastQueue: JsonObject? = null
    private var lastQueueKey: Any? = null
    private var lastPosition = 0L
    private var lastAt = 0L
    private var coloring: String? = null

    init {
        (listOf<Flow<*>>(player, volume, likes) + changes).forEach { flow -> scope.launch { flow.collect { wake.trySend(Unit) } } }
        scope.launch {
            while (true) {
                withTimeoutOrNull(minOf(500L, timing.heartbeatMs)) { wake.receive() }
                runCatching { publish() }
                delay(timing.minGapMs)
            }
        }
    }

    fun add(link: RemoteLink) {
        synchronized(lock) {
            publishLocked()
            links.add(link)
            lastState?.let { link.event(EventSlot.STATE, line(it, player.value.positionMs)) }
            lastQueue?.let { link.event(EventSlot.QUEUE, it.toString()) }
        }
    }

    fun remove(link: RemoteLink) { synchronized(lock) { links.remove(link) } }

    private fun publish() { synchronized(lock) { if (links.isNotEmpty()) publishLocked() } }

    private fun publishLocked() {
        val s = player.value
        val known = likes.value
        val state = views.state(s, volume.value, canLike(), known, colorsFor(s), wave())
        val at = now()
        val expected = lastPosition + if (s.isPlaying && !s.isBuffering) at - lastAt else 0L
        val changed = state != lastState
        val jumped = abs(s.positionMs - expected) > timing.seekJumpMs
        val heartbeat = s.isPlaying && at - lastAt >= timing.heartbeatMs
        if (changed || jumped || heartbeat) {
            lastState = state; lastPosition = s.positionMs; lastAt = at
            val text = line(state, s.positionMs)
            links.forEach { it.event(EventSlot.STATE, text) }
        }
        // список треков очереди неизменяемый и заменяется при каждом изменении: сравнение по ссылке дешевле построения JSON
        val key = QueueKey(s.queue, s.currentIndex, known)
        if (key != lastQueueKey) {
            lastQueueKey = key
            val queue = views.queue(s, known)
            if (queue != lastQueue) {
                lastQueue = queue
                val text = queue.toString()
                links.forEach { it.event(EventSlot.QUEUE, text) }
            }
        }
    }

    private class QueueKey(val queue: List<*>, val index: Int, val likes: Map<*, *>) {
        override fun equals(other: Any?) = other is QueueKey && queue === other.queue && index == other.index && likes === other.likes
        override fun hashCode() = index
    }

    private fun line(state: JsonObject, positionMs: Long) =
        JsonObject(state + ("positionMs" to JsonPrimitive(if (player.value.current == null) 0L else positionMs))).toString()

    private fun colorsFor(s: PlayerState): RemoteColors? {
        val t = s.current ?: return null
        covers.knownColors(t.thumbnailUrl, t.title)?.let { return it }
        val url = t.thumbnailUrl ?: return null
        if (coloring != url) {
            coloring = url
            scope.launch { covers.loadColors(url, t.title); wake.trySend(Unit) }
        }
        return covers.placeholderColors(t.title)
    }
}
