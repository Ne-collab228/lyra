package com.volna.music.desktop.debug

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.NotLoggedInException
import com.volna.music.domain.model.*

/** Выдуманный каталог для режима `-Dlyra.demo` (имена и названия вымышлены, обложки рисует приложение). */
class DemoMusic(private val offline: Boolean = false, private val guest: () -> Boolean = { false }) : MusicRepository {
    /** Личное гостю недоступно, как в настоящем сервисе. */
    private fun account() { if (guest()) throw NotLoggedInException() }
    private fun net() { if (offline) throw java.io.IOException("Нет соединения с интернетом") }
    private val artistNames = listOf(
        "Северный ветер", "Glass Harbor", "Nova Kite", "Марина Ковалёва", "The Quiet Engines", "Лунные тропы", "Okta Rain", "Дмитрий Волк",
    )
    private val artists = artistNames.mapIndexed { i, n -> ArtistRef("DEMO_A$i", n) }
    private val albumTitles = listOf(
        "Последний поезд домой", "Тихая гавань", "Neon Orchard", "Бумажные города", "Slow Machines", "Прозрачные окна",
        "Afterglow Season", "Вечер на крыше", "Paper Moons", "Холодное лето", "Low Tide", "Новые координаты",
    )
    private val trackTitles = listOf(
        "Рассвет над рекой", "Glass Harbor", "Ночной автобус", "Midnight Orchard", "Тёплый свет", "Слова на ветру", "Paper Moon", "Ветер с запада",
        "Slow Motion", "Город спит", "Silver Line", "Возвращение", "Другой берег", "Echoes", "Летний дождь", "Last Train Home", "Огни вдалеке",
        "Blue Hour", "Тишина в эфире", "Compass", "Старая плёнка", "Daydream", "Маяк", "Under the Tide", "Дорога вдоль моря", "Northern Lights",
        "Бегущая по волнам", "Golden Hour", "Тонкий лёд", "Parallel", "Зимний сад", "Open Window", "Звёздная пыль", "Harbor Lights",
        "Миражи", "Stay a Little", "Южный крест", "Fading Colors", "Дождь по крышам", "Small Hours",
    )

    val albums: List<Album>
    val allTracks: List<Track>
    init {
        var n = 0
        val als = ArrayList<Album>()
        for (i in albumTitles.indices) {
            val artist = artists[i % artists.size]
            val count = 8 + (i % 3)
            val id = "DEMO_AL$i"
            val tr = (0 until count).map { k ->
                val title = trackTitles[(n++) % trackTitles.size]
                Track(
                    videoId = "demo%03d".format(n), title = title, artists = if ((n % 7) == 0) listOf(artist, artists[(i + 3) % artists.size]) else listOf(artist),
                    album = AlbumRef(id, albumTitles[i]), durationMs = 150_000L + ((n * 37) % 120) * 1000L, isExplicit = n % 11 == 0,
                )
            }
            als += Album(id, "OLAK_DEMO$i", albumTitles[i], listOf(artist), (2016 + i).toString(), null, if (count < 9) "EP" else "Альбом", tr)
        }
        albums = als
        allTracks = als.flatMap { it.tracks }
    }

    private fun tracksOf(a: ArtistRef) = allTracks.filter { t -> t.artists.any { it.id == a.id } }
    private fun albumSummary(a: Album) = AlbumSummary(a.id, a.title, a.artists, a.year, null, a.type)
    private fun trackItems(l: List<Track>) = l.map { BrowseItem.TrackItem(it) }

    private val playlists = listOf(
        PlaylistSummary("DEMO_PL0", "Для работы", "Плейлист · 32 трека"),
        PlaylistSummary("DEMO_PL1", "Вечер на балконе", "Плейлист · 24 трека"),
        PlaylistSummary("DEMO_PL2", "Дорога", "Плейлист · 40 треков"),
        PlaylistSummary("DEMO_PL3", "Тихая гавань", "Плейлист · 18 треков"),
        PlaylistSummary("DEMO_PL4", "Новое на этой неделе", "Плейлист · 28 треков"),
        PlaylistSummary("DEMO_PL5", "Спокойное утро", "Плейлист · 21 трек"),
    )

