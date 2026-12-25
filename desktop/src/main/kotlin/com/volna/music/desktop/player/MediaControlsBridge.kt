package com.volna.music.desktop.player

import com.volna.music.desktop.platform.MediaCommand
import com.volna.music.desktop.platform.MediaControls
import com.volna.music.desktop.platform.NowPlaying
import com.volna.music.domain.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Связка плеера с системной панелью мультимедиа и медиа-клавишами (desktop-platform):
 * команды панели идут в контроллер, состояние плеера — на панель.
 *
 * Обновление панели только при значимых изменениях (трек, play/pause, возможность next/prev, перемотка) и раз в
 * [refreshMs] для позиции: панель сама интерполирует ход времени, частые обновления ей не нужны.
 */
class MediaControlsBridge(
    private val controls: MediaControls,
    private val player: DesktopPlayerController,
    parent: CoroutineScope? = null,
    private val refreshMs: Long = 10_000L,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ArrayList<Job>()

    private var lastKey: Any? = null
    private var lastPos = 0L
    private var lastAt = 0L

    init {
        jobs += scope.launch {
            controls.commands.collect { c ->
                when (c) {
                    MediaCommand.PLAY -> player.play()
                    MediaCommand.PAUSE -> player.pause()
                    MediaCommand.TOGGLE -> player.togglePlayPause()
                    MediaCommand.NEXT -> player.next()
                    MediaCommand.PREVIOUS -> player.previous()
                    MediaCommand.STOP -> player.pause()
                }
            }
        }
        jobs += scope.launch { player.state.collect { push(it) } }
    }

    private fun push(s: PlayerState) {
        val t = s.current
        if (t == null) {
            if (lastKey != null) { lastKey = null; controls.update(null) }
            return
        }
        val key = listOf(t.videoId, s.isPlaying, s.currentIndex < s.queue.lastIndex || s.source is com.volna.music.domain.QueueSource.Wave, s.currentIndex > 0 || s.repeat != com.volna.music.domain.RepeatMode.OFF, s.durationMs)
        val tNow = now()
        val expected = lastPos + if (s.isPlaying) tNow - lastAt else 0
        val jumped = abs(s.positionMs - expected) > 2_000
        if (key == lastKey && !jumped && tNow - lastAt < refreshMs) return
        lastKey = key; lastPos = s.positionMs; lastAt = tNow
        controls.update(
            NowPlaying(
                title = t.title, artist = t.artists.joinToString(", ") { it.name }, album = t.album?.title, coverUrl = t.thumbnailUrl,
                isPlaying = s.isPlaying, positionMs = s.positionMs, durationMs = s.durationMs.takeIf { it > 0 },
                canNext = key[2] as Boolean, canPrevious = true,
            ),
        )
    }

    override fun close() { scope.cancel() }
}
