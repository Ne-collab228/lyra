// TEMP: удалить при интеграции
package com.volna.music.ui.di

import com.volna.music.di.AppScope
import com.volna.music.domain.*
import com.volna.music.domain.model.*
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Демо-данные для проверки интерфейса без реальных модулей. */
object DemoData {
    val artists = listOf(
        ArtistSummary("a1", "Северный Берег", null, "1,2 млн слушателей"),
        ArtistSummary("a2", "Lumen Drift", null, "860 тыс. слушателей"),
        ArtistSummary("a3", "Мария Лето", null, "2,4 млн слушателей"),
        ArtistSummary("a4", "Tidal Hearts", null, "540 тыс. слушателей"),
        ArtistSummary("a5", "Полночный Экспресс", null, "310 тыс. слушателей"),
        ArtistSummary("a6", "Kora Vale", null, "1,9 млн слушателей"),
        ArtistSummary("a7", "Ольга Ветер", null, "720 тыс. слушателей"),
        ArtistSummary("a8", "Nova Reef", null, "95 тыс. слушателей"),
        ArtistSummary("a9", "Тихий Океан", null, "4,1 млн слушателей"),
        ArtistSummary("a10", "Glass Harbor", null, "280 тыс. слушателей"),
    )

    private val titles = listOf(
        "Приливы", "Голубая глубина", "Midnight Current", "Огни за окном", "Soft Landing", "Ветер с моря",
        "Neon Tide", "Длинная дорога", "Слёзы и свет", "Afterglow", "Тёплый шум", "Coral Dreams",
        "Рассвет в метро", "Paper Planes", "Колыбельная волны", "Echoes of You", "Горизонт", "Slow Motion Summer",
        "Звёздный прибой", "Last Train Home", "Бирюзовый", "Undertow", "Дыши глубже", "Moonlit Shore",
    )

    val albumTitles = listOf("Приливы и отливы", "Neon Tides", "Рассветы", "Glass Harbor EP", "Тёплый шум", "Slow Motion")

    val tracks: List<Track> = titles.mapIndexed { i, t ->
        val artist = artists[i % artists.size]
        Track(
            videoId = "vid$i",
            title = t,
            artists = listOf(ArtistRef(artist.id, artist.name)),
            album = AlbumRef("al${i % 6}", albumTitles[i % 6]),
            durationMs = (150_000L + (i * 17_000L) % 120_000L),
            isExplicit = i % 9 == 4,
            likeStatus = if (i % 4 == 0) LikeStatus.LIKE else LikeStatus.NONE,
        )
    }

    val albums = albumTitles.mapIndexed { i, t ->
        val a = artists[i % artists.size]
        AlbumSummary("al$i", t, listOf(ArtistRef(a.id, a.name)), "${2019 + i}", null, if (i == 3) "EP" else "Альбом")
    }

    val playlists = listOf(
        PlaylistSummary("pl1", "Вечер у моря", "Плейлист · 42 трека"),
        PlaylistSummary("pl2", "Для работы", "Плейлист · 60 треков"),
        PlaylistSummary("pl3", "Тихие утра", "Плейлист · 28 треков"),
        PlaylistSummary("pl4", "Дорога домой", "Плейлист · 35 треков"),
        PlaylistSummary("pl5", "Тренировка", "Плейлист · 50 треков"),
    )

    fun trackItems(from: Int, n: Int) = (0 until n).map { BrowseItem.TrackItem(tracks[(from + it) % tracks.size]) }

    val moods = listOf(
        "Поп", "Рок", "Хип-хоп", "Электроника", "Спокойное", "Бодрое", "Для сна", "Тренировка",
        "Джаз", "Инди", "Классика", "Грустное",
    ).map { MoodCategory(it, BrowseEndpoint("FEmusic_moods_$it", "p"), null, null) }
}

@Singleton
class DemoMusicRepository @Inject constructor() : MusicRepository {
    var latencyMs: Long = 250
    private val liked = DemoData.tracks.filter { it.likeStatus == LikeStatus.LIKE }.toMutableList()
    private suspend fun lag() = delay(latencyMs)

    override suspend fun home(continuation: String?): Page<Section> {
        lag()
        return Page(
            listOf(
                Section("Слушать снова", null, DemoData.trackItems(0, 8), BrowseEndpoint("FEmusic_history")),
                Section("Подборки для вас", "Собрали по вашему вкусу", DemoData.playlists.map { BrowseItem.PlaylistItem(it) }, BrowseEndpoint("FEmusic_mixes")),
                Section("Новые релизы", null, DemoData.albums.map { BrowseItem.AlbumItem(it) }, BrowseEndpoint("FEmusic_new_releases")),
                Section("Похожие исполнители", null, DemoData.artists.take(8).map { BrowseItem.ArtistItem(it) }),
                Section("Быстрый выбор", null, DemoData.trackItems(8, 8)),
            ),
        )
    }

