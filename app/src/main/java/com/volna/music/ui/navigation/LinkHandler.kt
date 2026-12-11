package com.volna.music.ui.navigation

import android.content.Intent
import com.volna.music.data.innertube.YoutubeLink
import com.volna.music.data.innertube.YoutubeLinks
import com.volna.music.di.AppScope
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.QueueSource
import com.volna.music.ui.components.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ссылки YouTube из внешних Intent: ACTION_VIEW (youtube.com, youtu.be, music.youtube.com, shorts…)
 * и ACTION_SEND text/plain («Поделиться» из YouTube). Видео играет сразу, плейлист/артист/альбом открываются.
 */
@Singleton
class LinkHandler @Inject constructor(
    private val music: MusicRepository,
    private val player: PlayerController,
    private val coordinator: UiCoordinator,
    @AppScope private val scope: CoroutineScope,
) {
    /** Текст со ссылкой из Intent или null, если Intent не про ссылки. */
    fun extractText(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.dataString
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        else -> null
    }

    /** @return true, если Intent содержал ссылку (распознанную или нет) и она обработана. */
    fun handle(intent: Intent?): Boolean {
        val text = extractText(intent) ?: return false
        handleText(text)
        return true
    }

    fun handleText(text: String) {
        val link = findLink(text)
        if (link == null) {
            coordinator.message("Не удалось распознать ссылку YouTube")
            return
        }
        when (link) {
            is YoutubeLink.Video -> playVideo(link)
            is YoutubeLink.Playlist -> coordinator.navigate(Route.Playlist(link.playlistId))
            is YoutubeLink.Browse -> coordinator.navigate(routeForBrowse(link.browseId))
        }
    }

    private fun playVideo(link: YoutubeLink.Video) {
        coordinator.message("Открываю ссылку…")
        scope.launch {
            try {
                val queue = link.playlistId?.let { id ->
                    runCatching { music.playlist(id).tracks }.getOrNull()?.takeIf { list -> list.any { it.videoId == link.videoId } }
                }
                if (queue != null) {
                    player.playQueue(queue, queue.indexOfFirst { it.videoId == link.videoId }, QueueSource.Playlist(link.playlistId!!))
                } else {
                    val track = music.track(link.videoId)
                    player.playQueue(listOf(track), 0, QueueSource.Search)
                }
                link.startSeconds?.takeIf { it > 0 }?.let { player.seekTo(it * 1000L) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                coordinator.message("Не удалось открыть ссылку: ${e.userMessage()}")
            }
        }
    }

    companion object {
        /** Находит первую ссылку YouTube в тексте («Смотри: https://youtu.be/… — классная песня»). */
        fun findLink(text: String): YoutubeLink? {
            YoutubeLinks.parse(text)?.let { return it }
            return text.split(Regex("\\s+")).filter { it.contains("youtu", ignoreCase = true) }
                .firstNotNullOfOrNull { YoutubeLinks.parse(it.trim('(', ')', '<', '>', ',', '.', '"')) }
        }

        fun routeForBrowse(browseId: String): Route = when {
            browseId.startsWith("MPRE") || browseId.startsWith("OLAK") -> Route.Album(browseId)
            browseId.startsWith("VL") -> Route.Playlist(browseId.removePrefix("VL"))
            else -> Route.Artist(browseId)
        }
    }
}