    private fun artistSummaries() = artists.map { ArtistSummary(it.id!!, it.name, null, "${(2 + it.name.length) * 37} тыс. слушателей") }

    override suspend fun home(continuation: String?): Page<Section> = Page(
        listOf<Section>().also { net() } + listOf(
            Section("Слушать снова", null, trackItems(allTracks.shuffled(java.util.Random(1)).take(16))),
            Section("Новые релизы", "Альбомы и синглы", albums.map { BrowseItem.AlbumItem(albumSummary(it)) }),
            Section("Подборки для вас", null, playlists.map { BrowseItem.PlaylistItem(it) }),
            Section("Популярные исполнители", null, artistSummaries().map { BrowseItem.ArtistItem(it) }),
            Section("Чарты", "Что слушают сейчас", trackItems(allTracks.shuffled(java.util.Random(2)).take(20))),
            Section("Тихие вечера", null, trackItems(allTracks.shuffled(java.util.Random(3)).take(14))),
        ),
    )

    override suspend fun search(query: String, filter: SearchFilter, continuation: String?): SearchResults {
        net()
        if (query.trim() == "ошибка") throw java.io.IOException("Сервер не ответил")
        if (query.trim() == "пусто") return SearchResults(emptyList())
        val q = query.trim().lowercase()
        val hits = allTracks.filter { q.isEmpty() || it.title.lowercase().contains(q) || it.artistsText.lowercase().contains(q) }.ifEmpty { allTracks.take(12) }
        val artistHits = artists.filter { q.isNotEmpty() && it.name.lowercase().contains(q) }.ifEmpty { listOf(artists[0], artists[1]) }
        val secs = when (filter) {
            SearchFilter.SONGS, SearchFilter.VIDEOS -> listOf(Section("Песни", null, trackItems(hits.take(30))))
            SearchFilter.ALBUMS -> listOf(Section("Альбомы", null, albums.map { BrowseItem.AlbumItem(albumSummary(it)) }))
            SearchFilter.ARTISTS -> listOf(Section("Исполнители", null, artistSummaries().map { BrowseItem.ArtistItem(it) }))
            SearchFilter.PLAYLISTS -> listOf(Section("Плейлисты", null, playlists.map { BrowseItem.PlaylistItem(it) }))
            SearchFilter.ALL -> listOf(
                Section("Лучший результат", null, listOf(BrowseItem.TrackItem(hits.first())) + trackItems(hits.drop(1).take(3))),
                Section("Песни", null, trackItems(hits.drop(4).take(8))),
                Section("Исполнители", null, artistHits.map { a -> BrowseItem.ArtistItem(ArtistSummary(a.id!!, a.name, null, "128 тыс. слушателей")) }),
                Section("Альбомы", null, albums.take(5).map { BrowseItem.AlbumItem(albumSummary(it)) }),
                Section("Плейлисты", null, playlists.take(4).map { BrowseItem.PlaylistItem(it) }),
            )
        }
        return SearchResults(secs)
    }

    override suspend fun searchSuggestions(query: String): List<String> = listOf("$query", "$query live", "$query remix").filter { it.isNotBlank() }

    override suspend fun artist(id: String): Artist {
        val a = artists.firstOrNull { it.id == id } ?: artists[0]
        val own = albums.filter { al -> al.artists.any { it.id == a.id } }
        val tracks = tracksOf(a)
        return Artist(
            id = a.id!!, name = a.name, thumbnailUrl = null,
            description = "Вымышленный исполнитель для проверки интерфейса. Мягкая электроника, гитары и тёплые синтезаторы; записывается в маленькой студии у моря.",
            subscribersText = "${(2 + a.name.length) * 37} тыс. подписчиков",
            sections = listOf(
                Section("Популярные треки", null, trackItems(tracks.take(8))),
                Section("Альбомы", null, own.map { BrowseItem.AlbumItem(albumSummary(it)) }),
                Section("Синглы", null, albums.takeLast(4).map { BrowseItem.AlbumItem(albumSummary(it)) }),
                Section("Похожие исполнители", null, artistSummaries().filter { it.id != id }.map { BrowseItem.ArtistItem(it) }),
            ),
            radioPlaylistId = "RDEM_${a.id}",
        )
    }

