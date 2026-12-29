package com.volna.music.wave

import com.volna.music.domain.*
import com.volna.music.domain.model.*
import com.volna.music.wave.store.InMemoryWaveStore
import com.volna.music.wave.store.WaveStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File
import java.io.IOException
import kotlin.math.sqrt
import kotlin.random.Random

private fun gauss(r: Random): Double = sqrt(-2.0 * kotlin.math.ln(1.0 - r.nextDouble())) * kotlin.math.cos(2 * Math.PI * r.nextDouble())
private fun normalize(v: DoubleArray): DoubleArray { val n = sqrt(v.sumOf { it * it }); return DoubleArray(v.size) { v[it] / n } }
fun cosLatent(a: DoubleArray, b: DoubleArray): Double { var d = 0.0; for (i in a.indices) d += a[i] * b[i]; return d }

/**
 * (Параметры [perGenre]/[tracksPerArtist]: по умолчанию 5 артистов на жанр и 7–8 треков; «реалистичный» каталог симуляции — 10 и 20–22.)
 * Каталог ~300 треков / 40 артистов со скрытыми свойствами (жанр, язык, настроение, «без слов») и латентными векторами вкуса
 * ([DIM] измерений): жанр = центр кластера, артист = центр + шум, трек = артист + шум. Радио/related фейка строятся
 * по латентной близости, предпочтения синтетического пользователя — в том же пространстве. Движок латентных векторов не видит.
 */
class Catalog(seed: Long = 7, val perGenre: Int = 5, val tracksPerArtist: Int = 0) {
    class CArtist(val id: String, val name: String, val genre: String, val ru: Boolean, val mood: String, val instrumental: Boolean, val vec: DoubleArray = DoubleArray(0))
    class CTrack(val track: Track, val artist: CArtist, val pop: Double, val albumIdx: Int, val vec: DoubleArray = DoubleArray(0))
    val genreCenter = HashMap<String, DoubleArray>()

    val genres = listOf("rock", "pop", "hiphop", "electronic", "jazz", "classical", "metal", "folk")
    val artists: List<CArtist>
    val tracks: List<CTrack>
    val byId: Map<String, CTrack>
    val artistById: Map<String, CArtist>