    override suspend fun search(query: String, filter: SearchFilter, continuation: String?): SearchResults {
        lag()
        val q = query.trim().lowercase()
        val tracks = DemoData.tracks.filter { q.isEmpty() || it.title.lowercase().contains(q) || it.artistsText.lowercase().contains(q) }
        val artists = DemoData.artists.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        val albums = DemoData.albums.filter { q.isEmpty() || it.title.lowercase().contains(q) }
        val sections = buildList {
            if (filter == SearchFilter.ALL || filter == SearchFilter.SONGS) if (tracks.isNotEmpty()) add(Section("Треки", null, tracks.take(10).map { BrowseItem.TrackItem(it) }))
            if (filter == SearchFilter.ALL || filter == SearchFilter.ARTISTS) if (artists.isNotEmpty()) add(Section("Артисты", null, artists.map { BrowseItem.ArtistItem(it) }))
            if (filter == SearchFilter.ALL || filter == SearchFilter.ALBUMS) if (albums.isNotEmpty()) add(Section("Альбомы", null, albums.map { BrowseItem.AlbumItem(it) }))
        }
        return SearchResults(sections)
    }

    override suspend fun searchSuggestions(query: String): List<String> {
        delay(80)
        if (query.isBlank()) return emptyList()
        return (DemoData.artists.map { it.name } + DemoData.tracks.map { it.title })
            .filter { it.lowercase().contains(query.trim().lowercase()) }.take(6)
    }

    override suspend fun artist(id: String): Artist {
        lag()
        val a = DemoData.artists.firstOrNull { it.id == id } ?: DemoData.artists.first()
        return Artist(
            id = a.id, name = a.name, thumbnailUrl = null,
            description = "${a.name} — проект, в котором электронные текстуры встречаются с живым вокалом. Музыка для долгих вечеров, дороги и работы в наушниках.",
            subscribersText = a.subtitle,
            sections = listOf(
                Section("Популярное", null, DemoData.trackItems(0, 5)),
                Section("Альбомы", null, DemoData.albums.map { BrowseItem.AlbumItem(it) }, BrowseEndpoint("MPAD$id")),
                Section("Похожие исполнители", null, DemoData.artists.take(6).map { BrowseItem.ArtistItem(it) }),
            ),
            radioPlaylistId = "RDEM$id",
        )
    }

    override suspend fun album(id: String): Album {
        lag()
        val s = DemoData.albums.firstOrNull { it.id == id } ?: DemoData.albums.first()
        return Album(s.id, "OLAK$id", s.title, s.artists, s.year, null, s.type, DemoData.tracks.take(9))
    }

    override suspend fun playlist(id: String, continuation: String?): Playlist {
        lag()
        val s = DemoData.playlists.firstOrNull { it.id == id } ?: DemoData.playlists.first()
        return Playlist(s.id, s.title, "Волна", null, "12 треков", DemoData.tracks.drop(3).take(12), isEditable = id == "pl1")
    }

    override suspend fun browse(endpoint: BrowseEndpoint): List<Section> {
        lag()
        return listOf(
            Section("Плейлисты", null, DemoData.playlists.map { BrowseItem.PlaylistItem(it) }),
            Section("Треки", null, DemoData.trackItems(2, 10)),
        )
    }

    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> {
        lag(); return Page(DemoData.tracks.shuffled())
    }

    override suspend fun related(videoId: String): List<Section> {
        lag(); return listOf(Section("Похожее", null, DemoData.trackItems(5, 6)))
    }

    override suspend fun lyrics(videoId: String): Lyrics? {
        lag()
        val lines = listOf(
            "Выходим к воде, когда гаснет свет", "Город уходит тише и тише", "Волна подхватит, куда бы ни шёл",
            "Нам не нужно слов, чтобы слышать", "Пусть прилив уносит усталость", "Оставляя на берегу тепло",
            "Дыши глубже, мы почти у дома", "Слышишь, как море зовёт по имени", "Всё, что было, — лишь пена и свет",
            "Всё, что будет, — новая волна",
        )
        return Lyrics(
            lines.joinToString("\n"), "Демо",
            lines.mapIndexed { i, t -> LyricLine(i * 12_000L, t) },
        )
    }

    override suspend fun track(videoId: String): Track {
        lag()
        return DemoData.tracks.firstOrNull { it.videoId == videoId }
            ?: Track(videoId, "Видео YouTube ($videoId)", listOf(ArtistRef(null, "Канал YouTube")), durationMs = 215_000, isVideo = true)
    }

