package com.volna.music.domain

import com.volna.music.domain.model.Track
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/* «Моя волна». Владелец реализации: модуль wave. Спецификация: docs/research/wave.md. */

enum class WaveActivity { WAKE_UP, ROAD, WORK, WORKOUT, SLEEP }
enum class WaveCharacter { DEFAULT, FAVORITE, DISCOVER, POPULAR }
enum class WaveMood { ENERGETIC, HAPPY, CALM, SAD }
enum class WaveLanguage { RUSSIAN, FOREIGN, INSTRUMENTAL }

data class WaveSettings(
    val activity: WaveActivity? = null,
    val character: WaveCharacter = WaveCharacter.DEFAULT,
    val mood: WaveMood? = null,
    val language: WaveLanguage? = null,
)

/** С чего начинается волна. */
sealed interface WaveSeed {
    data object MyWave : WaveSeed
    data class ByTrack(val track: Track) : WaveSeed
    data class ByArtist(val artistId: String, val name: String) : WaveSeed
    data class ByAlbum(val albumId: String, val title: String) : WaveSeed
    data class ByPlaylist(val playlistId: String, val title: String) : WaveSeed
}

data class WaveState(
    val active: Boolean = false,
    val seed: WaveSeed = WaveSeed.MyWave,
    val settings: WaveSettings = WaveSettings(),
    /** Работает только на скачанных трекам (нет сети). */
    val offline: Boolean = false,
    /** Предстоящие треки (для экрана очереди). */
    val upcoming: List<Track> = emptyList(),
    /** Сыгранные в этой сессии (история волны). */
    val played: List<Track> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Pull-модель: плеер держит у себя не больше 2 следующих треков волны и сам дозапрашивает [next].
 * Всё остальное (перестройка очереди после реакций) — внутри движка.
 */
interface WaveEngine {
    val state: StateFlow<WaveState>
    /** Запуск/перезапуск волны. Возвращает первые треки (>=1). */
    suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track>
    /** Следующие треки; движок отдаёт их и убирает из upcoming. */
    suspend fun next(count: Int = 1): List<Track>
    /** «Встряхнуть»: сбросить направление сессии. */
    suspend fun shake()
    suspend fun updateSettings(settings: WaveSettings)
    fun stop()

    /** Холодный старт: артисты, выбранные на онбординге. */
    suspend fun setFavoriteArtists(artists: List<com.volna.music.domain.model.ArtistSummary>)
    /** Импорт лайков и истории YouTube Music после входа (можно вызывать повторно). */
    suspend fun importFromAccount()
    /** Вошли заново или сменили аккаунт: забыть отказы «нужен вход» прежней сессии и ограничение частоты импорта. */
    suspend fun onAccountChanged() {}
    /** Сбросить всю статистику волны. */
    suspend fun resetProfile()

    /**
     * Жёсткий фильтр волны: оставляет только треки, которые можно ставить (не дизлайкнуты — в приложении или в YouTube,
     * не забанены). Плеер проверяет им буфер питателя и восстановленную после перезапуска очередь волны.
     */
    suspend fun filterAllowed(tracks: List<Track>): List<Track> = tracks
}

// ───────────── События воспроизведения ─────────────

/** Откуда играет очередь. */
sealed interface QueueSource {
    data class Wave(val seed: WaveSeed) : QueueSource
    data class Album(val id: String) : QueueSource
    data class Playlist(val id: String) : QueueSource
    data object Liked : QueueSource
    data object Downloads : QueueSource
    data object Search : QueueSource
    data object Other : QueueSource
}

sealed interface PlaybackEvent {
    val track: Track
    val source: QueueSource?
    val timestampMs: Long

    data class Started(override val track: Track, override val source: QueueSource?, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    /** Дослушан до конца (или >= 90%). */
    data class Completed(override val track: Track, override val source: QueueSource?, val playedMs: Long, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    /** Пользователь переключил трек до конца. */
    data class Skipped(override val track: Track, override val source: QueueSource?, val positionMs: Long, val durationMs: Long, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    data class Liked(override val track: Track, override val source: QueueSource?, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    data class Unliked(override val track: Track, override val source: QueueSource?, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    data class Disliked(override val track: Track, override val source: QueueSource?, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
    data class AddedToPlaylist(override val track: Track, override val source: QueueSource?, override val timestampMs: Long = System.currentTimeMillis()) : PlaybackEvent
}

/** Шина событий. Плеер публикует Started/Completed/Skipped, UI — Liked/Disliked/…; волна подписана. */
interface PlaybackEventBus {
    val events: SharedFlow<PlaybackEvent>
    fun emit(event: PlaybackEvent)
}

// ───────────── Плеер (владелец: модуль player) ─────────────

enum class RepeatMode { OFF, ALL, ONE }

/** Техническая информация о текущем потоке (из формата ExoPlayer). Любое поле может быть неизвестно. */
data class StreamTech(
    /** Короткое имя кодека: «opus», «aac», «mp3»… */
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
)

enum class AudioOutputKind { SPEAKER, WIRED, BLUETOOTH, USB, OTHER }

/** Активное устройство вывода звука. */
data class AudioOutput(val name: String, val kind: AudioOutputKind = AudioOutputKind.SPEAKER)

data class PlayerState(
    val current: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val bufferedMs: Long = 0,
    val durationMs: Long = 0,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val source: QueueSource? = null,
    /** Играет ли из скачанного файла. */
    val isOffline: Boolean = false,
    val error: String? = null,
    /** Кодек, битрейт и частота текущего потока (null — пока неизвестно). */
    val streamTech: StreamTech? = null,
    /** Активное устройство вывода (наушники, динамик). */
    val audioOutput: AudioOutput? = null,
)

interface PlayerController {
    /** Обновляется не реже раза в 500 мс во время воспроизведения. */
    val state: StateFlow<PlayerState>
    fun playQueue(tracks: List<Track>, startIndex: Int = 0, source: QueueSource = QueueSource.Other)
    fun playWave(seed: WaveSeed = WaveSeed.MyWave, settings: WaveSettings? = null)
    fun togglePlayPause()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    /** Метка «прервалось» в диагностический журнал (с контекстом за последние секунды). */
    fun markDropout() {}
    fun skipToIndex(index: Int)
    fun playNext(track: Track)
    fun addToQueue(tracks: List<Track>)
    fun removeFromQueue(index: Int)
    fun moveInQueue(from: Int, to: Int)
    fun setRepeat(mode: RepeatMode)
    fun setShuffle(enabled: Boolean)

    /** Дизлайк текущего трека: сразу уйти к следующему (без события «пропуск» — оценка скажет волне всё). */
    fun skipDisliked(videoId: String) {}
}