    init {
        val r = Random(seed)
        val adj = listOf("Neon", "Glass", "Velvet", "Iron", "Paper", "Silver", "Hollow", "Violet", "Gray", "Cobalt", "Pale", "Quiet", "Amber", "Crimson", "Wild", "Lunar")
        val noun = listOf("Harbor", "Orchard", "Static", "Meridian", "Satellites", "Lantern", "Pines", "Cathedral", "Drift", "Harvest", "Engines", "Garden", "Courier", "Basin", "Parade", "Wake")
        val cadj = listOf("Звёздный", "Тихий", "Северный", "Мятный", "Полночный", "Осенний", "Лунный", "Железный", "Алый", "Дикий", "Лесной", "Морской")
        val cnoun = listOf("Пёс", "Ветер", "Дым", "Город", "Экспресс", "Костёр", "Рассвет", "Сад", "Маяк", "Туман", "Оркестр", "Караван")
        val moodByGenre = mapOf(
            "rock" to listOf("energetic", "happy"), "pop" to listOf("happy", "happy"), "hiphop" to listOf("energetic", "sad"),
            "electronic" to listOf("energetic", "calm"), "jazz" to listOf("calm", "calm"), "classical" to listOf("calm", "sad"),
            "metal" to listOf("energetic", "sad"), "folk" to listOf("sad", "calm"),
        )
        val arts = ArrayList<CArtist>()
        val lr = Random(seed * 17 + 3)
        fun noise(scale: Double) = DoubleArray(DIM) { gauss(lr) * scale / sqrt(DIM.toDouble()) }
        for (g in genres) genreCenter[g] = normalize(DoubleArray(DIM) { gauss(lr) })
        var li = 0; var ci = 0
        for ((gi, g) in genres.withIndex()) for (k in 0 until perGenre) {
            // ~40% русскоязычных в рок/поп/хип-хоп/фолк и по одному в остальных (кроме классики)
            val ruArtist = if (g in listOf("rock", "pop", "hiphop", "folk")) k % 5 < 2 else g != "classical" && g != "jazz" && k % 5 == 0
            val name = if (ruArtist) "${cadj[ci % cadj.size]} ${cnoun[(ci / cadj.size + ci) % cnoun.size]}".also { ci++ }
            else "${adj[li % adj.size]} ${noun[(li / adj.size + li) % noun.size]}".also { li++ }
            val c = genreCenter.getValue(g)
            val nz = noise(0.45); val av = normalize(DoubleArray(DIM) { c[it] + nz[it] })
            arts += CArtist("UC${gi}_$k", name, g, ruArtist, moodByGenre.getValue(g)[k % 2], g == "classical" || g == "jazz", av)
        }
        artists = arts
        val wordsByMood = mapOf(
            "energetic" to listOf("Rush", "Fire", "Power Run", "Dance Floor", "Hard Drive", "Pump"),
            "happy" to listOf("Summer", "Sunshine", "Good Vibes", "Smile", "Holiday", "Joy"),
            "calm" to listOf("Chill", "Soft Rain", "Dream", "Calm Waters", "Slow Morning", "Gentle"),
            "sad" to listOf("Tears", "Goodbye", "Lonely Night", "Broken", "Ballad", "Sorrow"),
        )
        val ruWords = listOf("Ночь", "Дорога", "Ветер", "Река", "Окно", "Танцы", "Огонь", "Лето", "Дождь", "Город")
        val neutral = listOf("Horizon", "Atlas", "Mirror", "Harbor", "Canvas", "Orbit", "Lantern", "Compass", "Meadow", "Cinder", "Anthem", "Voyage")
        val trs = ArrayList<CTrack>()
        var n = 0
        for (a in artists) {
            val cnt = if (tracksPerArtist == 0) 7 + r.nextInt(2) else tracksPerArtist + r.nextInt(3)
            for (i in 0 until cnt) {
                val title = when {
                    a.instrumental -> "${neutral[r.nextInt(neutral.size)]} No. ${i + 1}" + if (i % 2 == 0) " (Piano Sonata)" else " - Nocturne"
                    a.ru -> "${ruWords[r.nextInt(ruWords.size)]} ${ruWords[r.nextInt(ruWords.size)].lowercase()}"
                    r.nextDouble() < 0.3 -> wordsByMood.getValue(a.mood).let { it[r.nextInt(it.size)] } + " " + neutral[r.nextInt(neutral.size)]
                    else -> neutral[r.nextInt(neutral.size)] + " " + neutral[r.nextInt(neutral.size)]
                }
                val id = "t%03d".format(n++)
                val albumIdx = i / 4
                trs += CTrack(
                    Track(id, title, listOf(ArtistRef(a.id, a.name)), AlbumRef("AL_${a.id}_$albumIdx", "Album ${a.name} $albumIdx"), durationMs = 180_000L + r.nextInt(60_000)),
                    a, r.nextDouble(), albumIdx, noise(0.3).let { nz -> normalize(DoubleArray(DIM) { a.vec[it] + nz[it] }) },
                )
            }
        }
        tracks = trs
        byId = trs.associateBy { it.track.videoId }
        artistById = artists.associateBy { it.id }
    }

    fun tracksOf(a: CArtist) = tracks.filter { it.artist === a }

    companion object { const val DIM = 12 }
}

/** Категории «Настроения и жанры» фейка. */
class CatCat(val title: String, val kind: String, val match: (Catalog.CArtist) -> Boolean)