    override suspend fun moodsAndGenres(): List<MoodCategory> { lag(); return DemoData.moods }
    override suspend fun newReleases(): List<Section> {
        lag(); return listOf(Section("Новые альбомы и синглы", null, DemoData.albums.map { BrowseItem.AlbumItem(it) }, BrowseEndpoint("FEmusic_new_releases_albums")))
    }
    override suspend fun charts(): List<Section> {
        lag()
        return listOf(
            Section("Топ-чарт", "Что слушают сейчас", DemoData.trackItems(3, 10)),
            Section("Популярные артисты", null, DemoData.artists.map { BrowseItem.ArtistItem(it) }),
        )
    }

    override suspend fun likedSongs(continuation: String?): Page<Track> { lag(); return Page(liked.toList()) }
    override suspend fun history(): List<Section> {
        lag()
        return listOf(
            Section("Сегодня", null, DemoData.trackItems(0, 4)),
            Section("Вчера", null, DemoData.trackItems(6, 5)),
            Section("На этой неделе", null, DemoData.trackItems(12, 4)),
        )
    }
    override suspend fun libraryPlaylists(): List<PlaylistSummary> { lag(); return DemoData.playlists }
    override suspend fun libraryAlbums(): List<AlbumSummary> { lag(); return DemoData.albums }
    override suspend fun libraryArtists(): List<ArtistSummary> { lag(); return DemoData.artists.take(7) }
    override suspend fun rate(videoId: String, status: LikeStatus) {
        val t = DemoData.tracks.firstOrNull { it.videoId == videoId } ?: return
        liked.removeAll { it.videoId == videoId }
        if (status == LikeStatus.LIKE) liked.add(0, t.copy(likeStatus = LikeStatus.LIKE))
    }
    override suspend fun createPlaylist(title: String): String = "pl_new"
    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {}
    override suspend fun removeFromPlaylist(playlistId: String, track: Track) {}
}

@Singleton
class DemoAuthRepository @Inject constructor() : AuthRepository {
    private val _state = MutableStateFlow<AuthState>(
        AuthState.LoggedIn(Account("Алексей Морозов", "alexey@example.com", "@amorozov")),
    )
    override val state: StateFlow<AuthState> = _state.asStateFlow()
    override suspend fun completeLogin(cookies: String) {
        _state.value = AuthState.LoggedIn(Account("Алексей Морозов", "alexey@example.com", "@amorozov"))
    }
    override suspend fun logout() { _state.value = AuthState.Guest }
    override suspend fun availableAccounts(): List<Account> = listOf(
        Account("Алексей Морозов", "alexey@example.com", "@amorozov"),
        Account("Волна (бренд-аккаунт)", null, "@volna", pageId = "123"),
    )
    override suspend fun selectAccount(account: Account) { _state.value = AuthState.LoggedIn(account) }
    override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
    override suspend fun visitorData(): String = ""
}

@Singleton
class DemoNetworkMonitor @Inject constructor() : NetworkMonitor {
    override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
    override val isWifi: StateFlow<Boolean> = MutableStateFlow(true)
}

@Singleton
class DemoDownloadRepository @Inject constructor(@AppScope private val scope: CoroutineScope) : DownloadRepository {
    private val _downloads = MutableStateFlow(
        DemoData.tracks.take(4).map { DownloadItem(it, DownloadStatus.DONE, 1f, (it.durationMs ?: 200_000) / 60_000 * 1_200_000, AudioQuality.HIGH) },
    )
    override val downloads: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()
    override fun status(videoId: String): Flow<DownloadStatus?> = _downloads.map { l -> l.firstOrNull { it.track.videoId == videoId }?.status }
    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {
        val q = quality ?: AudioQuality.HIGH
        val fresh = tracks.filter { t -> _downloads.value.none { it.track.videoId == t.videoId } }
        _downloads.update { it + fresh.map { t -> DownloadItem(t, DownloadStatus.QUEUED, 0f, 0, q) } }
        scope.launch {
            for (t in fresh) {
                for (step in 1..10) {
                    delay(150)
                    _downloads.update { l ->
                        l.map { if (it.track.videoId == t.videoId) it.copy(status = if (step == 10) DownloadStatus.DONE else DownloadStatus.DOWNLOADING, progress = step / 10f, bytes = step * 200_000L) else it }
                    }
                }
            }
        }
    }
    override suspend fun remove(videoIds: List<String>) { _downloads.update { l -> l.filterNot { it.track.videoId in videoIds } } }
    override suspend fun usedBytes(): Long = _downloads.value.sumOf { it.bytes }
    override suspend fun localFile(videoId: String): File? = null
    override suspend fun downloadedTracks(): List<Track> = _downloads.value.filter { it.status == DownloadStatus.DONE }.map { it.track }
}

