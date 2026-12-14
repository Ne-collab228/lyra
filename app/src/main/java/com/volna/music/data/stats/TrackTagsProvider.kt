package com.volna.music.data.stats

import com.volna.music.wave.store.WaveStore
import javax.inject.Inject

/** Жанры и настроения трека, если они известны (приходят из волны). Только чтение. */
interface TrackTagsProvider {
    suspend fun tagsFor(videoId: String): List<String>
}

/** Берёт теги из базы волны: только `genre:` и `mood:` с заметным весом, самые сильные первыми. */
class WaveTrackTags @Inject constructor(private val store: WaveStore) : TrackTagsProvider {
    override suspend fun tagsFor(videoId: String): List<String> = try {
        val meta = store.loadMetas(listOf(videoId))[videoId]
        meta?.tags.orEmpty().entries
            .filter { (t, w) -> (t.startsWith("genre:") || t.startsWith("mood:")) && w >= MIN_WEIGHT }
            .sortedByDescending { it.value }
            .take(MAX_TAGS)
            .map { it.key }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    private companion object {
        const val MIN_WEIGHT = 0.3f
        const val MAX_TAGS = 4
    }
}