val fakeCategories = listOf(
    CatCat("Rock", "genre") { it.genre == "rock" }, CatCat("Pop", "genre") { it.genre == "pop" },
    CatCat("Hip-Hop", "genre") { it.genre == "hiphop" }, CatCat("Electronic", "genre") { it.genre == "electronic" },
    CatCat("Jazz", "genre") { it.genre == "jazz" }, CatCat("Classical", "genre") { it.genre == "classical" },
    CatCat("Metal", "genre") { it.genre == "metal" }, CatCat("Folk", "genre") { it.genre == "folk" },
    CatCat("Chill", "mood") { it.mood == "calm" }, CatCat("Energize", "mood") { it.mood == "energetic" },
    CatCat("Sad", "mood") { it.mood == "sad" }, CatCat("Feel good", "mood") { it.mood == "happy" },
    CatCat("Workout", "activity") { it.mood == "energetic" }, CatCat("Focus", "activity") { it.genre == "classical" || it.genre == "jazz" },
    CatCat("Sleep", "activity") { it.mood == "calm" && (it.genre == "classical" || it.genre == "jazz" || it.genre == "folk") },
    CatCat("Commute", "activity") { it.mood == "happy" || it.mood == "energetic" },
    CatCat("Русский рок", "genre") { it.genre == "rock" && it.ru },
)

