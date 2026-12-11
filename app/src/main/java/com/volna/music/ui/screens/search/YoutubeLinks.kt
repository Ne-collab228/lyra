package com.volna.music.ui.screens.search

import java.net.URI

/** Разобранная ссылка YouTube / YouTube Music. */
sealed interface YoutubeLink {
    data class Video(val videoId: String, val listId: String? = null) : YoutubeLink
    data class Playlist(val listId: String) : YoutubeLink
    data class Channel(val channelId: String) : YoutubeLink
}

object YoutubeLinks {
    private val idRe = Regex("^[A-Za-z0-9_-]{11}$")
    private val hosts = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtu.be",
        "youtube-nocookie.com", "www.youtube-nocookie.com",
    )

    /** Возвращает null, если текст — не ссылка YouTube. */
    fun parse(input: String): YoutubeLink? {
        var text = input.trim()
        if (text.isEmpty() || text.contains(' ')) return null
        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            if (hosts.none { text.startsWith("$it/") }) return null
            text = "https://$text"
        }
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in hosts) return null
        val path = uri.path.orEmpty()
        val query = uri.rawQuery.orEmpty().split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
        }.toMap()
        val list = query["list"]?.takeIf { it.isNotBlank() }

        if (host.endsWith("youtu.be")) {
            val id = path.trim('/').substringBefore('/')
            return if (idRe.matches(id)) YoutubeLink.Video(id, list) else null
        }
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        val first = segments.firstOrNull()
        return when {
            first == "watch" -> query["v"]?.takeIf { idRe.matches(it) }?.let { YoutubeLink.Video(it, list) }
                ?: list?.let { YoutubeLink.Playlist(it) }
            first == "shorts" || first == "embed" || first == "live" || first == "v" ->
                segments.getOrNull(1)?.takeIf { idRe.matches(it) }?.let { YoutubeLink.Video(it) }
            first == "playlist" -> list?.let { YoutubeLink.Playlist(it) }
            first == "channel" -> segments.getOrNull(1)?.takeIf { it.startsWith("UC") }?.let { YoutubeLink.Channel(it) }
            else -> null
        }
    }
}