@Singleton
class DemoWaveEngine @Inject constructor(private val music: MusicRepository) : WaveEngine {
    private val _state = MutableStateFlow(WaveState())
    override val state: StateFlow<WaveState> = _state.asStateFlow()
    override suspend fun start(seed: WaveSeed, settings: WaveSettings): List<Track> {
        val tracks = DemoData.tracks.shuffled()
        _state.value = WaveState(active = true, seed = seed, settings = settings, upcoming = tracks.drop(2).take(6), played = emptyList())
        return tracks.take(2)
    }
    override suspend fun next(count: Int): List<Track> {
        val up = _state.value.upcoming
        _state.update { it.copy(upcoming = up.drop(count) + DemoData.tracks.random()) }
        return up.take(count)
    }
    override suspend fun shake() { _state.update { it.copy(upcoming = it.upcoming.shuffled()) } }
    override suspend fun updateSettings(settings: WaveSettings) { _state.update { it.copy(settings = settings) } }
    override fun stop() { _state.update { it.copy(active = false) } }
    override suspend fun setFavoriteArtists(artists: List<ArtistSummary>) {}
    override suspend fun importFromAccount() { delay(600) }
    override suspend fun resetProfile() {}
}

@Singleton
class DemoPlayerController @Inject constructor(
    @AppScope private val scope: CoroutineScope,
    private val wave: Provider<WaveEngine>,
) : PlayerController {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    init {
        scope.launch {
            while (true) {
                delay(500)
                val s = _state.value
                if (s.isPlaying && s.current != null) {
                    val pos = s.positionMs + 500
                    if (pos >= s.durationMs) next() else _state.value = s.copy(positionMs = pos, bufferedMs = (pos + 20_000).coerceAtMost(s.durationMs))
                }
            }
        }
    }

    override fun playQueue(tracks: List<Track>, startIndex: Int, source: QueueSource) {
        if (tracks.isEmpty()) return
        val i = startIndex.coerceIn(0, tracks.lastIndex)
        _state.value = PlayerState(
            current = tracks[i], isPlaying = true, durationMs = tracks[i].durationMs ?: 200_000,
            queue = tracks, currentIndex = i, source = source,
        )
    }

    override fun playWave(seed: WaveSeed, settings: WaveSettings?) {
        scope.launch {
            val w = wave.get()
            val tracks = w.start(seed, settings ?: w.state.value.settings)
            playQueue(tracks, 0, QueueSource.Wave(seed))
        }
    }

    override fun togglePlayPause() { _state.update { it.copy(isPlaying = !it.isPlaying) } }
    override fun next() {
        val s = _state.value
        val src = s.source
        if (src is QueueSource.Wave) {
            scope.launch {
                val more = wave.get().next(1)
                val q = s.queue + more
                val i = (s.currentIndex + 1).coerceAtMost(q.lastIndex)
                _state.value = s.copy(queue = q, currentIndex = i, current = q[i], positionMs = 0, durationMs = q[i].durationMs ?: 200_000)
            }
        } else if (s.currentIndex < s.queue.lastIndex) skipToIndex(s.currentIndex + 1) else _state.update { it.copy(isPlaying = false, positionMs = 0) }
    }
    override fun previous() {
        val s = _state.value
        if (s.positionMs > 3000 || s.currentIndex <= 0) seekTo(0) else skipToIndex(s.currentIndex - 1)
    }
    override fun seekTo(positionMs: Long) { _state.update { it.copy(positionMs = positionMs) } }
    override fun skipToIndex(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        val t = s.queue[index]
        _state.value = s.copy(current = t, currentIndex = index, positionMs = 0, durationMs = t.durationMs ?: 200_000, isPlaying = true)
    }
    override fun playNext(track: Track) {
        _state.update { s -> s.copy(queue = s.queue.toMutableList().also { it.add((s.currentIndex + 1).coerceAtMost(it.size), track) }) }
    }
    override fun addToQueue(tracks: List<Track>) { _state.update { it.copy(queue = it.queue + tracks) } }
    override fun removeFromQueue(index: Int) { _state.update { s -> s.copy(queue = s.queue.filterIndexed { i, _ -> i != index }) } }
    override fun moveInQueue(from: Int, to: Int) {
        _state.update { s -> s.copy(queue = s.queue.toMutableList().also { val t = it.removeAt(from); it.add(to, t) }) }
    }
    override fun setRepeat(mode: RepeatMode) { _state.update { it.copy(repeat = mode) } }
    override fun setShuffle(enabled: Boolean) { _state.update { it.copy(shuffle = enabled) } }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TempBindingsModule {
    @Binds abstract fun music(impl: DemoMusicRepository): MusicRepository
    @Binds abstract fun auth(impl: DemoAuthRepository): AuthRepository
    @Binds abstract fun network(impl: DemoNetworkMonitor): NetworkMonitor
    @Binds abstract fun downloads(impl: DemoDownloadRepository): DownloadRepository
    @Binds abstract fun wave(impl: DemoWaveEngine): WaveEngine
    @Binds abstract fun player(impl: DemoPlayerController): PlayerController
}
