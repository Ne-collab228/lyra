package com.volna.music.wave.core

import com.volna.music.domain.WaveCharacter
import com.volna.music.domain.WaveLanguage
import com.volna.music.domain.WaveMood
import com.volna.music.domain.WaveSettings
import com.volna.music.wave.ActivityProfile
import com.volna.music.wave.SlotMix
import com.volna.music.wave.WaveConfig
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Параметры, выведенные из настроек и состояния сессии (2.6). */
data class WaveParams(
    val settings: WaveSettings,
    val noveltyTarget: Double,
    val temperature: Double,
    val mix: SlotMix,
    val tagFactor: Double,
    val novFactor: Double,
    val artistGap: Int,
    val activity: ActivityProfile?,
    val energyTarget: Double?,
    val moodTarget: Pair<Double, Double>?,
    val moodTags: Map<String, Double>,
    val coldStart: Boolean,
) {
    val discover get() = settings.character == WaveCharacter.DISCOVER
    val character get() = settings.character

    companion object {
        fun resolve(cfg: WaveConfig, session: WaveSession, profile: WaveProfile): WaveParams {
            val st = session.settings
            val ch = cfg.characterParams(st.character)
            val act = cfg.activityProfile(st.activity)
            val cold = profile.totalEvents < cfg.coldStartEvents
            var temp = act?.temperature ?: ch.temperature
            val inColdMix = cold && session.coldStartMixLeft > 0 &&
                (st.character == WaveCharacter.DEFAULT || st.character == WaveCharacter.FAVORITE)
            if (inColdMix) temp = cfg.coldStartTemperature
            temp += session.temperatureBump
            if (session.safeModeLeft > 0) temp = cfg.safeModeTemperature
            val ramp = act?.let {
                val p = (session.handedOut.toDouble() / it.rampTracks.coerceAtLeast(1)).coerceIn(0.0, 1.0)
                it.energyStart + (it.energyEnd - it.energyStart) * p
            }
            val moodTags = st.mood?.let(::moodTargetTags).orEmpty()
            val moodPoint = if (moodTags.isEmpty()) null else {
                var v = 0.0; var e = 0.0; var ws = 0.0
                for ((t, w) in moodTags) { val p = Tags.moodPoint.getValue(t); v += p.first * w; e += p.second * w; ws += w }
                (v / ws) to (e / ws)
            }
            return WaveParams(
                settings = st,
                noveltyTarget = (ch.noveltyTarget + session.noveltyBonus).coerceAtMost(1.0),
                temperature = temp,
                mix = if (inColdMix) cfg.coldStartMix else ch.mix,
                tagFactor = ch.tagFactor,
                novFactor = act?.noveltyFactor ?: 1.0,
                artistGap = if (st.character == WaveCharacter.DISCOVER) cfg.artistGapDiscover else cfg.artistGapDefault,
                activity = act,
                energyTarget = ramp,
                moodTarget = moodPoint,
                moodTags = moodTags,
                coldStart = cold,
            )
        }

        /** Бодрое → energetic 0.9 + happy 0.4; и т.д. (2.6). */
        fun moodTargetTags(m: WaveMood): Map<String, Double> = when (m) {
            WaveMood.ENERGETIC -> mapOf(Tags.MOOD_ENERGETIC to 0.9, Tags.MOOD_HAPPY to 0.4)
            WaveMood.HAPPY -> mapOf(Tags.MOOD_HAPPY to 0.9, Tags.MOOD_ENERGETIC to 0.4)
            WaveMood.CALM -> mapOf(Tags.MOOD_CALM to 0.9)
            WaveMood.SAD -> mapOf(Tags.MOOD_SAD to 0.9, Tags.MOOD_CALM to 0.3)
        }
    }
}

data class ScoreBreakdown(
    val artist: Double, val track: Double, val tag: Double, val session: Double, val setting: Double,
    val source: Double, val novelty: Double, val fresh: Double, val seed: Double,
    val penalty: Double, val neighbour: Double = 0.0, val graph: Double = 0.0, val sessionArtist: Double = 0.0, val style: Double = 0.0,
) {
    val total: Double get() = artist + track + tag + session + setting + source + novelty + fresh + seed + neighbour + graph + sessionArtist + style - penalty
}

