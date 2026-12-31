package com.volna.music.wave.source

import com.volna.music.util.runCatchingCancellable
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.ArtistSummary
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Section
import com.volna.music.domain.model.Track
import com.volna.music.wave.WaveConfig
import com.volna.music.wave.core.ArtistLangIndex
import com.volna.music.wave.core.CandSource
import com.volna.music.wave.core.Candidate
import com.volna.music.wave.core.TagHeuristics
import com.volna.music.wave.core.TagLabel
import com.volna.music.wave.core.TagSource
import com.volna.music.wave.core.TrackMeta
import com.volna.music.wave.store.StoredMoodCategory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Создаёт [TrackMeta] с учётом языка артиста; ведёт индекс языков артистов. */
class Tagger(private val cfg: WaveConfig, val langIndex: ArtistLangIndex, private val clock: () -> Long) {
    fun meta(track: Track, labels: List<TagLabel> = emptyList(), year: Int? = null): TrackMeta {
        val hint = langIndex.hint(TagHeuristics.artistKeyOf(track))
        val m = TagHeuristics.build(track, cfg, clock(), labels, year, hint)
        langIndex.observe(m)
        return m
    }
}

/**
 * Источники кандидатов (2.3): все функции только ходят в [MusicRepository] и размечают треки;
 * ошибки (нет сети, гость → NotLoggedInException) пробрасываются — решает вызывающий (деградация, бэкофф).
 */