/** Фейковый MusicRepository поверх каталога. [loggedIn] = false имитирует гостя (нет home/moods/библиотеки). */
class FakeMusicRepository(
    val catalog: Catalog,
    var loggedIn: Boolean = true,
    var failAll: Boolean = false,
    private val rnd: Random = Random(1),
    var likedIds: List<String> = emptyList(),
    /** История аккаунта (новые сверху) и размер страницы лайков — для тестов синхронизации. */
    var historyIds: List<String> = emptyList(),
    var likedPageSize: Int = Int.MAX_VALUE,
) : MusicRepository {
    val calls = HashMap<String, Int>()
    private fun hit(name: String) { calls.merge(name, 1, Int::plus); if (failAll) throw IOException("offline") }
    private fun tr(c: Catalog.CTrack) = c.track

    /** Как настоящее радио YouTube Music: соседи по латентной близости + шум + смещение к популярному. */
    private fun neighbours(vec: DoubleArray, exclude: Set<String>, n: Int): List<Catalog.CTrack> =
        catalog.tracks.filter { it.track.videoId !in exclude }
            .map { it to (cosLatent(vec, it.vec) + gauss(rnd) * 0.12 + 0.25 * it.pop) }
            .sortedByDescending { it.second }.take(n).map { it.first }

    /** Чужие популярные треки, подложенные в чарты и «Главную» (как Last Christmas после Montagem). */
    var extraChartTracks: List<Track> = emptyList()
    /** Дизлайки аккаунта в YouTube: такие треки приходят в выдаче со статусом DISLIKE (как likeButtonRenderer у вошедшего). */
    var dislikedIds: Set<String> = emptySet()
    /** Сколько раз запрошено радио по ключу (videoId / playlistId) — для проверок «из каких потоков собрана волна». */
    val radioCalls = HashMap<String, Int>()
    /** Радио по этим ключам (playlistId/videoId) «висит» 2 минуты — проверка, что старт не ждёт медленный поток. */
    var slowRadio: Set<String> = emptySet()

    /**
     * Доля чужого (других жанров) в радио по страницам: у настоящих радио YouTube она растёт с продолжениями
     * (замер 22.12: у радио MONTAGEM XONADA вне стиля 16% → 27% → 45% → 45%). Чужое своё у каждого радио, часть — общие хиты.
     */
    var alienShare: (page: Int) -> Double = { 0.0 }
    /** То же для радио «Мне нравится». */
    var alienShareLikedMix: Double = 0.0

    private fun withAliens(key: String, own: Set<String>, list: List<Catalog.CTrack>, share: Double): List<Catalog.CTrack> {
        if (share <= 0.0) return list
        val r = Random(key.hashCode() * 31L + list.size)
        val aliens = catalog.tracks.filter { it.artist.genre !in own }
        val hits = aliens.sortedByDescending { it.pop }.take(150)
        return list.map { if (r.nextDouble() < share) (if (r.nextDouble() < 0.3) hits else aliens).random(r) else it }.distinctBy { it.track.videoId }
    }

    private fun mark(t: Track): Track = when {
        t.videoId in dislikedIds -> t.copy(likeStatus = LikeStatus.DISLIKE)
        t.videoId in likedIds -> t.copy(likeStatus = LikeStatus.LIKE)
        else -> t
    }

    /** Радио «Мне нравится»: соседи свежих лайков вперемешку (как коллаборативное радио плейлиста лайков). */
    private fun likedMix(exclude: Set<String>, page: Int): List<Catalog.CTrack> {
        val recent = likedIds.take(12).mapNotNull { catalog.byId[it] }
        val lists = recent.map { neighbours(it.vec, exclude + it.track.videoId, 12 * (page + 1)).drop(12 * page) }
        val out = LinkedHashSet<Catalog.CTrack>()
        for (i in 0 until 12) for (l in lists) l.getOrNull(i)?.let { out += it }
        for (t in recent.drop(page * 4).take(4)) out += t
        return withAliens("LM#$page", recent.mapTo(HashSet()) { it.artist.genre }, out.toList(), alienShareLikedMix)
    }

    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?): Page<Track> {
        hit("radio")
        if (continuation != null) {
            val (key, pageS) = continuation.split("|")
            val page = pageS.toInt()
            val items = if (key == "LM") likedMix(emptySet(), page) else {
                val ct = catalog.byId[key] ?: return Page(emptyList())
                withAliens("$key#$page", setOf(ct.artist.genre), neighbours(ct.vec, setOf(key), 50 * (page + 1)).drop(50 * page), alienShare(page))
            }
            return Page(items.map { mark(it.track) }, if (page < 3 && items.isNotEmpty()) "$key|${page + 1}" else null)
        }
        radioCalls.merge(playlistId ?: videoId ?: "-", 1, Int::plus)
        if ((playlistId ?: videoId) in slowRadio) kotlinx.coroutines.delay(120_000)
        if (playlistId == "RDAMPLLM") {
            if (!loggedIn) throw NotLoggedInException()
            if (likedIds.isEmpty()) return Page(emptyList())
            return Page(likedMix(emptySet(), 0).map { mark(it.track) }, "LM|1")
        }
        val seed = videoId?.let { catalog.byId[it] }
        val ctrack = seed ?: playlistId?.removePrefix("RDEM")?.let { catalog.artistById[it] }?.let { catalog.tracksOf(it).firstOrNull() }
            ?: return Page(catalog.tracks.sortedByDescending { it.pop + gauss(rnd) * 0.2 }.take(30).map(::tr))
        val vec = if (seed == null) ctrack.artist.vec else ctrack.vec
        val out = ArrayList<Catalog.CTrack>()
        out += ctrack
        out += withAliens(ctrack.track.videoId, setOf(ctrack.artist.genre), neighbours(vec, setOf(ctrack.track.videoId), 49), alienShare(0))
        return Page(out.map { mark(it.track) }, if (seed != null) "${seed.track.videoId}|1" else null)
    }

    override suspend fun artist(id: String): Artist {
        hit("artist")
        val a = catalog.artistById[id] ?: throw IOException("no artist")
        val top = catalog.tracksOf(a).sortedByDescending { it.pop }.take(6).map { BrowseItem.TrackItem(tr(it)) }
        val similar = catalog.artists.filter { it.id != a.id }.sortedByDescending { cosLatent(it.vec, a.vec) }.take(4).map { BrowseItem.ArtistItem(ArtistSummary(it.id, it.name)) }
        return Artist(id, a.name, radioPlaylistId = "RDEM$id", sections = listOf(
            Section("Songs", items = top), Section("Fans might also like", items = similar),
        ))
    }

    override suspend fun related(videoId: String): List<Section> {
        hit("related")
        val t = catalog.byId[videoId] ?: return emptyList()
        val same = neighbours(t.vec, catalog.tracksOf(t.artist).map { it.track.videoId }.toSet(), 10)
        val arts = catalog.artists.filter { it !== t.artist }.sortedByDescending { cosLatent(it.vec, t.artist.vec) }.take(3).map { BrowseItem.ArtistItem(ArtistSummary(it.id, it.name)) }
        return listOf(Section("You might also like", items = same.map { BrowseItem.TrackItem(tr(it)) }), Section("Similar artists", items = arts))
    }

    override suspend fun home(continuation: String?): Page<Section> {
        hit("home")
        if (!loggedIn) return Page(listOf(Section("Podcasts to get you started", items = emptyList())))
        return Page(listOf(Section("Quick picks", items = (extraChartTracks + catalog.tracks.sortedByDescending { it.pop + gauss(rnd) * 0.3 }.take(20).map { it.track }).map { BrowseItem.TrackItem(mark(it)) })))
    }

    override suspend fun moodsAndGenres(): List<MoodCategory> {
        hit("moods")
        if (!loggedIn) throw IOException("HTTP 404")
        return fakeCategories.map { MoodCategory(it.title, BrowseEndpoint("FEmusic_moods_and_genres_category", "p_${it.title}"), group = it.kind) }
    }

    override suspend fun browse(endpoint: BrowseEndpoint): List<Section> {
        hit("browse")
        val title = endpoint.params!!.removePrefix("p_")
        return listOf(Section("Playlists", items = (0 until 3).map { BrowseItem.PlaylistItem(PlaylistSummary("PL:$title:$it", "$title Mix $it")) }))
    }

    override suspend fun playlist(id: String, continuation: String?): Playlist {
        hit("playlist")
        val parts = id.split(":")
        val cat = fakeCategories.first { it.title == parts[1] }
        val ts = catalog.tracks.filter { cat.match(it.artist) }.shuffled(Random(id.hashCode().toLong())).take(40)
        return Playlist(id, "${parts[1]} Mix ${parts[2]}", tracks = ts.map(::tr))
    }

    override suspend fun newReleases(): List<Section> {
        hit("new")
        val albums = catalog.artists.shuffled(rnd).take(5).map { BrowseItem.AlbumItem(AlbumSummary("AL_${it.id}_0", "Album ${it.name} 0", listOf(ArtistRef(it.id, it.name)), "2026")) }
        return listOf(Section("New albums", items = albums))
    }

    override suspend fun album(id: String): Album {
        hit("album")
        val aid = id.removePrefix("AL_").substringBeforeLast("_")
        val idx = id.substringAfterLast("_").toInt()
        val a = catalog.artistById[aid] ?: throw IOException("no album")
        val ts = catalog.tracksOf(a).filter { it.albumIdx == idx }
        return Album(id, "OLAK_$id", "Album ${a.name} $idx", listOf(ArtistRef(a.id, a.name)), "2026", tracks = ts.map(::tr))
    }

    override suspend fun charts(): List<Section> {
        hit("charts")
        return listOf(Section("Top songs", items = (extraChartTracks + catalog.tracks.sortedByDescending { it.pop }.take(30).map { it.track }).map { BrowseItem.TrackItem(mark(it)) }))
    }

    override suspend fun likedSongs(continuation: String?): Page<Track> {
        hit("liked"); if (!loggedIn) throw NotLoggedInException()
        val from = continuation?.toInt() ?: 0
        val to = minOf(likedIds.size, from + likedPageSize)
        return Page(likedIds.subList(from, to).mapNotNull { catalog.byId[it]?.track?.copy(likeStatus = LikeStatus.LIKE) }, if (to < likedIds.size) to.toString() else null)
    }
    override suspend fun history(): List<Section> { hit("history"); if (!loggedIn) throw NotLoggedInException(); return listOf(Section("Today", items = historyIds.mapNotNull { catalog.byId[it] }.map { BrowseItem.TrackItem(tr(it)) })) }
    override suspend fun libraryArtists(): List<ArtistSummary> { hit("libArtists"); if (!loggedIn) throw NotLoggedInException(); return emptyList() }
    override suspend fun libraryPlaylists(): List<PlaylistSummary> = throw NotLoggedInException()
    override suspend fun libraryAlbums(): List<AlbumSummary> = throw NotLoggedInException()

    override suspend fun search(query: String, filter: SearchFilter, continuation: String?) = SearchResults(emptyList())
    override suspend fun searchSuggestions(query: String): List<String> = emptyList()
    override fun lyrics(track: Track): kotlinx.coroutines.flow.Flow<Lyrics?> = kotlinx.coroutines.flow.flowOf(null)
    override suspend fun track(videoId: String): Track = catalog.byId.getValue(videoId).track
    override suspend fun rate(videoId: String, status: LikeStatus) {}
    override suspend fun likeStatusOf(videoId: String): LikeStatus? = if (!loggedIn) null else when (videoId) {
        in dislikedIds -> LikeStatus.DISLIKE; in likedIds -> LikeStatus.LIKE; else -> LikeStatus.NONE
    }
    override suspend fun createPlaylist(title: String) = ""
    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>) {}
    override suspend fun removeFromPlaylist(playlistId: String, track: Track) {}
}