    override suspend fun album(id: String): Album = albums.firstOrNull { it.id == id } ?: albums[0]

    override suspend fun playlist(id: String, continuation: String?): Playlist {
        val i = playlists.indexOfFirst { it.id == id }.coerceAtLeast(0)
        val tr = allTracks.shuffled(java.util.Random(10L + i)).take(18 + i * 4)
        return Playlist(id, playlists[i].title, "Алексей Тестов", null, "${tr.size} треков · ${tr.size * 3} мин", tr)
    }

    override suspend fun browse(endpoint: BrowseEndpoint): List<Section> = listOf(Section("Подборка", null, trackItems(allTracks.take(24))))
    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> {
        val start = allTracks.indexOfFirst { it.videoId == videoId }.coerceAtLeast(0)
        return Page((allTracks + allTracks).drop(start + 1).take(25))
    }
    override suspend fun related(videoId: String): List<Section> = listOf(Section("Похожее", null, trackItems(allTracks.shuffled(java.util.Random(5)).take(10))))

    override fun lyrics(track: Track): Flow<Lyrics?> {
        val lines = listOf(
            "Город засыпает, гаснут окна одно за одним", "Я иду по набережной, свет от фонарей такой тёплый",
            "Ты говорила, что вернёшься до рассвета", "Но рассвет пришёл, а ты осталась где-то там",
            "Тише, тише, ветер, не буди тишину", "Пусть она играет с нами в последнюю игру",
            "Мы были как две стрелки на одном циферблате", "Но каждый шёл по кругу и не видел другого",
            "Припев: давай начнём с чистого листа", "Давай напишем небо новыми словами",
            "Всё, что было ночью, останется во сне", "А утро будет добрым, и ты это знаешь",
            "Волны возвращаются, как возвращаюсь я", "С тёплым светом в окнах и песней про тебя",
            "Дорога вдоль моря ведёт меня домой", "И каждый шаг по песку — это шаг к тебе",
        )
        val synced = lines.mapIndexed { i, t -> LyricLine(8_000L + i * 9_000L, t) }
        return flowOf(Lyrics(lines.joinToString("\n"), "Вымышленный текст для проверки", synced))
    }

    override suspend fun track(videoId: String): Track = allTracks.firstOrNull { it.videoId == videoId } ?: allTracks[0]
    override suspend fun moodsAndGenres(): List<MoodCategory> =
        listOf("Спокойное", "Заряд", "Фокус", "Дорога", "Вечеринка", "Грусть", "Романтика", "Сон").mapIndexed { i, t ->
            MoodCategory(t, BrowseEndpoint("DEMO_M$i"), listOf(0xFF2E7D6B, 0xFFB5483C, 0xFF3F5BA9, 0xFF8E5BA6)[i % 4])
        }
    override suspend fun newReleases(): List<Section> = home().items.take(2)
    override suspend fun charts(): List<Section> = home().items.takeLast(2)

    private val liked get() = allTracks.filterIndexed { i, _ -> i % 4 == 0 }.map { it.copy(likeStatus = LikeStatus.LIKE) }
    override suspend fun likedSongs(continuation: String?): Page<Track> { account(); return Page(liked) }
    override suspend fun history(): List<Section> = listOf(Section("Недавно", null, trackItems(allTracks.shuffled(java.util.Random(8)).take(12))))
    override suspend fun libraryPlaylists(): List<PlaylistSummary> = playlists
    override suspend fun libraryAlbums(): List<AlbumSummary> = albums.take(8).map(::albumSummary)
    override suspend fun libraryArtists(): List<ArtistSummary> = artistSummaries()
    override suspend fun rate(videoId: String, status: LikeStatus) = account()
    override suspend fun likeStatusOf(videoId: String): LikeStatus? = if (liked.any { it.videoId == videoId }) LikeStatus.LIKE else LikeStatus.NONE
    override suspend fun createPlaylist(title: String): String = "DEMO_PL_NEW"
    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {}
    override suspend fun removeFromPlaylist(playlistId: String, track: Track) {}
    override suspend fun subscribeArtist(artistId: String, subscribe: Boolean) {}
    override suspend fun rateAlbumOrPlaylist(playlistId: String, status: LikeStatus) {}
}
