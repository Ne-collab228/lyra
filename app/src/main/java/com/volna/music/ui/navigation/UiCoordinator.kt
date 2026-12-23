package com.volna.music.ui.navigation

import com.volna.music.di.AppScope
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlaybackEvent
import com.volna.music.domain.PlaybackEventBus
import com.volna.music.domain.PlayerController
import com.volna.music.domain.SettingsRepository
import com.volna.music.ui.components.userMessage
import com.volna.music.domain.model.AudioQuality
import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Сообщение для снэкбара; [onAction] — например, «Отменить». */
data class UiMessage(val text: String, val actionLabel: String? = null, val onAction: (() -> Unit)? = null)

/** Запрос выбора качества перед скачиванием. */
data class DownloadPrompt(val tracks: List<Track>, val title: String)

enum class CollectionTab(val title: String) {
    Playlists("Плейлисты"), Albums("Альбомы"), Artists("Артисты"), Downloads("Скачанное"), History("История")
}

/**
 * Общая для всего UI «шина»: меню трека, диалог качества скачивания, сообщения,
 * команды навигации и оптимистичные лайки. Singleton, живёт пока жив процесс.
 */
@Singleton
class UiCoordinator @Inject constructor(
    private val music: MusicRepository,
    private val downloads: DownloadRepository,
    private val settings: SettingsRepository,
    private val player: PlayerController,
    private val bus: PlaybackEventBus,
    @AppScope private val scope: CoroutineScope,
    private val likeStore: com.volna.music.data.likes.LikeStateStore = com.volna.music.data.likes.LikeStateStore.forTest(),
    private val likeRater: com.volna.music.util.LikeRater = com.volna.music.util.LikeRater(music, bus, scope, likeStore),
) {
    private val _menuTrack = MutableStateFlow<Track?>(null)
    val menuTrack: StateFlow<Track?> = _menuTrack.asStateFlow()

    private val _artistPicker = MutableStateFlow<List<com.volna.music.domain.model.ArtistRef>?>(null)
    /** Список артистов для шторки «Перейти к исполнителю» (null — закрыта). */
    val artistPicker: StateFlow<List<com.volna.music.domain.model.ArtistRef>?> = _artistPicker.asStateFlow()

    private val _addToPlaylist = MutableStateFlow<Track?>(null)
    val addToPlaylist: StateFlow<Track?> = _addToPlaylist.asStateFlow()

    private val _downloadPrompt = MutableStateFlow<DownloadPrompt?>(null)
    val downloadPrompt: StateFlow<DownloadPrompt?> = _downloadPrompt.asStateFlow()

    // Канал: сообщение, отправленное до первой композиции (ошибка ссылки при холодном старте), не теряется.
    private val _messages = kotlinx.coroutines.channels.Channel<UiMessage>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val messages: kotlinx.coroutines.flow.Flow<UiMessage> = _messages.receiveAsFlow()

    // Канал, а не SharedFlow: команда, отправленная до первой композиции (ссылка при холодном старте), не теряется.
    private val _navCommands = kotlinx.coroutines.channels.Channel<Route>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val navCommands: kotlinx.coroutines.flow.Flow<Route> = _navCommands.receiveAsFlow()

    private val _collectionRequest = MutableStateFlow<CollectionTab?>(null)
    val collectionRequest: StateFlow<CollectionTab?> = _collectionRequest.asStateFlow()

    /** true после первого запуска загрузки — повод попросить разрешение на уведомления. */
    private val _downloadStarted = MutableStateFlow(false)
    val downloadStarted: StateFlow<Boolean> = _downloadStarted.asStateFlow()

    /** Растёт после фоновой синхронизации с аккаунтом: экраны (главная, коллекция) перезагружают данные. */
    private val _syncTick = MutableStateFlow(0)
    val syncTick: StateFlow<Int> = _syncTick.asStateFlow()
    fun requestRefresh() { _syncTick.update { it + 1 } }

    /** Известные статусы лайков (единое хранилище [LikeStateStore]: синк с аккаунтом, парсинг, оценки). */
    val likes: StateFlow<Map<String, LikeStatus>> get() = likeStore.statuses

    /**
     * Синхронизация оценок с шиной: лайк из уведомления плеера (и любой другой источник) должен
     * отражаться в UI. Вызывается один раз при старте приложения; повторные вызовы игнорируются.
     */
    fun startSync() {
        if (synced) return
        synced = true
        scope.launch {
            bus.events.collect { e ->
                when (e) {
                    is PlaybackEvent.Liked -> likeStore.recordRated(e.track.videoId, LikeStatus.LIKE)
                    is PlaybackEvent.Unliked -> likeStore.recordRated(e.track.videoId, LikeStatus.NONE)
                    is PlaybackEvent.Disliked -> likeStore.recordRated(e.track.videoId, LikeStatus.DISLIKE)
                    else -> Unit
                }
            }
        }
    }
    private var synced = false

    /** После выхода из аккаунта оптимистичные оценки больше не актуальны. */
    fun resetLikes() { likeStore.clear() }

    fun message(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        _messages.trySend(UiMessage(text, actionLabel, onAction))
    }
    fun navigate(route: Route) { _navCommands.trySend(route) }

    fun showTrackMenu(track: Track) { _menuTrack.value = track }
    fun dismissTrackMenu() { _menuTrack.value = null }
    /** Один артист — сразу переход; несколько — шторка выбора; ни одного с id — ничего. */
    fun openArtists(artists: List<com.volna.music.domain.model.ArtistRef>) {
        val single = artists.singleOrNull()
        when {
            artists.none { it.id != null } -> Unit
            single != null -> navigate(Route.Artist(single.id!!))
            else -> _artistPicker.value = artists
        }
    }
    fun dismissArtistPicker() { _artistPicker.value = null }
    fun showAddToPlaylist(track: Track) { _addToPlaylist.value = track }
    fun dismissAddToPlaylist() { _addToPlaylist.value = null }

    fun requestCollection(tab: CollectionTab) { _collectionRequest.value = tab }
    fun consumeCollectionRequest() { _collectionRequest.value = null }

    fun effectiveLike(track: Track, overrides: Map<String, LikeStatus> = likeStore.statuses.value): LikeStatus =
        overrides[track.videoId] ?: track.likeStatus

    /** Скачать: если в настройках «Спрашивать каждый раз» — сначала диалог качества. */
    fun download(tracks: List<Track>, title: String = "") {
        if (tracks.isEmpty()) return
        if (settings.settings.value.downloadQuality == null) {
            _downloadPrompt.value = DownloadPrompt(tracks, title)
        } else {
            startDownload(tracks, null)
        }
    }

    fun confirmDownload(quality: AudioQuality) {
        val prompt = _downloadPrompt.value ?: return
        _downloadPrompt.value = null
        startDownload(prompt.tracks, quality)
    }

    fun dismissDownloadPrompt() { _downloadPrompt.value = null }

    private fun startDownload(tracks: List<Track>, quality: AudioQuality?) {
        _downloadStarted.value = true
        scope.launch {
            runCatching { downloads.download(tracks, quality) }
                .onSuccess {
                    message(if (tracks.size == 1) "«${tracks[0].title}» добавлен в загрузки" else "В загрузки добавлено: ${tracks.size}")
                }
                .onFailure { message("Не удалось начать скачивание: ${it.userMessage()}") }
        }
    }

    /**
     * Лайк/дизлайк: UI меняется сразу (оптимистично), события в шину (волна, автоскачивание) уходят
     * только после успешного ответа сервера ([LikeRater]); при ошибке UI откатывается к серверному состоянию.
     * Дизлайк текущего трека пропускает его немедленно и безвозвратно.
     */
    fun rate(track: Track, status: LikeStatus) {
        val previous = effectiveLike(track)
        if (previous == status) return
        val source = player.state.value.source
        if (status == LikeStatus.DISLIKE && player.state.value.current?.videoId == track.videoId) player.skipDisliked(track.videoId)
        likeRater.rate(track, status, previous, source) { rollbackTo, error ->
            if (error is com.volna.music.domain.NotLoggedInException) {
                message("Войдите в аккаунт, чтобы ставить оценки", "Войти") { navigate(Route.Login) }
            } else message("Не удалось сохранить оценку: ${error.userMessage()}")
        }
    }

    fun toggleLike(track: Track) {
        rate(track, if (effectiveLike(track) == LikeStatus.LIKE) LikeStatus.NONE else LikeStatus.LIKE)
    }
}