class FakeNetwork(online: Boolean = true) : NetworkMonitor {
    override val isOnline = MutableStateFlow(online)
    override val isWifi: StateFlow<Boolean> = MutableStateFlow(true)
}

class FakeDownloads(var tracks: List<Track> = emptyList()) : DownloadRepository {
    override val downloads: StateFlow<List<DownloadItem>> = MutableStateFlow(emptyList())
    override fun status(videoId: String) = emptyFlow<DownloadStatus?>()
    override suspend fun download(tracks: List<Track>, quality: AudioQuality?) {}
    override suspend fun remove(videoIds: List<String>) {}
    override suspend fun usedBytes() = 0L
    override suspend fun localFile(videoId: String): File? = null
    override suspend fun downloadedTracks(): List<Track> = tracks
}

/** Собранный движок с фейками и виртуальными часами. */
/** Отладочные переопределения параметров через env WAVE_P="key=value,..." (только для подбора; по умолчанию — боевой WaveConfig). */
fun debugConfig(): WaveConfig {
    val raw = System.getenv("WAVE_P") ?: return WaveConfig()
    val m = raw.split(",").filter { it.contains("=") }.associate { it.substringBefore("=") to it.substringAfter("=").toDouble() }
    var l = WaveLearning(); var c = WaveConfig(); var tempOverride: Double? = null
    for ((k, v) in m) when (k) {
        "graphHalf" -> l = l.copy(graphHalfLifeEvents = v); "shrink" -> l = l.copy(skipPosShrink = v); "aGraph" -> l = l.copy(aGraph = v)
        "aSessArt" -> l = l.copy(aSessArt = v); "epsMin" -> l = l.copy(epsilonMin = v); "thompson" -> l = l.copy(thompsonScale = v)
        "posCap" -> l = l.copy(posCap = v); "hlPos" -> l = l.copy(halfLifePosEvents = v); "hlNeg" -> l = l.copy(halfLifeNegEvents = v)
        "coMember" -> l = l.copy(graphCoMember = v); "rankTau" -> l = l.copy(graphRankTau = v); "failPen" -> l = l.copy(failedSeedPenalty = v)
        "sessLambda" -> l = l.copy(sessionEvidenceLambda = v); "sessBoost" -> l = l.copy(graphSessionBoost = v)
        "adjGraph" -> l = l.copy(adjacentGraph = v); "mixDecay" -> l = l.copy(exploreMixDecay = v); "famGraph" -> l = l.copy(familiarGraph = v); "failRate" -> l = l.copy(failHitRate = v); "epsFail" -> l = l.copy(epsilonFailing = v); "failBoost" -> l = l.copy(failExploreBoost = v); "trkScale" -> l = l.copy(graphTrackScale = v); "graphScale" -> l = l.copy(graphScale = v); "temp" -> tempOverride = v; "gap" -> c = c.copy(artistGapDefault = v.toInt()); "maxWin" -> c = c.copy(artistMaxInWindow = v.toInt()); "newShare" -> c = c.copy(newMaxShare = v); "mix" -> c = c.copy(mmrLambda = v); "likeBoost" -> c = c.copy(likeRadioTracks = v.toInt()); "dirStreak" -> c = c.copy(directionChangeStreak = v.toInt()); "boostQ" -> l = l.copy(boostMinQuantile = v); "failMin" -> l = l.copy(failMinOutcomes = v.toInt()); "alpha" -> l = l.copy(outcomeAlpha = v); "aSet" -> c = c.copy(aSet = v); "histFactor" -> l = l.copy(settingsHistoryFactor = v); "returnAfter" -> l = l.copy(positiveReturnAfterTracks = v.toInt())
        "longMax" -> c = c.copy(artistMaxInLongWindow = v.toInt()); "longWin" -> c = c.copy(artistLongWindow = v.toInt()); "newFrom" -> c = c.copy(newWindowRuleFromTrack = v.toInt())
        "chRate" -> l = l.copy(changeRate = v); "chThr" -> l = l.copy(changeThreshold = v); "chMin" -> l = l.copy(changeMinOutcomes = v.toInt()); "chForget" -> l = l.copy(changeForget = v); "chBoost" -> l = l.copy(changeBoostTracks = v.toInt())
        "retAff" -> l = l.copy(returnAffinity = v); "retAfter" -> l = l.copy(positiveReturnAfterTracks = v.toInt())
        "chSus" -> l = l.copy(changeSuspect = v); "chSusF" -> l = l.copy(changeSuspectForget = v)
        "safeStreak" -> c = c.copy(safeModeStreak = v.toInt()); "anchorWin" -> c = c.copy(anchorWindow = v.toInt())
        "susExp" -> l = l.copy(suspectExplore = v > 0); "retArtOk" -> l = l.copy(returnNeedsArtistOk = v > 0)
        "eps" -> c = c.copy(epsilon = v); "classTemp" -> c = c.copy(classQualityTemp = v); "aSeedAff" -> c = c.copy(aSeedAff = v)
        "aArt" -> c = c.copy(aArt = v); "aSrc" -> c = c.copy(aSrc = v); "topK" -> c = c.copy(topK = v.toInt()); "aNov" -> c = c.copy(aNov = v)
        else -> error("unknown $k")
    }
    return c.copy(learn = l)
}

