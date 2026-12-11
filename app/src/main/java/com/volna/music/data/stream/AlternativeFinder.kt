package com.volna.music.data.stream

import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.SearchFilter
import com.volna.music.domain.model.Track
import kotlin.math.abs

/** Поиск другого videoId того же трека (при региональной блокировке / возрастном ограничении оригинала). */
fun interface AlternativeFinder {
    suspend fun find(videoId: String): String?
}

object NoAlternativeFinder : AlternativeFinder {
    override suspend fun find(videoId: String): String? = null
}

object AlternativePicker {
    const val DURATION_TOLERANCE_MS = 3_000L

    private fun norm(s: String): String = s.lowercase()
        .replace(Regex("[(\\[].*?[)\\]]"), " ")
        .replace(Regex("(?i)\\b(official|video|audio|lyrics|remaster(ed)?|hd|4k)\\b"), " ")
        .replace(Regex("[^\\p{L}\\p{Nd}]+"), " ").trim()

    /**
     * Лучший кандидат: другой videoId, длительность ±3 с, похожее название. «Песня» (не видео) предпочтительнее;
     * затем совпадение артиста, затем близость длительности. null — подходящего нет.
     */
    fun pick(orig: Track, candidates: List<Track>): Track? {
        val t0 = norm(orig.title)
        val a0 = orig.artists.map { norm(it.name) }.filter { it.isNotEmpty() }
        return candidates
            .asSequence()
            .filter { it.videoId != orig.videoId }
            .filter { c -> val d1 = orig.durationMs; val d2 = c.durationMs; d1 == null || d2 == null || abs(d1 - d2) <= DURATION_TOLERANCE_MS }
            .filter { c -> val t = norm(c.title); t.isNotEmpty() && t0.isNotEmpty() && (t == t0 || t.contains(t0) || t0.contains(t)) }
            .sortedWith(
                compareBy<Track> { it.isVideo }
                    .thenBy { c -> val an = c.artists.map { norm(it.name) }; if (a0.isEmpty() || a0.any { a -> an.any { it.contains(a) || a.contains(it) } }) 0 else 1 }
                    .thenBy { c -> abs((orig.durationMs ?: 0) - (c.durationMs ?: orig.durationMs ?: 0)) },
            )
            .firstOrNull()
    }
}

/** Реализация через InnerTube-поиск YouTube Music: «артист название», фильтр «Песни» (для гостя он пуст → общий поиск). */
class MusicAlternativeFinder(private val music: () -> MusicRepository) : AlternativeFinder {
    override suspend fun find(videoId: String): String? {
        val repo = music()
        val orig = repo.track(videoId)
        val query = (orig.artistsText + " " + orig.title).trim()
        for (filter in listOf(SearchFilter.SONGS, SearchFilter.ALL)) {
            val tracks = repo.search(query, filter).sections.flatMap { it.items }.mapNotNull { (it as? BrowseItem.TrackItem)?.track }
            AlternativePicker.pick(orig, tracks)?.let { return it.videoId }
        }
        return null
    }
}
