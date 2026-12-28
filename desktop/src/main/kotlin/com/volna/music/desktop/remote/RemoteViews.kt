package com.volna.music.desktop.remote

import com.volna.music.domain.PlayerState
import com.volna.music.domain.QueueSource
import com.volna.music.domain.WaveSettings
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Действует ли перемешивание: в волне порядок выбирает Lyra. Одно правило для `state.canShuffle` и команды `shuffle`. */
internal fun canShuffle(s: PlayerState): Boolean = s.source !is QueueSource.Wave

/** Треки, о которых клиент уже слышал: только по их id принимаются команды. */
internal class TrackBook {
    private val tracks = Lru<String, Track>(12_000)
    fun remember(t: Track) { tracks[t.videoId] = t }
    fun find(id: String, queue: List<Track>): Track? = queue.firstOrNull { it.videoId == id } ?: tracks[id]
}

/** Как трек, очередь и состояние выглядят в протоколе. Поля перечислены явно: ничего лишнего из моделей наружу не уходит. */
internal class RemoteViews(private val covers: RemoteCovers, val book: TrackBook) {
    fun track(t: Track, likes: Map<String, LikeStatus>, cover: String? = null): JsonObject {
        book.remember(t)
        return buildJsonObject {
            put("id", t.videoId)
            put("title", t.title.clip())
            put("artists", t.artistsText.clip())
            put("album", t.album?.title.orEmpty().clip())
            put("durationMs", t.durationMs ?: 0L)
            put("cover", covers.key(t.thumbnailUrl ?: cover, t.title))
            put("like", (likes[t.videoId] ?: t.likeStatus).name)
            put("explicit", t.isExplicit)
        }
    }

    /** Состояние без `positionMs`: по нему видно, изменилось ли что-то значимое. */
    fun state(
        s: PlayerState, volume: Float, canLike: Boolean, likes: Map<String, LikeStatus>, colors: RemoteColors?, wave: WaveSettings,
    ): JsonObject = buildJsonObject {
        put("event", "state")
        val current = s.current
        put("track", if (current == null) JsonNull else track(current, likes))
        put("playing", s.isPlaying)
        put("buffering", s.isBuffering)
        put("durationMs", if (current == null) 0L else s.durationMs)
        put("volume", Math.round(volume * 1000) / 1000.0)
        put("muted", volume <= 0f)
        put("repeat", s.repeat.name)
        put("shuffle", s.shuffle)
        put("canShuffle", canShuffle(s))
        put("canLike", canLike)
        putJsonObject("source") { put("kind", kind(s.source)) }
        putJsonObject("wave") {
            put("activity", wave.activity?.name)
            put("mood", wave.mood?.name)
            put("character", wave.character.name)
            put("language", wave.language?.name)
        }
        if (colors != null) putJsonObject("colors") { put("background", colors.background); put("accent", colors.accent) }
        put("error", s.error?.let { com.volna.music.desktop.log.LogRedactor.redact(it).clip() })
    }

    fun queue(s: PlayerState, likes: Map<String, LikeStatus>): JsonObject {
        val offset = queueOffset(s.queue.size, s.currentIndex)
        return buildJsonObject {
            put("event", "queue")
            put("index", s.currentIndex)
            put("offset", offset)
            put("total", s.queue.size)
            putJsonArray("items") { s.queue.subList(offset, minOf(s.queue.size, offset + QUEUE_WINDOW)).forEach { add(track(it, likes)) } }
        }
    }

    private fun kind(source: QueueSource?) = when (source) {
        is QueueSource.Wave -> "WAVE"
        is QueueSource.Album -> "ALBUM"
        is QueueSource.Playlist -> "PLAYLIST"
        QueueSource.Liked -> "LIKED"
        QueueSource.Search -> "SEARCH"
        else -> "OTHER"
    }

    companion object {
        const val QUEUE_WINDOW = 200
        fun queueOffset(size: Int, index: Int): Int = minOf(index - QUEUE_WINDOW / 2, size - QUEUE_WINDOW).coerceAtLeast(0)
    }
}
