package com.volna.music.desktop.data

import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.LastKnownLibrary
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.PlaylistSummary
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Репозиторий, запоминающий в [LibraryCache] то, что показывается при запуске: главную, список плейлистов и первую
 * страницу «Мне нравится» вошедшего аккаунта. Всё остальное идёт в [net] без изменений.
 */
class CachingMusicRepository(
    private val net: MusicRepository,
    private val auth: AuthRepository,
    private val cache: LibraryCache,
) : MusicRepository by net, LastKnownLibrary {

    override suspend fun home(continuation: String?): Page<Section> {
        if (continuation != null) return net.home(continuation)
        return remember({ net.home(null) }) { owner, page, epoch ->
            if (page.items.isNotEmpty()) cache.saveHome(owner, page.items, epoch)
        }
    }

    override suspend fun libraryPlaylists(): List<PlaylistSummary> =
        remember({ net.libraryPlaylists() }) { owner, list, epoch -> cache.savePlaylists(owner, list, epoch) }

    override suspend fun likedSongs(continuation: String?): Page<Track> {
        if (continuation != null) return net.likedSongs(continuation)
        return remember({ net.likedSongs(null) }) { owner, page, epoch -> cache.saveLiked(owner, page.items, epoch) }
    }

    override suspend fun rate(videoId: String, status: LikeStatus) {
        net.rate(videoId, status)
        if (status != LikeStatus.LIKE) owner()?.let { withContext(Dispatchers.IO) { cache.removeLiked(it, videoId) } }
    }

    override suspend fun lastHome(): List<Section>? = last { cache.home(it) }
    override suspend fun lastPlaylists(): List<PlaylistSummary>? = last { cache.playlists(it) }
    override suspend fun lastLiked(): List<Track>? = last { cache.liked(it) }

    private suspend fun <T> last(read: (String) -> T?): T? {
        auth.awaitRestored()
        val owner = owner() ?: return null
        val value = withContext(Dispatchers.IO) { read(owner) }
        // пока читали, могли выйти или сменить аккаунт
        return value?.takeIf { owner == owner() }
    }

    /** Запрос в сеть; результат сохраняется, только если за это время не вышли и не сменили аккаунт. */
    private suspend fun <T> remember(fetch: suspend () -> T, save: (String, T, Int) -> Unit): T {
        val epoch = cache.epoch
        val owner = owner()
        val session = auth.sessionKey
        val result = fetch()
        if (owner != null && owner == owner() && session == auth.sessionKey) {
            withContext(Dispatchers.IO) { save(owner, result, epoch) }
        }
        return result
    }

    private fun owner(): String? = (auth.state.value as? AuthState.LoggedIn)?.account?.let(::ownerOf)

    companion object {
        /** Кому принадлежит кэш: отпечаток, а не сами имя и адрес. */
        fun ownerOf(a: Account): String =
            MessageDigest.getInstance("SHA-256")
                .digest(listOf(a.pageId, a.email, a.handle, a.name).joinToString("\u0000") { it.orEmpty() }.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
