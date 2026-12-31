package com.volna.music.domain

import com.volna.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/*
 * Альбомы, где вместо песен стоят клипы, и настоящая длина трека. Без Compose.
 * У таких строк YouTube Music отдаёт videoId клипа, а длину песни.
 */

/** Поток разошёлся с метаданными сильнее этого — настоящая длина у потока. */
const val DURATION_SLACK_MS = 3_000L

/** Насколько могут расходиться строка альбома и песня из его плейлиста. */
private const val SONG_MATCH_MS = 2_000L

fun differentDuration(metadataMs: Long?, realMs: Long?): Boolean =
    metadataMs != null && metadataMs > 0 && realMs != null && realMs > 0 && abs(realMs - metadataMs) > DURATION_SLACK_MS

/** Треки, поток которых оказался другой длины, чем обещали метаданные: чужие тайминги к ним не подходят. */
object CorrectedDurations {
    private val promised = ConcurrentHashMap<String, Long>()

    /** Первое значение и есть обещанное: потом в треке уже настоящая длина. */
    fun note(videoId: String, metadataMs: Long) { promised.putIfAbsent(videoId, metadataMs) }
    fun metadataOf(videoId: String): Long? = promised[videoId]
}

/**
 * Клип, вместо которого играет песня. Только в памяти: поиск клипа для песни пробует его первым и не спрашивает
 * YouTube о том, что уже известно.
 */
object ReplacedClips {
    private val clips = ConcurrentHashMap<String, String>()
    fun note(songId: String, clipId: String) { clips[songId] = clipId }
    fun clipOf(songId: String): String? = clips[songId]
    fun clear() = clips.clear()
}

/** Что лежит на устройстве или стоит на скачивании. Заполняет загрузчик; там, где скачивания нет, пусто. */
object KeptDownloads {
    @Volatile var ids: () -> Set<String> = { emptySet() }
}

/** Клип скачан, а песня нет: строку не подменяем — иначе пропадёт отметка, офлайн и «Скачать» качал бы второй раз. */
fun keepsDownloadedClip(clipId: String, songId: String, downloaded: Set<String>): Boolean =
    clipId in downloaded && songId !in downloaded

private val spaces = Regex("[\\s\\u00A0]+")
private fun titleKey(s: String) = s.replace(spaces, " ").trim().lowercase(Locale.ROOT)

/** Строка-клип с данными песни: название, исполнители, альбом и обложка остаются от строки. */
fun Track.playingSong(song: Track): Track {
    if (isVideo && song.videoId != videoId) ReplacedClips.note(song.videoId, videoId)
    return copy(
        videoId = song.videoId, durationMs = song.durationMs, isVideo = false,
        isExplicit = song.isExplicit, likeStatus = song.likeStatus, setVideoId = null,
    )
}

/**
 * Вместо строк-клипов альбома — песни из его аудиоплейлиста [songs]. Пара нужна уверенная: то же место в порядке
 * (при пропусках в плейлисте — сдвиг не больше числа пропущенных), то же название и та же длина. Без пары строка
 * остаётся как была. Скачанный клип, песни которого на устройстве нет, тоже остаётся ([keepsDownloadedClip]).
 */
fun songsInsteadOfClips(rows: List<Track>, songs: List<Track>, downloaded: Set<String> = KeptDownloads.ids()): List<Track> {
    val shift = abs(rows.size - songs.size)
    var from = 0
    return rows.mapIndexed { i, row ->
        val duration = row.durationMs ?: return@mapIndexed row
        val title = titleKey(row.title)
        fun fits(j: Int): Boolean {
            val s = songs.getOrNull(j) ?: return false
            val ms = s.durationMs ?: return false
            return j >= from && !s.isVideo && abs(ms - duration) <= SONG_MATCH_MS && titleKey(s.title) == title
        }
        val j = (0..shift).asSequence().flatMap { sequenceOf(i - it, i + it) }.firstOrNull(::fits)
            ?: return@mapIndexed row
        from = j + 1
        val songId = songs[j].videoId
        if (row.isVideo && songId != row.videoId && !keepsDownloadedClip(row.videoId, songId, downloaded)) row.playingSong(songs[j]) else row
    }
}

/**
 * Песня вместо клипа для треков «Всех треков»: там выпусков много, поэтому плеер спрашивает перед самым
 * воспроизведением. Замена попадает и в уже показанный список артиста.
 */
@Singleton
class ClipSongs @Inject constructor(private val music: MusicRepository, private val catalogs: ArtistCatalogCache) {

    /** Стоит ли вообще спрашивать: клип из выпуска. */
    fun candidate(track: Track): Boolean = track.isVideo && track.album != null

    suspend fun songFor(track: Track): Track {
        if (!candidate(track)) return track
        val song = try {
            music.songFor(track)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return track
        }
        if (song.videoId != track.videoId) catalogs.replace(track, song)
        return song
    }
}
