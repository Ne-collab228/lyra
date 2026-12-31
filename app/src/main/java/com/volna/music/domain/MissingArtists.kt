package com.volna.music.domain

import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Трек без артиста (строка списка пришла без него): при запуске берём артиста из ответа `next` для этого трека.
 * Запрос один на трек; после неудачи спросим снова при следующем запуске.
 */
class MissingArtists(
    private val scope: CoroutineScope,
    private val lookup: suspend (videoId: String) -> Track,
    private val onFound: (videoId: String, artists: List<ArtistRef>) -> Unit,
) {
    private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val found = ConcurrentHashMap<String, List<ArtistRef>>()

    fun check(track: Track?) {
        if (track == null || track.artists.isNotEmpty()) return
        val id = track.videoId
        found[id]?.let { onFound(id, it); return }
        if (!asked.add(id)) return
        scope.launch {
            val artists = try {
                lookup(id).artists
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                asked.remove(id)
                return@launch
            }
            if (artists.isNotEmpty()) {
                found[id] = artists
                onFound(id, artists)
            }
        }
    }
}