class Rig(
    scope: CoroutineScope,
    val scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    val catalog: Catalog = Catalog(),
    loggedIn: Boolean = true,
    online: Boolean = true,
    val store: WaveStore = InMemoryWaveStore(),
    seed: Int = 1,
    cfg: WaveConfig = debugConfig(),
    downloaded: List<Track> = emptyList(),
    likedIds: List<String> = emptyList(),
    val clockMs: LongArray = longArrayOf(1_800_000_000_000L),
    /** Статусы оценок (как LikeStateStore): дизлайк здесь — трек не должен попасть в волну. */
    val likeStatuses: MutableStateFlow<Map<String, LikeStatus>> = MutableStateFlow(emptyMap()),
) {
    val music = FakeMusicRepository(catalog, loggedIn, rnd = Random(seed + 100), likedIds = likedIds)
    val network = FakeNetwork(online)
    val downloads = FakeDownloads(downloaded)
    val bus = PlaybackEventBusImpl()
    val diag = WaveDiagnostics()
    /** Треки, чей статус движок попросил узнать заранее. */
    val probed = ArrayList<String>()
    val engine = WaveEngineImpl(music, downloads, network, bus, store, cfg, scope, { clockMs[0] }, Random(seed), likeStatuses, diag, { probed += it })

    fun advance(ms: Long) { clockMs[0] += ms }
    /** Дать фоновым корутинам движка (подкачка, запись в хранилище) выполниться. */
    fun settle() = scheduler.runCurrent()
    val src get() = QueueSource.Wave(WaveSeed.MyWave)

    suspend fun started(t: Track) { engine.handleEvent(PlaybackEvent.Started(t, src, clockMs[0])); settle() }
    suspend fun completed(t: Track) {
        advance(t.durationMs ?: 200_000)
        engine.handleEvent(PlaybackEvent.Completed(t, src, t.durationMs ?: 200_000, clockMs[0]))
        settle()
    }
    suspend fun skipped(t: Track, posMs: Long = 12_000) {
        advance(posMs)
        engine.handleEvent(PlaybackEvent.Skipped(t, src, posMs, t.durationMs ?: 200_000, clockMs[0]))
        settle()
    }
    suspend fun liked(t: Track) { engine.handleEvent(PlaybackEvent.Liked(t, src, clockMs[0])); settle() }
    suspend fun disliked(t: Track) { engine.handleEvent(PlaybackEvent.Disliked(t, src, clockMs[0])); settle() }
}