/**
 * Скоринг кандидата (2.4):
 * `A_art·Aff_artist + A_trk·Aff_track + A_tag·cos(tags, taste) + A_sess·cos(tags, sessionVec) + A_set·SettingMatch
 *  + A_src·SourcePrior + A_nov·Novelty·noveltyTarget + A_fresh·Freshness − штрафы`.
 */
class Scorer(
    private val cfg: WaveConfig,
    private val profile: WaveProfile,
    private val session: WaveSession,
    val params: WaveParams,
    private val now: Long,
    private val bucket: Int,
    private val graph: RadioGraph? = null,
) {
    /** Оценка трека для графа радио: долговременная (с затуханием по событиям и времени) + свежая сессионная. */
    private fun evalTrack(id: String): Double {
        val raw = profile.trackRawRecent(id, now, cfg.graphHalfLifeEvents) + cfg.graphSessionBoost * session.sessionTrack(id, cfg.sessionEvidenceLambda)
        return if (raw == 0.0) 0.0 else kotlin.math.tanh(raw / cfg.graphTrackScale)
    }
    private val graphScores: Map<String, Double> by lazy { graph?.scores(::evalTrack) ?: emptyMap() }
    fun graphScore(videoId: String): Double = kotlin.math.tanh((graphScores[videoId] ?: 0.0) / cfg.graphScale)

    /** Явный запрос (настроение/занятие/язык) важнее истории соседства: вес графа снижается. */
    private val graphFactor: Double = with(params.settings) { if (mood != null || activity != null || language != null) cfg.graphSettingsFactor else 1.0 }

    /** Явный запрос (настроение/занятие/язык) важнее истории: вклад аффинити артиста и сессионного артиста снижается. */
    private val historyFactor: Double = with(params.settings) { if (mood != null || activity != null || language != null) cfg.settingsHistoryFactor else 1.0 }

    private val taste: Map<String, Float> = profile.tasteVec(bucket, now)

    /** Сессионный «стиль» кандидата: теги + соседние (по графу радио) артисты; нейтрален, пока в сессии не было оценок. */
    /** «Популярное» идёт за чартами и не сужается до сессионного стиля. */
    private val styleFactor: Double = (if (params.character == WaveCharacter.POPULAR) cfg.stylePopularFactor else 1.0) *
        with(params.settings) { if (mood != null || activity != null || language != null) cfg.styleSettingsFactor else 1.0 }
    private val styleNeighbour = HashMap<String, Double>()
    fun styleScore(m: TrackMeta): Double {
        val st = session.taste
        if (st.isEmpty) return 0.0
        val nb = styleNeighbour.getOrPut(m.artistKey) { if (graph == null) 0.0 else st.neighbourScore(m.artistKey, graph::artistSim2) }
        val sq = SessionTaste.squash(st.tagScore(m.tags) + cfg.styleNeighbourGain * nb, cfg.styleScale)
        // минус («уходим от стиля») сильный, плюс — мягкий и слабее явных настроений/занятий/языка: иначе всё сыгранное «залипает» (+aStyle у всего знакомого)
        return styleFactor * if (sq >= 0) cfg.aStylePos * historyFactor * sq else cfg.aStyle * sq
    }

    /**
     * SettingMatch для треков без тегов настроения/занятия. По умолчанию 0.3 (пул размеченных мал — поток не должен иссякнуть);
     * селектор снижает его, когда размеченных подходящих треков уже достаточно.
     */
    var neutralMatch: Double = cfg.neutralSettingMatch

    fun score(c: Candidate): Double = breakdown(c).total

    fun breakdown(c: Candidate): ScoreBreakdown {
        val m = c.meta
        val tags = m.tags
        val artistAff = if (profile.isArtistBanned(m.artistKey, now)) -1.0 else profile.artistAffinity(m.artistKey, bucket, now)
        val trackAff = profile.trackAffinity(m.videoId, now)
        val tagCos = Tags.cosine(tags, taste)
        val sessCos = Tags.cosine(tags, session.sessionVec)
        val setMatch = settingMatch(m)
        val srcPrior = ((cfg.sourcePriors[params.character]?.get(c.source) ?: 0.3) + (session.srcBoost[c.source] ?: 0.0)).coerceIn(0.0, 1.5)
        val prior = if (c.source == CandSource.CHART) 0.5 + 0.5 * c.prior else 1.0
        val novelty = noveltyOf(m)
        val seedTerm = if (session.seedBias > 0 && c.seedKey != null && c.seedKey == session.seedKey) cfg.aSeed * session.seedBias else 0.0

        var penalty = 0.0
        if (m.isRemix) penalty += cfg.remixPenalty
        if (m.isLive) penalty += if ((profile.tagAffinity(Tags.LIVE, bucket, now)) > 0.0) 0.0 else cfg.livePenalty
        penalty += recentPenalty(m)
        penalty += skipClusterPenalty(m)
        for ((t, _) in session.avoidTags) if ((tags[t] ?: 0f) >= 0.3f) { penalty += cfg.avoidTagPenalty; break }
        if (c.seedKey != null && isFailedSeed(c.seedKey)) penalty += cfg.failedSeedPenalty
        penalty += alienPenalty(c)

        return ScoreBreakdown(
            artist = cfg.aArt * historyFactor * artistAff,
            track = cfg.aTrk * trackAff,
            tag = cfg.aTag * params.tagFactor * tagCos,
            session = cfg.aSess * sessCos,
            setting = cfg.aSet * setMatch,
            source = cfg.aSrc * srcPrior * prior,
            novelty = cfg.aNov * params.novFactor * novelty * params.noveltyTarget,
            fresh = cfg.aFresh * freshness(c),
            seed = seedTerm,
            penalty = penalty,
            neighbour = cfg.aSeedAff * neighbourAffinity(c),
            graph = cfg.aGraph * graphFactor * graphScore(m.videoId),
            style = styleScore(m),
            sessionArtist = cfg.aSessArt * historyFactor * kotlin.math.tanh(session.sessionArtist(m.artistKey, cfg.sessionEvidenceLambda) / cfg.sessionEvidenceScale),
        )
    }

    // ───── близость к контексту сессии (фильтр «чуждого») ─────

    private val explicitMoodOrActivity: Boolean get() = params.settings.mood != null || params.settings.activity != null

    /**
     * Сила контекста 0..1: насколько мы уверены, что знаем, чего хочет пользователь прямо сейчас. Растёт с дослушанными/лайкнутыми
     * треками сессии, задана явным seed (трек/артист/альбом) и зрелостью профиля (в т.ч. импортированных лайков). Холодный старт —
     * слабый контекст: чарты и новинки допустимы без проверки близости.
     */
    val baseContextStrength: Double by lazy {
        val pos = session.sequence.takeLast(cfg.ctxWindow).count { it.outcome == Outcome.COMPLETED }
        val bySession = (pos / cfg.ctxFullAfter).coerceAtMost(1.0)
        val bySeed = if (session.seed is com.volna.music.domain.WaveSeed.MyWave) 0.0 else cfg.ctxSeedStrength
        val byProfile = (profile.totalEvents / cfg.matureEvents.toDouble()).coerceIn(0.0, 1.0) * cfg.ctxProfileStrength
        maxOf(bySession, bySeed, byProfile)
    }

    /**
     * Контекст «не работает»: из последних оценённых треков пропущено ≥ [WaveConfig.ctxFailSkips] из [WaveConfig.ctxFailWindow]
     * (или идёт режим после смены вкуса) — пользователь отвергает то, что мы считали его вкусом, и волне нужно искать новое;
     * фильтр близости отступает (иначе он закрыл бы ровно те источники, из которых берётся разведка).
     */
    private val contextFailing: Boolean by lazy {
        if (session.driftBoostLeft > 0) return@lazy true
        val ev = session.sequence.filter { it.outcome != Outcome.PENDING }.takeLast(cfg.ctxFailWindow)
        ev.size >= cfg.ctxFailWindow && ev.count { it.outcome == Outcome.SKIPPED } >= cfg.ctxFailSkips
    }

    val contextStrength: Double get() = if (contextFailing) baseContextStrength * cfg.ctxFailFactor else baseContextStrength

    /** Артисты «вокруг которых» строится контекст: подтверждённые в сессии (дослушал/лайк) и любимые в профиле. */
    private val anchorArtists: List<String> by lazy {
        val out = LinkedHashSet<String>()
        for ((a, w) in session.taste.artistWeights().entries.sortedByDescending { it.value }.take(12)) if (w >= cfg.ctxAnchorMinWeight) out += a
        for (it in session.sequence.takeLast(cfg.ctxWindow)) if (it.outcome == Outcome.COMPLETED) out += it.meta.artistKey
        for ((a, _) in profile.topArtists(cfg.ctxProfileArtists, now)) out += a
        out.toList()
    }

    private val closenessCache = HashMap<String, Double>()

    /**
     * Близость кандидата к контексту 0..1 (максимум по сигналам, каждый нормирован): сосед по радио оценённых треков (граф),
     * аффинити артиста (профиль/сессия), совпадение жанровых тегов со вкусом, «артистное соседство» (совстречаемость в радио
     * с якорными артистами) и сессионный стиль. Теги языка/«вокал» не учитываются: они общие у половины каталога.
     */
    fun closeness(c: Candidate): Double = closenessCache.getOrPut(c.videoId) {
        val m = c.meta
        var best = 0.0
        fun take(x: Double) { if (x > best) best = x }
        take(graphScore(m.videoId).coerceAtLeast(0.0) / cfg.closenessGraph)
        take(profile.artistAffinity(m.artistKey, bucket, now).coerceAtLeast(0.0) / cfg.closenessAffinity)
        take(kotlin.math.tanh(session.sessionArtist(m.artistKey, cfg.sessionEvidenceLambda) / cfg.sessionEvidenceScale).coerceAtLeast(0.0) / cfg.closenessAffinity)
        if (best < 1.0) take(genreCosine(m.tags) / cfg.closenessGenre)
        if (best < 1.0 && graph != null) for (a in anchorArtists) { if (a == m.artistKey) { take(1.0); break }; take(graph.artistSim(a, m.artistKey)) }
        if (best < 1.0 && !session.taste.isEmpty) take(styleCloseness(m) / cfg.closenessStyle)
        best.coerceIn(0.0, 1.0)
    }

    /** Положительная часть сессионного стиля без языка/«вокала»: жанр/настроение + артисты, соседние с подтверждёнными в сессии. */
    private fun styleCloseness(m: TrackMeta): Double {
        val st = session.taste
        val nb = styleNeighbour.getOrPut(m.artistKey) { if (graph == null) 0.0 else st.neighbourScore(m.artistKey, graph::artistSim2) }
        return SessionTaste.squash(st.styleTagScore(m.tags) + cfg.styleNeighbourGain * nb, cfg.styleScale).coerceAtLeast(0.0)
    }

    /** Косинус только по жанровым тегам (кандидат ↔ вкус профиля): единственный тег-сигнал, различающий стили. */
    private fun genreCosine(tags: Map<String, Float>): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for ((k, v) in tags) if (k.startsWith("genre:")) { na += v * v; dot += v * (taste[k] ?: 0f).coerceAtLeast(0f) }
        if (dot <= 0.0) return 0.0
        for ((k, v) in taste) if (k.startsWith("genre:") && v > 0f) nb += v * v
        return if (na == 0.0 || nb == 0.0) 0.0 else dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
    }

    /** Сезонный трек (рождественская классика и т.п.), если пользователь в этой сессии/профиле сезонного не слушал. */
    private val seasonalOk: Boolean by lazy {
        seedIsSeasonal() ||
        profile.tagAffinity(Tags.SEASONAL, 0, now) > 0.05 ||
            session.sequence.takeLast(cfg.ctxWindow * 2).any { it.outcome == Outcome.COMPLETED && (it.meta.tags[Tags.SEASONAL] ?: 0f) >= 0.5f }
    }
    /** Сезонный seed волны (трек/альбом/плейлист с рождественским названием или тегом): пользователь сам просит сезонное. */
    private fun seedIsSeasonal(): Boolean = when (val sd = session.seed) {
        is com.volna.music.domain.WaveSeed.ByTrack -> (sd.track.title.let { TagHeuristics.isSeasonalText(it) }) || (sd.track.album?.let { TagHeuristics.isSeasonalText(it.title) } ?: false)
        is com.volna.music.domain.WaveSeed.ByAlbum -> TagHeuristics.isSeasonalText(sd.title)
        is com.volna.music.domain.WaveSeed.ByPlaylist -> TagHeuristics.isSeasonalText(sd.title)
        is com.volna.music.domain.WaveSeed.ByArtist -> TagHeuristics.isSeasonalText(sd.name)
        else -> false
    }
    private fun isSeasonalOut(m: TrackMeta) = (m.tags[Tags.SEASONAL] ?: 0f) >= 0.5f && !seasonalOk

    /** Источники без привязки к контексту: что угодно из чартов/«Главной»/настроений/новинок может оказаться чужим стилем. */
    private fun contextFreeSource(s: CandSource) = s == CandSource.CHART || s == CandSource.HOME || s == CandSource.MOOD || s == CandSource.NEW

    /** Проверка близости применяется: не «Популярное», нет явных настроения/занятия (явный запрос важнее вкуса). */
    private val closenessFilterOn: Boolean get() = params.character != WaveCharacter.POPULAR && !explicitMoodOrActivity

    /** Кандидат «чужой»: контекст сильный, а источник без привязки к контексту (или сезонный трек вне сезона) не близок ни к чему. */
    fun isAlien(c: Candidate): Boolean {
        if (!closenessFilterOn) return false
        val m = c.meta
        // сезонное вне сезона отсекается и когда контекст «не работает»: человек, который всё пропускает, не ищет рождественскую классику
        if (isSeasonalOut(m)) return baseContextStrength >= cfg.alienMinStrength
        if (contextStrength < cfg.alienMinStrength) return false
        return contextFreeSource(c.source) && closeness(c) < cfg.alienCloseness
    }

    /** Мягкий штраф за отдалённость от контекста: растёт с силой контекста, снимается по мере близости. */
    private fun alienPenalty(c: Candidate): Double {
        if (!closenessFilterOn) return 0.0
        val m = c.meta
        val far = if (isSeasonalOut(m)) 1.0 else if (contextFreeSource(c.source)) (1.0 - closeness(c) / cfg.closenessFree).coerceIn(0.0, 1.0) else 0.0
        return if (far <= 0.0) 0.0 else cfg.aAlien * (if (isSeasonalOut(m)) baseContextStrength else contextStrength) * far
    }

    /** «Провалившийся» seed сессии: треки из него в основном пропускают. */
    fun isFailedSeed(seedKey: String): Boolean = session.isFailedSeed(seedKey, cfg.failedSeedMinSkips, cfg.failedSeedRate)

    /**
     * «Соседство» (граф радио): кандидат из радио трека/артиста наследует отношение пользователя к этому seed —
     * соседи любимого растут, соседи пропущенного падают. seedKey: trk:/like:/dir:/rel: — трек, art:/sim: — артист.
     */
    fun neighbourAffinity(c: Candidate): Double {
        var sum = 0.0
        var n = 0
        c.seedKey?.let { sum += seedAffinity(it); n++ }
        for (k in c.seeds) { sum += seedAffinity(k); n++ }
        return if (n == 0) 0.0 else sum.coerceIn(-1.5, 1.5)
    }

    private fun seedAffinity(k: String): Double {
        val i = k.indexOf(':')
        if (i <= 0) return 0.0
        val id = k.substring(i + 1)
        return when (k.substring(0, i)) {
            "trk", "like", "dir", "rel" -> if (graph == null) profile.trackAffinity(id, now) else 0.0
            "art", "sim" -> profile.artistAffinity(id, bucket, now)
            else -> 0.0
        }
    }

    /** `Novelty = 1 − familiarity`, familiarity = max(artistSeen, trackSeen), artistSeen = min(1, plays/5). */
    fun noveltyOf(m: TrackMeta): Double {
        val artistSeen = min(1.0, profile.artistPlays(m.artistKey) / 5.0)
        val trackSeen = if (profile.trackPlays(m.videoId) > 0 || profile.isLiked(m.videoId)) 1.0 else 0.0
        return 1.0 - max(artistSeen, trackSeen)
    }

    private fun freshness(c: Candidate): Double {
        if (c.source == CandSource.NEW) return 1.0
        val y = c.meta.year ?: return 0.0
        val nowYear = 1970 + (now / (365.25 * DAY_MS)).toInt()
        return (1.0 - (nowYear - y).coerceAtLeast(0) / 2.0).coerceIn(0.0, 1.0)
    }

    /** Затухающий штраф за недавно слушанное (для «Любимого» — мягкий возврат лайкнутых, 2.4). */
    private fun recentPenalty(m: TrackMeta): Double {
        val last = profile.lastPlayedAt(m.videoId, m.normKey) ?: return 0.0
        val days = (now - last).coerceAtLeast(0) / DAY_MS.toDouble()
        return cfg.recentFavoritePenalty * Math.pow(0.5, days / cfg.recentDays.toDouble() * 2.0)
    }

    private fun skipClusterPenalty(m: TrackMeta): Double {
        if (session.skipped.isEmpty()) return 0.0
        var p = 0.0
        for (s in session.skipped) {
            val cos = Tags.cosine(m.tags, s.tags)
            if (cos > cfg.skipClusterCosThreshold) p = max(p, cfg.skipClusterCoef * cos)
            if (s.artistKey == m.artistKey) p = max(p, cfg.skipSameArtistPenalty)
        }
        return p
    }

    // ───── SettingMatch (2.6) ─────

    /** 0..1: `0.4·activity + 0.3·mood + 0.3·language` по заданным разделам (веса перенормируются). 0, если ничего не задано. */
    fun settingMatch(m: TrackMeta): Double {
        val st = params.settings
        var sum = 0.0; var ws = 0.0
        if (params.activity != null) { sum += 0.4 * activityMatch(m); ws += 0.4 }
        if (st.mood != null) { sum += 0.3 * moodMatch(m); ws += 0.3 }
        if (st.language != null) { sum += 0.3 * languageMatch(m, st.language!!); ws += 0.3 }
        return if (ws == 0.0) 0.0 else sum / ws
    }

    fun activityMatch(m: TrackMeta): Double {
        val a = params.activity ?: return 0.0
        val tags = m.tags
        val hasInfo = tags.keys.any { it.startsWith("act:") || Tags.isMood(it) || it == Tags.INSTRUMENTAL }
        if (!hasInfo) return neutralMatch
        var s = 0.0
        for ((t, w) in a.tags) s += w * (tags[t] ?: 0f)
        var excl = 0.0
        for (t in a.excluded) excl = max(excl, (tags[t] ?: 0f).toDouble())
        var tagScore = (s.coerceIn(0.0, 1.0) - excl).coerceIn(0.0, 1.0)
        val e = m.energy
        val target = params.energyTarget
        if (e != null && target != null) {
            val energyMatch = (1.0 - abs(e - target) / 0.6).coerceIn(0.0, 1.0)
            tagScore = 0.7 * tagScore + 0.3 * energyMatch
        }
        return tagScore
    }

    fun moodMatch(m: TrackMeta): Double {
        val target = params.moodTarget ?: return 0.0
        if (!m.hasMoodTags) return neutralMatch
        var s = 0.0
        for ((t, w) in params.moodTags) s += w * (m.tags[t] ?: 0f)
        val tagScore = s.coerceIn(0.0, 1.0)
        val v = m.valence!!; val e = m.energy!!
        val dist = sqrt((v - target.first) * (v - target.first) + (e - target.second) * (e - target.second))
        val distMatch = (1.0 - dist / 0.7).coerceIn(0.0, 1.0)
        val conf = (m.tags.filterKeys(Tags::isMood).values.sum() / 0.6).coerceIn(0.0, 1.0)
        val blended = conf * distMatch + (1 - conf) * neutralMatch
        return max(tagScore, blended)
    }

    fun languageMatch(m: TrackMeta, lang: WaveLanguage): Double = when (lang) {
        WaveLanguage.RUSSIAN -> (m.ruConf / 0.6).toDouble().coerceIn(0.0, 1.0)
        WaveLanguage.FOREIGN -> if (m.ruConf >= 0.6f) 0.0 else (1.0 - m.ruConf).coerceIn(0.0, 1.0)
        WaveLanguage.INSTRUMENTAL -> (m.instrumental / 0.6).toDouble().coerceIn(0.0, 1.0)
    }

    /** Жёсткое соответствие языку/«без слов» (порог 0.6). */
    fun languageOk(m: TrackMeta): Boolean = when (params.settings.language) {
        null -> true
        WaveLanguage.RUSSIAN -> m.ruConf >= 0.6f - 1e-4f
        WaveLanguage.FOREIGN -> m.ruConf < 0.6f - 1e-4f
        WaveLanguage.INSTRUMENTAL -> m.instrumental >= 0.6f - 1e-4f
    }

    /** Исключающие теги занятия (вес > 0.5) и explicit для «Засыпаю». */
    fun activityExcluded(m: TrackMeta): Boolean {
        val a = params.activity ?: return false
        if (a.excludeExplicit && m.track.isExplicit) return true
        return a.excluded.any { (m.tags[it] ?: 0f) > cfg.activityExcludeMin }
    }
}
