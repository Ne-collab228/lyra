package com.volna.music.data.innertube

import java.net.URI
import java.net.URLDecoder

/** Что удалось понять из ссылки/текста пользователя. */
sealed interface YoutubeLink {
    /** Видео/трек; [playlistId] — если ссылка с `list=`, [startSeconds] — `t=`/`start=`. */
    data class Video(val videoId: String, val playlistId: String? = null, val startSeconds: Int? = null) : YoutubeLink

    data class Playlist(val playlistId: String) : YoutubeLink

    /** Канал/артист (`UC…`) или альбом (`MPRE…`) — browseId для [com.volna.music.domain.MusicRepository.artist]/album. */
    data class Browse(val browseId: String) : YoutubeLink
}

/**
 * Разбор ссылок YouTube / YouTube Music: youtube.com/watch?v=, youtu.be/, music.youtube.com/watch,
 * /shorts/, /live/, /embed/, /v/, playlist?list=, /channel/UC…, /browse/…; а также «голый» 11-символьный id.
 */
object YoutubeLinks {
    private val idRe = Regex("^[A-Za-z0-9_-]{11}$")
    private val playlistRe = Regex("^(PL|OLAK5uy_|RD|LL|LM|UU|FL|VL|OL)[A-Za-z0-9_-]{2,}$")
    private val hosts = setOf("youtube.com", "youtu.be", "youtube-nocookie.com", "youtubekids.com")

    fun parse(input: String?): YoutubeLink? {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (idRe.matches(raw)) return YoutubeLink.Video(raw)
        val uri = toUri(raw) ?: return null
        val host = (uri.host ?: return null).lowercase().removePrefix("www.").removePrefix("m.").removePrefix("music.").removePrefix("gaming.")
        if (host !in hosts) return null
        val query = parseQuery(uri.rawQuery)
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val list = query["list"]?.takeIf { playlistRe.matches(it) || it.length > 10 }
        val start = (query["t"] ?: query["start"])?.let { parseStart(it) }

        if (host == "youtu.be") {
            val id = segments.firstOrNull()?.takeIf { idRe.matches(it) } ?: return list?.let { YoutubeLink.Playlist(it) }
            return YoutubeLink.Video(id, list, start)
        }
        val first = segments.firstOrNull()
        val second = segments.getOrNull(1)
        return when (first) {
            "watch" -> query["v"]?.takeIf { idRe.matches(it) }?.let { YoutubeLink.Video(it, list, start) }
                ?: list?.let { YoutubeLink.Playlist(it) }
            "shorts", "live", "embed", "v", "e" -> second?.takeIf { idRe.matches(it) }?.let { YoutubeLink.Video(it, list, start) }
            "playlist" -> list?.let { YoutubeLink.Playlist(it) }
            "channel" -> second?.takeIf { it.startsWith("UC") }?.let { YoutubeLink.Browse(it) }
            "browse" -> second?.let { YoutubeLink.Browse(it) }
            else -> query["v"]?.takeIf { idRe.matches(it) }?.let { YoutubeLink.Video(it, list, start) }
        }
    }

    /** Id видео из ссылки или «голого» id; null, если не распознано. */
    fun videoId(input: String?): String? = (parse(input) as? YoutubeLink.Video)?.videoId

    /** Для API, принимающих «ссылку или id»: id из ссылки либо сама строка без изменений. */
    fun videoIdOrSelf(input: String): String = videoId(input) ?: input.trim()

    private fun toUri(raw: String): URI? = try {
        val withScheme = if (raw.contains("://")) raw else "https://$raw"
        URI(withScheme.replace(" ", "%20"))
    } catch (_: Exception) {
        null
    }

    private fun parseQuery(q: String?): Map<String, String> {
        if (q.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in q.split('&')) {
            val i = pair.indexOf('=')
            if (i <= 0) continue
            val k = decode(pair.substring(0, i))
            out.putIfAbsent(k, decode(pair.substring(i + 1)))
        }
        return out
    }

    private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    /** `90`, `90s`, `1m30s`, `1h2m3s`. */
    private fun parseStart(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        val m = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?$""").matchEntire(s) ?: return null
        val (h, mi, sec) = m.destructured
        if (h.isEmpty() && mi.isEmpty() && sec.isEmpty()) return null
        return (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (sec.toIntOrNull() ?: 0)
    }
}
