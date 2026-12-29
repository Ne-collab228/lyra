package com.volna.music.ui

import com.volna.music.data.settings.SearchHistoryStore
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File

class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val _s = MutableStateFlow(initial)
    override val settings: StateFlow<AppSettings> = _s.asStateFlow()
    override suspend fun update(transform: (AppSettings) -> AppSettings) { _s.update(transform) }
}

class FakePlayer : PlayerController {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    val calls = mutableListOf<String>()
    var lastWave: Pair<WaveSeed, WaveSettings?>? = null
    fun set(s: PlayerState) { _state.value = s }
    override fun playQueue(tracks: List<Track>, startIndex: Int, source: QueueSource) {
        calls += "playQueue:${tracks.size}:$startIndex"
        _state.value = PlayerState(current = tracks[startIndex], isPlaying = true, queue = tracks, currentIndex = startIndex, source = source)
    }
    override fun playWave(seed: WaveSeed, settings: WaveSettings?) {
        calls += "playWave"; lastWave = seed to settings
        _state.update { it.copy(source = QueueSource.Wave(seed), current = it.current ?: Track("w", "Wave"), isPlaying = true) }
    }
    override fun togglePlayPause() { calls += "toggle"; _state.update { it.copy(isPlaying = !it.isPlaying) } }
    override fun next() { calls += "next" }
    override fun previous() { calls += "previous" }
    override fun seekTo(positionMs: Long) { calls += "seek:$positionMs" }
    override fun skipToIndex(index: Int) { calls += "skip:$index" }
    override fun playNext(track: Track) { calls += "playNext" }
    override fun addToQueue(tracks: List<Track>) { calls += "addToQueue" }
    override fun removeFromQueue(index: Int) { calls += "remove:$index" }
    override fun moveInQueue(from: Int, to: Int) { calls += "move:$from:$to" }
    override fun setRepeat(mode: RepeatMode) { calls += "repeat:$mode" }
    override fun setShuffle(enabled: Boolean) { calls += "shuffle:$enabled" }
    override fun skipDisliked(videoId: String) { calls += "skipDisliked:$videoId" }
}

class FakeWave : WaveEngine {
    private val _state = MutableStateFlow(WaveState())
    override val state: StateFlow<WaveState> = _state.asStateFlow()
    val updated = mutableListOf<WaveSettings>()
    var favorites: List<ArtistSummary> = emptyList()
    var imported = 0
    var accountChanges = 0
    override suspend fun onAccountChanged() { accountChanges++ }
    var reset = 0
    var shaken = 0
    override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> = listOf(Track("w1", "W"))
    override suspend fun next(count: Int): List<Track> = emptyList()
    override suspend fun shake() { shaken++ }
    override suspend fun updateSettings(settings: WaveSettings) { updated += settings }
    override fun stop() {}
    override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) { favorites = artists }
    override suspend fun importFromAccount() { imported++ }
    override suspend fun resetProfile() { reset++ }
}

class FakeDownloads : DownloadRepository {
    private val _d = MutableStateFlow<List<DownloadItem>>(emptyList())
    override val downloads: StateFlow<List<DownloadItem>> = _d.asStateFlow()
    val requests = mutableListOf<Pair<List<Track>, AudioQuality?>>()
    fun set(items: List<DownloadItem>) { _d.value = items }
    override fun status(videoId: String): Flow<DownloadStatus?> = _d.map { l -> l.firstOrNull { it.track.videoId == videoId }?.status }
    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) { requests += tracks to quality }
    override suspend fun remove(videoIds: List<String>) {}
    override suspend fun usedBytes(): Long = 0
    override suspend fun localFile(videoId: String): File? = null
    override suspend fun downloadedTracks(): List<Track> = emptyList()
}

class FakeAuth(initial: AuthState = AuthState.Guest) : AuthRepository {
    private val _s = MutableStateFlow(initial)
    override val state: StateFlow<AuthState> = _s.asStateFlow()
    private val sessions = MutableStateFlow(if (initial is AuthState.LoggedIn) "s1" else null)
    override val sessionChanges: StateFlow<String?> = sessions.asStateFlow()
    private val expired = MutableStateFlow(false)
    override val sessionExpired: StateFlow<Boolean> = expired.asStateFlow()
    private val notice = MutableStateFlow(false)
    override val sessionExpiredNotice: StateFlow<Boolean> = notice.asStateFlow()
    /** Повторный вход в тот же аккаунт: [state] не меняется, меняется только сессия. */
    fun login(account: Account, key: String) { expired.value = false; notice.value = false; _s.value = AuthState.LoggedIn(account); sessions.value = key }
    fun expire(notify: Boolean = true) { expired.value = true; notice.value = notify; _s.value = AuthState.Guest; sessions.value = null }
    override suspend fun completeLogin(cookies: String) {}
    override suspend fun logout() { _s.value = AuthState.Guest; sessions.value = null }
    override suspend fun availableAccounts(): List<Account> = emptyList()
    override suspend fun selectAccount(account: Account) {}
    override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
    override suspend fun visitorData(): String = ""
}

class FakeHistory : SearchHistoryStore {
    private val q = MutableStateFlow<List<String>>(emptyList())
    override val queries: Flow<List<String>> = q
    override suspend fun add(query: String) { q.update { listOf(query) + it.filterNot { x -> x == query } } }
    override suspend fun remove(query: String) { q.update { it - query } }
    override suspend fun clear() { q.value = emptyList() }
}

class RecordingBus : PlaybackEventBus {
    val sent = mutableListOf<PlaybackEvent>()
    override val events = kotlinx.coroutines.flow.MutableSharedFlow<PlaybackEvent>()
    override fun emit(event: PlaybackEvent) { sent += event }
}