class CandidateProvider(
    private val music: MusicRepository,
    private val cfg: WaveConfig,
    private val tagger: Tagger,
    private val clock: () -> Long,
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
) {
    private fun build(
        tracks: List<Track>, source: CandSource, seedKey: String?, labels: List<TagLabel> = emptyList(),
        anchor: TrackMeta? = null, propagate: Boolean = false, year: Int? = null,
    ): List<Candidate> {
        val now = clock()
        var metas = tracks.distinctBy { it.videoId }.map { tagger.meta(it, labels, year) }
        if (propagate) metas = TagHeuristics.propagate(metas, anchor, cfg)
        val n = metas.size.coerceAtLeast(1)
        return metas.mapIndexed { i, m -> Candidate(m, source, seedKey, now, 1f - i.toFloat() / n, i) }
    }

    private fun tracksOf(sections: List<Section>): List<Pair<Track, String>> =
        sections.flatMap { s -> s.items.filterIsInstance<BrowseItem.TrackItem>().map { it.track to s.title } }

    // ───── библиотека ─────

    /** Лайкнутые (требует входа; гостю — NotLoggedInException). */
    suspend fun library(maxTracks: Int = 120): List<Candidate> {
        val out = ArrayList<Track>()
        var cont: String? = null
        do {
            val page = music.likedSongs(cont)
            out += page.items
            cont = page.continuation
        } while (cont != null && out.size < maxTracks)
        return build(out.take(maxTracks), CandSource.LIB, "lib")
    }

    // ───── радио ─────

    suspend fun radioByTrack(videoId: String, source: CandSource, anchor: TrackMeta?, seedKey: String = "trk:$videoId"): List<Candidate> {
        val page = music.radio(videoId = videoId, playlistId = "RDAMVM$videoId")
        return build(page.items.filter { it.videoId != videoId }, source, seedKey, anchor = anchor, propagate = true)
    }

    /** Страница радио-потока: (кандидаты в порядке выдачи, продолжение). */
    data class RadioPage(val cands: List<Candidate>, val continuation: String?)

    /** Радио трека (RDAMVM<videoId>) с продолжением. */
    suspend fun trackRadioPage(videoId: String, source: CandSource, anchor: TrackMeta?, seedKey: String): RadioPage {
        val page = music.radio(videoId = videoId, playlistId = "RDAMVM$videoId")
        return RadioPage(build(page.items.filter { it.videoId != videoId }, source, seedKey, anchor = anchor, propagate = true), page.continuation)
    }

    /**
     * Радио плейлиста «Мне нравится» (RDAMPLLM): коллаборативная выдача YouTube по всем лайкам — то, что играет
     * «волна по плейлисту лайков». Требует входа (для гостя YouTube вернёт пусто/ошибку).
     */
    suspend fun likedMixPage(): RadioPage {
        val page = music.radio(playlistId = LIKED_MIX_PLAYLIST)
        return RadioPage(build(page.items, CandSource.R_TRK, LIKED_MIX_KEY), page.continuation)
    }

    /** Продолжение радио-потока. */
    suspend fun continuation(token: String, source: CandSource, seedKey: String, anchor: TrackMeta?): RadioPage {
        val page = music.radio(continuation = token)
        return RadioPage(build(page.items, source, seedKey, anchor = anchor, propagate = anchor != null), page.continuation)
    }

    /** Треки артиста и его радио. */
    suspend fun artistTracks(artistId: String, source: CandSource, seedKey: String = "art:$artistId"): List<Candidate> {
        val artist = music.artist(artistId)
        val top = tracksOf(artist.sections)
        val radio = artist.radioPlaylistId?.let { pid ->
            runCatchingCancellable { music.radio(videoId = top.firstOrNull()?.first?.videoId, playlistId = pid).items }.getOrDefault(emptyList())
        }.orEmpty()
        val anchorTracks = top.map { it.first }
        val label = listOf(TagLabel(artist.name, TagSource.KEYWORD))
        val a = build(anchorTracks, source, seedKey, label)
        val r = build(radio, source, seedKey, propagate = true, anchor = a.firstOrNull()?.meta)
        return (a + r).distinctBy { it.videoId }.mapIndexed { i, c -> c.copy(seedOrder = i) }
    }

    /** Похожие артисты (карусель «Fans might also like»). */
    suspend fun similarArtists(artistId: String): List<ArtistSummary> =
        music.artist(artistId).sections.flatMap { it.items }.filterIsInstance<BrowseItem.ArtistItem>().map { it.artist }
            .filter { it.id != artistId }

    /** Вкладка «Похожее» у трека: треки + артисты. */
    suspend fun related(videoId: String): Pair<List<Candidate>, List<ArtistSummary>> {
        val sections = music.related(videoId)
        val tracks = tracksOf(sections)
        val cands = tracks.groupBy({ it.second }, { it.first }).flatMap { (title, ts) ->
            build(ts, CandSource.SIM_ART, "rel:$videoId", listOf(TagLabel(title, TagSource.KEYWORD)))
        }.distinctBy { it.videoId }
        val artists = sections.flatMap { it.items }.filterIsInstance<BrowseItem.ArtistItem>().map { it.artist }
        return cands to artists
    }

    // ───── главная / релизы / чарты ─────

    suspend fun home(): List<Candidate> {
        val sections = music.home().items
        return tracksOf(sections).groupBy({ it.second }, { it.first }).flatMap { (title, ts) ->
            build(ts, CandSource.HOME, "home", listOf(TagLabel(title, TagSource.KEYWORD)))
        }.distinctBy { it.videoId }
    }

    suspend fun newReleases(maxAlbums: Int = cfg.refillNewAlbums): List<Candidate> {
        val sections = music.newReleases()
        val direct = tracksOf(sections).map { it.first }
        val albums: List<AlbumSummary> = sections.flatMap { it.items }.filterIsInstance<BrowseItem.AlbumItem>().map { it.album }.take(maxAlbums)
        val out = ArrayList<Candidate>(build(direct, CandSource.NEW, "new"))
        for (a in albums) {
            val full = runCatchingCancellable { music.album(a.id) }.getOrNull() ?: continue
            out += build(full.tracks.take(4), CandSource.NEW, "new", listOf(TagLabel(a.title, TagSource.KEYWORD)), year = a.year?.take(4)?.toIntOrNull())
        }
        return out.distinctBy { it.videoId }
    }

    suspend fun charts(): List<Candidate> {
        val sections = music.charts()
        val tracks = tracksOf(sections).map { it.first }
        return build(tracks, CandSource.CHART, "chart")
    }

    // ───── настроения и жанры ─────

    suspend fun moodCategories(): List<StoredMoodCategory> {
        val now = clock()
        return music.moodsAndGenres().map {
            val tags = TagHeuristics.categoryTags(it.title)
            val kind = when {
                tags.keys.any { t -> t.startsWith("act:") } -> "activity"
                tags.keys.any { t -> t.startsWith("mood:") } -> "mood"
                tags.keys.any { t -> t.startsWith("genre:") } -> "genre"
                else -> it.group ?: "other"
            }
            StoredMoodCategory(it.endpoint.params ?: it.endpoint.browseId, it.endpoint.browseId, it.title, kind, tags.keys.sorted().joinToString(","), now)
        }
    }

    /** Треки из плейлистов категории (MOOD_PL: теги из названия категории и плейлиста, вес 0.6). */
    suspend fun moodTracks(category: StoredMoodCategory, maxPlaylists: Int = cfg.refillMoodPlaylists): List<Candidate> {
        val sections = music.browse(com.volna.music.domain.model.BrowseEndpoint(category.browseId, category.params))
        val out = ArrayList<Candidate>()
        // треки прямо в выдаче категории
        for ((t, secTitle) in tracksOf(sections)) {
            out += build(listOf(t), CandSource.MOOD, "mood:${category.params}", listOf(TagLabel("${category.title} $secTitle", TagSource.MOOD_PL)))
        }
        val playlists = sections.flatMap { it.items }.filterIsInstance<BrowseItem.PlaylistItem>().map { it.playlist }.shuffled(random).take(maxPlaylists)
        val loaded = coroutineScope {
            playlists.map { p -> async { p to runCatchingCancellable { music.playlist(p.id) }.getOrNull() } }.map { it.await() }
        }
        for ((p, pl) in loaded) {
            pl ?: continue
            out += build(pl.tracks.take(40), CandSource.MOOD, "mood:${category.params}", listOf(TagLabel("${category.title} ${p.title}", TagSource.MOOD_PL)))
        }
        return out.distinctBy { it.videoId }
    }

    companion object {
        /** Радио плейлиста «Мне нравится» (LM) — как «Включить радио» у плейлиста в YouTube Music. */
        const val LIKED_MIX_PLAYLIST = "RDAMPLLM"
        const val LIKED_MIX_KEY = "lmx"
    }

    // ───── seed волны ─────

    /** Кандидаты seed: (ближайшие треки в порядке близости, seedKey). */
    suspend fun forSeed(seed: com.volna.music.domain.WaveSeed, anchor: TrackMeta?): Pair<String, List<Candidate>> = when (seed) {
        is com.volna.music.domain.WaveSeed.MyWave -> "my" to emptyList()
        is com.volna.music.domain.WaveSeed.ByTrack -> {
            val key = "trk:${seed.track.videoId}"
            val self = build(listOf(seed.track), CandSource.SEED, key)
            val radio = runCatchingCancellable { radioByTrack(seed.track.videoId, CandSource.SEED, self.firstOrNull()?.meta, key) }.getOrDefault(emptyList())
            key to (self + radio).distinctBy { it.videoId }.mapIndexed { i, c -> c.copy(seedOrder = i) }
        }
        is com.volna.music.domain.WaveSeed.ByArtist -> {
            val key = "art:${seed.artistId}"
            key to artistTracks(seed.artistId, CandSource.SEED, key)
        }
        is com.volna.music.domain.WaveSeed.ByAlbum -> {
            val key = "alb:${seed.albumId}"
            val album = music.withSongs(music.album(seed.albumId))
            val own = build(album.tracks, CandSource.SEED, key, listOf(TagLabel(album.title, TagSource.KEYWORD)), year = album.year?.take(4)?.toIntOrNull())
            val first = album.tracks.firstOrNull()
            val radio = if (first == null) emptyList() else
                runCatchingCancellable { radioByTrack(first.videoId, CandSource.SEED, own.firstOrNull()?.meta, key) }.getOrDefault(emptyList())
            key to (own + radio).distinctBy { it.videoId }.mapIndexed { i, c -> c.copy(seedOrder = i) }
        }
        is com.volna.music.domain.WaveSeed.ByPlaylist -> {
            val key = "pl:${seed.playlistId}"
            val pl = music.playlist(seed.playlistId)
            val own = build(pl.tracks.take(100), CandSource.SEED, key, listOf(TagLabel(pl.title, TagSource.KEYWORD)))
            val first = pl.tracks.firstOrNull()
            val radio = if (first == null) emptyList() else
                runCatchingCancellable { radioByTrack(first.videoId, CandSource.SEED, own.firstOrNull()?.meta, key) }.getOrDefault(emptyList())
            key to (own + radio).distinctBy { it.videoId }.mapIndexed { i, c -> c.copy(seedOrder = i) }
        }
    }
}
