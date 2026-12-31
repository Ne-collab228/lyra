package com.volna.music.domain

import com.volna.music.domain.model.Track
import java.text.Normalizer
import java.util.Locale

/*
 * Сравнение строк для поиска: регистр, «ё/е», знаки и лишние пробелы не важны. Без Compose и сети.
 */

private val apostrophes = Regex("['’`ʼ]")
private val notWord = Regex("[^\\p{L}\\p{N}]+")

fun searchNormalize(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace('ё', 'е')
        .replace(apostrophes, "").replace(notWord, " ").trim()

fun searchWords(s: String): List<String> = searchNormalize(s).split(' ').filter { it.isNotEmpty() }

/**
 * Поиск внутри списка треков артиста: по названию, альбому и приглашённым артистам (сам [ownArtist] не в счёт,
 * иначе по его имени нашлось бы всё). Слова запроса ищутся в любом порядке.
 */
class TrackFilter(private val tracks: List<Track>, ownArtist: String) {
    private val own = searchNormalize(ownArtist)
    private val texts by lazy {
        tracks.map { t ->
            val guests = t.artists.map { searchNormalize(it.name) }.filter { it != own }
            (listOf(searchNormalize(t.title), searchNormalize(t.album?.title.orEmpty())) + guests).joinToString("\n")
        }
    }

    /** Пустой запрос — весь список как есть; порядок сохраняется. */
    fun filter(query: String): List<Track> {
        val words = searchWords(query)
        if (words.isEmpty()) return tracks
        return tracks.filterIndexed { i, _ -> words.all { it in texts[i] } }
    }
}
