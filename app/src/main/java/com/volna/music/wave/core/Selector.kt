package com.volna.music.wave.core

import com.volna.music.domain.model.LikeStatus
import com.volna.music.domain.WaveCharacter
import com.volna.music.wave.WaveConfig
import kotlin.math.exp
import kotlin.random.Random

data class Pick(val candidate: Candidate, val cls: SlotClass, val score: Double, val isNew: Boolean, val level: Int)

/**
 * Выбор очередного трека (2.4): жёсткие ограничения → тип слота из смеси характера → top-K по score →
 * MMR → softmax-сэмплирование с температурой; ε-исследование из top-100.
 * Если ограничения исключают всех кандидатов, они ослабляются по «лестнице» уровней 0..4.
 */
class WaveSelector(
    private val cfg: WaveConfig,
    private val profile: WaveProfile,
    private val random: Random,
    private val graph: RadioGraph? = null,
) {
    fun isLikedTrack(c: Candidate): Boolean = profile.isLiked(c.videoId) || c.meta.track.likeStatus == LikeStatus.LIKE

    /**
     * «Новое для пользователя»: трека не слушали и не лайкали, артиста слушали ≤1 раза и не лайкали — и в этой сессии пользователь
     * не подтвердил этого артиста (дослушал/лайкнул). Подтверждённый артист — уже не слепая ставка на новое: иначе после смены вкуса
     * каждый артист нового жанра тратит лимит нового дважды, а старые (давно знакомые) артисты ничем не ограничены.
     */
    fun isNew(c: Candidate, session: WaveSession? = null, scorer: Scorer? = null): Boolean {
        val m = c.meta
        if (session != null && m.artistKey in session.confirmedArtists) return false
        // сосед по стилю артистов, которых пользователь в сессии подтвердил, — «смежное», а не слепая ставка на новое
        if (scorer != null && session != null && cfg.styleKnownAbove > 0.0 && !session.taste.isEmpty && scorer.styleScore(m) >= cfg.styleKnownAbove) return false
        return profile.trackPlays(m.videoId) == 0 && !isLikedTrack(c) &&
            profile.artistPlays(m.artistKey) <= 1 && !profile.artistLiked(m.artistKey)
    }

    /** Тип слота кандидата: знакомое по аффинити, иначе по источнику (чарты/новинки/настроения) или «смежное/новое». */
    fun classify(c: Candidate, bucket: Int, now: Long, scorer: Scorer? = null): SlotClass {
        val m = c.meta
        val aff = profile.artistAffinity(m.artistKey, bucket, now)
        // «Популярное»: чартовый трек остаётся «чартовым» слотом, даже если он ещё и сосед по радио (иначе слот чартов пустеет)
        if (c.source == CandSource.CHART && scorer?.params?.character == WaveCharacter.POPULAR && !isLikedTrack(c) && aff <= cfg.familiarAffinity) return SlotClass.CHART
        if (isLikedTrack(c) || aff > cfg.familiarAffinity || profile.trackAffinity(m.videoId, now) > 0.3) return SlotClass.FAMILIAR
        // сосед по радио понравившихся треков — «смежное», каким бы источником он ни пришёл
        if (scorer != null) {
            val g = scorer.graphScore(m.videoId)
            if (g > cfg.familiarGraph) return SlotClass.FAMILIAR
            if (g > cfg.adjacentGraph) return SlotClass.ADJACENT
        }
        return when (c.source) {
            CandSource.CHART -> SlotClass.CHART
            CandSource.NEW -> SlotClass.NEW
            CandSource.MOOD -> SlotClass.MOOD
            else -> if (aff > cfg.adjacentAffinity || (c.source == CandSource.R_ART && profile.artistPlays(m.artistKey) > 0)) SlotClass.ADJACENT else SlotClass.NOVEL
        }
    }

    private class Idx(seq: List<SeqItem>, cfg: WaveConfig, val likedCap: Boolean = false, session: WaveSession? = null) {
        val artistPos = HashMap<String, Int>()
        val artistWindowCount = HashMap<String, Int>()
        val artistLongCount = HashMap<String, Int>()
        val albumPos = HashMap<String, Int>()
        val videoPos = HashMap<String, Int>()
        val normPos = HashMap<String, Int>()
        var newInRow = 0
        var newInWindow = 0
        /** Сколько лайкнутых в последних [WaveConfig.likedShareWindow]−1 треках и сколько их допустимо с новым (≥1). */
        var likedInWindow = 0
        var likedAllowed = Int.MAX_VALUE
        val lastSeedKey: String? = seq.lastOrNull()?.seedKey
        val genreRun: String?
        init {
            var pos = 0
            var rowOpen = true
            for (i in seq.indices.reversed()) {
                pos++
                val it = seq[i]
                artistPos.putIfAbsent(it.meta.artistKey, pos)
                it.meta.albumId?.let { a -> albumPos.putIfAbsent(a, pos) }
                videoPos.putIfAbsent(it.videoId, pos)
                normPos.putIfAbsent(it.meta.normKey, pos)
                if (pos < cfg.artistWindow) artistWindowCount.merge(it.meta.artistKey, 1, Int::plus)
                if (pos < cfg.artistLongWindow) artistLongCount.merge(it.meta.artistKey, 1, Int::plus)
                if (it.isNew) { if (pos <= cfg.newWindow - 1) newInWindow++; if (rowOpen) newInRow++ } else rowOpen = false
            }
            if (likedCap && session != null) {
                val tail = seq.takeLast(cfg.likedShareWindow - 1)
                likedInWindow = tail.count { it.liked }
                val share = session.likedShare(cfg.likedMaxShare, cfg.likedSkipShareDrop, cfg.likedMinShare)
                likedAllowed = Math.round(share * (tail.size + 1)).toInt().coerceAtLeast(1)
            }
            // жанр последних maxSameGenreInRow треков, если он один
            val tail = seq.takeLast(cfg.maxSameGenreInRow).map { dominantGenre(it.meta) }
            genreRun = if (tail.size == cfg.maxSameGenreInRow && tail.all { it != null && it == tail[0] }) tail[0] else null
        }
    }

    /** Размер зазора между треками одного артиста на уровне ослабления [level]. */
    private fun gapFor(level: Int, base: Int): Int = when (level) {
        in 0..3 -> base
        4 -> (base + 1) / 2
        5 -> minOf(3, base)
        else -> 2
    }

    fun pick(
        pool: Collection<Candidate>,
        session: WaveSession,
        scorer: Scorer,
        seq: List<SeqItem>,
        now: Long,
        bucket: Int,
        queueSeedPicks: Map<String, Int> = emptyMap(),
        likedCap: Boolean = false,
    ): Pick? {
        val params = scorer.params
        val idx = Idx(seq, cfg, likedCap, session)
        for (level in 0..LAST_LEVEL) {
            var eligible = pool.filter { eligible(it, level, idx, session, scorer, now, bucket) }
            if (eligible.isEmpty()) continue
            // стиль, от которого пользователь в этой сессии уходит (несколько ранних пропусков похожего): не предлагаем, пока есть выбор
            // (мягкое предпочтение внутри уровня — уровни ослабления из-за него не растут)
            // чужое по контексту (чарты/главная/новинки/сезонные хиты без связи с тем, что слушают): тоже мягко, пока есть выбор —
            // жёсткое правило съедало бы кандидатов и толкало выбор на уровни ослабления (зазор артиста и т.п.)
            if (level < LAST_LEVEL) {
                val keep = eligible.filter { !scorer.isAlien(it) }
                if (keep.size >= MIN_AFTER_STYLE) eligible = keep
            }
            if (cfg.styleRejectBelow > 0.0 && !session.taste.isEmpty) {
                val keep = eligible.filter { scorer.styleScore(it.meta) > -cfg.styleRejectBelow }
                if (keep.size >= MIN_AFTER_STYLE) eligible = keep
            }
            if (session.safeModeLeft > 0) {
                val safe = eligible.filter { isSafe(it, session, now, bucket) }
                if (safe.isNotEmpty()) eligible = safe
            }
            return choose(eligible, level, session, scorer, seq, now, bucket, queueSeedPicks) ?: continue
        }
        return null
    }

    /** Диагностика: подходящие кандидаты на уровне [level] с их score (без шума). */
    internal fun eligibleForTest(pool: Collection<Candidate>, session: WaveSession, scorer: Scorer, seq: List<SeqItem>, now: Long, bucket: Int, level: Int): List<Pair<Candidate, Double>> {
        val idx = Idx(seq, cfg)
        return pool.filter { eligible(it, level, idx, session, scorer, now, bucket) }.map { it to scorer.score(it) }
    }

    /** Диагностика: почему кандидаты не подходят на уровне [level] (правило → число). */
    internal fun rejectStatsForTest(pool: Collection<Candidate>, session: WaveSession, scorer: Scorer, seq: List<SeqItem>, now: Long, bucket: Int, level: Int): Map<String, Int> {
        val idx = Idx(seq, cfg)
        return pool.groupingBy { rejectReason(it, level, idx, session, scorer, now, bucket) ?: "ok" }.eachCount()
    }

    private fun isSafe(c: Candidate, session: WaveSession, now: Long, bucket: Int): Boolean {
        val good = isLikedTrack(c) || profile.trackAffinity(c.videoId, now) > 0.3 || profile.artistAffinity(c.meta.artistKey, bucket, now) > 0.4
        if (!good) return false
        return session.skipped.none { Tags.cosine(c.meta.tags, it.tags) > cfg.skipClusterCosThreshold || it.artistKey == c.meta.artistKey }
    }

    /**
     * Лестница ослабления (чем выше уровень, тем меньше правил), в порядке убывания важности правил:
     * 0 — всё; 1 — без «жанр не >3 подряд» и «не два подряд из одного радио»; 2 — + без лимита нового;
     * 3 — + без зазора по альбому и «≤3 трека артиста в окне 30 / ≤N в длинном окне»; 4 — + зазор артиста вдвое меньше, без исключений «Незнакомого» по артисту;
     * 5 — + без фильтров языка/занятия, антиповтор только последних 10, зазор 3; 6 — антиповтор последних 3, зазор 2.
     * Баны и блокировки не ослабляются никогда.
     */
    private fun eligible(c: Candidate, level: Int, idx: Idx, session: WaveSession, scorer: Scorer, now: Long, bucket: Int): Boolean =
        rejectReason(c, level, idx, session, scorer, now, bucket) == null

    /** Первое нарушенное правило (null — кандидат подходит на уровне [level]). */
    private fun rejectReason(c: Candidate, level: Int, idx: Idx, session: WaveSession, scorer: Scorer, now: Long, bucket: Int): String? {
        val m = c.meta
        val params = scorer.params
        // всегда
        if (profile.isTrackBanned(m.videoId, m.normKey, now)) return "ban"
        if (profile.isArtistBanned(m.artistKey, now)) return "ban"
        if (session.blockedArtists.containsKey(m.artistKey)) return "blocked"
        // лайкнутые пользователем — меньшинство (иначе сотни импортированных лайков вытесняют незнакомое); не ослабляется уровнями:
        // нужен совсем другой путь (движок явно разрешает превышение, когда незнакомого взять негде)
        if (idx.likedCap && idx.likedInWindow + 1 > idx.likedAllowed && isLikedTrack(c)) return "likedCap"

        // язык / «без слов» / исключающие теги занятия
        if (level <= 4) {
            if (!scorer.languageOk(m)) return "lang"
            if (scorer.activityExcluded(m)) return "activity"
        }
        // после серии пропусков — исключаем кластер пропущенных
        if (level <= 4 && session.skipExclude.isNotEmpty()) {
            for (sk in session.skipExclude) {
                if (sk.artistKey == m.artistKey || Tags.cosine(m.tags, sk.tags) > cfg.skipSimilarRemoveCos) return "skipCluster"
            }
        }
        // антиповтор
        val seqPos = idx.videoPos[m.videoId] ?: idx.normPos[m.normKey]
        val last = profile.lastPlayedAt(m.videoId, m.normKey)
        when {
            level <= 4 -> {
                // положительно оценённые треки (лайк, дослушал) возвращаются через N треков сессии: на конечном каталоге
                // антиповторы иначе выкашивают лучшее; «Любимое» возвращает раньше, «Незнакомое» не возвращает вовсе
                // лайкнутое возвращается, только пока его оценка свежа (после смены вкуса старые лайки не навязываем)
                val aff = profile.trackAffinity(m.videoId, now)
                val positive = aff > cfg.returnAffinity || (isLikedTrack(c) && aff > cfg.returnAffinity * 0.5)
                val artistOk = !cfg.learn.returnNeedsArtistOk || session.sessionArtist(m.artistKey, cfg.sessionEvidenceLambda) >= 0.0
                val returnAfter = when {
                    !positive || !artistOk || params.discover -> null
                    params.character == WaveCharacter.FAVORITE -> cfg.favoriteReturnAfterTracks
                    else -> cfg.positiveReturnAfterTracks
                }
                if (returnAfter != null) {
                    if (seqPos != null && seqPos <= returnAfter) return "repeatPos"
                    if (seqPos == null && last != null && now - last < cfg.favoriteReturnAfterDays * DAY_MS) return "repeatDays"
                } else {
                    if (seqPos != null && seqPos <= cfg.recentTracksGap) return "repeatPos"
                    if (last != null && now - last < cfg.recentDays * DAY_MS) return "repeatDays"
                }
            }
            level == 5 -> if (seqPos != null && seqPos <= 10) return "repeat"
            else -> if (seqPos != null && seqPos <= 3) return "repeat"
        }
        // «Незнакомое»: артисты с ≥3 прослушиваний или лайком и треки с play_count > 0 исключаются
        if (params.discover) {
            if (level <= 4 && (profile.trackPlays(m.videoId) > 0 || isLikedTrack(c))) return "discover"
            if (level <= 3 && (profile.artistPlays(m.artistKey) >= cfg.discoverArtistMaxPlays || profile.artistLiked(m.artistKey))) return "discover"
        }
        // разнообразие артистов
        val gap = gapFor(level, params.artistGap)
        val ap = idx.artistPos[m.artistKey]
        if (ap != null && ap < gap) return "artistGap"
        if (level <= 2) {
            if ((idx.artistWindowCount[m.artistKey] ?: 0) + 1 > cfg.artistMaxInWindow) return "artist30"
            if ((idx.artistLongCount[m.artistKey] ?: 0) + 1 > cfg.artistMaxInLongWindow) return "artistLong"
            val alb = m.albumId
            if (alb != null) { val p = idx.albumPos[alb]; if (p != null && p < cfg.albumGap) return "album" }
        }
        if (level <= 1 && params.character == WaveCharacter.DEFAULT && isNew(c, session, scorer)) {
            // спецификация 2.4: не более 2 новых подряд — после первых coldStartTracks треков (пока всё «новое», правило бессмысленно);
            // доля нового в окне — после холодного старта или с трека newWindowRuleFromTrack (к концу холодного старта окно уже в норме)
            val maxNew = (cfg.newMaxShare * cfg.newWindow).toInt()
            val rowRuleOn = !params.coldStart || session.handedOut >= cfg.coldStartTracks
            val windowRuleOn = !params.coldStart || session.handedOut >= cfg.newWindowRuleFromTrack
            if ((rowRuleOn && idx.newInRow >= cfg.newMaxInRow) || (windowRuleOn && idx.newInWindow + 1 > maxNew)) return "new"
        }
        if (level == 0) {
            if (c.seedKey != null && c.seedKey == idx.lastSeedKey && c.source in RADIO_SOURCES) return "sameRadio"
            val g = dominantGenre(m)
            if (g != null && g == idx.genreRun) return "genreRun"
        }
        return null
    }

    private fun choose(
        eligible: List<Candidate>, level: Int, session: WaveSession, scorer: Scorer,
        seq: List<SeqItem>, now: Long, bucket: Int, queueSeedPicks: Map<String, Int>,
    ): Pick? {
        val params = scorer.params
        val cfgK = cfg.topK

        fun finish(c: Candidate, score: Double) = Pick(c, classify(c, bucket, now, scorer), score, isNew(c, session, scorer), level)

        // бусты после лайка: 2 трека из радио лайкнутого
        val boostKeys = session.boostSeeds.filter { it.remaining - (queueSeedPicks[it.seedKey] ?: 0) > 0 }.map { it.seedKey }.toSet()
        if (boostKeys.isNotEmpty()) {
            // кандидаты из радио трека-сида: по seedKey или по графу соседства (трек мог попасть в пул раньше из другого источника)
            val members = HashSet<String>()
            for (k in boostKeys) graph?.neighbours(k.substringAfter(':'), cfg.boostNeighbours)?.let { members += it }
            val pool = eligible.filter { it.seedKey in boostKeys || it.videoId in members }
            if (pool.isNotEmpty()) {
                // буст не должен навязывать плохие треки: лайк «случайного» трека не должен тянуть его кластер, если профиль против
                val all = eligible.map { scorer.score(it) }.sorted()
                val thr = all[((all.size - 1) * cfg.boostMinQuantile).toInt()]
                val good = pool.map { it to scorer.score(it) }.filter { it.second >= thr }
                if (good.isNotEmpty()) return sample(good, seq, params.temperature)?.let { finish(it.first, it.second) }
            }
        }
        // ε-исследование: убывает с уверенностью профиля
        val conf = (profile.totalEvents / cfg.matureEvents.toDouble()).coerceIn(0.0, 1.0)
        // профиль «не работает» (скользящая доля попаданий мала при зрелом профиле) — дрейф вкуса: больше исследования
        val failing = session.driftBoostLeft > 0 ||
            (session.outcomes >= cfg.failMinOutcomes && session.recentHit < cfg.failHitRate && profile.totalEvents >= cfg.coldStartEvents)
        val eps = if (failing) maxOf(cfg.epsilonFailing, cfg.epsilonMin) else maxOf(cfg.epsilonMin, cfg.epsilon * (1.0 - conf))
        if (random.nextDouble() < eps && eligible.size > 1) {
            val top = eligible.map { it to scorer.score(it) }.sortedByDescending { it.second }.take(cfg.epsilonPool)
            val (c, s) = top[random.nextInt(top.size)]
            return finish(c, s)
        }

        // seed-волна: смесь «радио seed / профиль»
        if (session.seedKey != null && session.seedBias > 0 && random.nextDouble() < cfg.seedMixShare * session.seedBias) {
            val pool = eligible.filter { it.seedKey == session.seedKey }
            if (pool.isNotEmpty()) return sample(pool.map { it to scorer.score(it) }, seq, params.temperature)?.let { finish(it.first, it.second) }
        }

        // оценки всех подходящих один раз; вес слота дополнительно зависит от качества лучших кандидатов класса
        // (если в классе остались только плохие треки, слот реже выбирается)
        val settingsOn = params.settings.activity != null || params.settings.mood != null || params.settings.language != null
        if (settingsOn) {
            // нейтраль для неразмеченных снижается, когда размеченных подходящих уже достаточно
            val good = eligible.count { scorer.settingMatch(it.meta) > 0.6 }
            scorer.neutralMatch = if (good >= cfg.settingKnownPoolMin) cfg.neutralSettingMatchRich else cfg.neutralSettingMatch
        } else scorer.neutralMatch = cfg.neutralSettingMatch
        // Thompson-шум по артистам: неопределённость аффинити тем больше, чем меньше артиста слушали
        val noise = HashMap<String, Double>()
        fun thompson(c: Candidate): Double = noise.getOrPut(c.meta.artistKey) {
            val sigma = cfg.thompsonScale / Math.sqrt(1.0 + profile.artistPlays(c.meta.artistKey)) * (1.0 - 0.5 * conf) * (if (failing) cfg.failExploreBoost else 1.0) * (if (settingsOn) cfg.settingsExploreFactor else 1.0)
            sigma * gauss()
        }
        val scored = eligible.map { it to scorer.score(it) + thompson(it) }
        val byClass = scored.groupBy { classify(it.first, bucket, now, scorer) }
        val quality = HashMap<SlotClass, Double>()
        for ((cl, list) in byClass) quality[cl] = list.map { it.second }.sortedDescending().take(3).average()
        val cls = chooseClass(byClass.keys, params.mix, session, seq, quality, settingsOn, if (failing) cfg.failExploreBoost else 1.0 - cfg.exploreMixDecay * conf)
        val r = sample(byClass.getValue(cls), seq, params.temperature) ?: return null
        return Pick(r.first, cls, r.second, isNew(r.first, session, scorer), level)
    }

    private fun gauss(): Double = Math.sqrt(-2.0 * Math.log(1.0 - random.nextDouble())) * Math.cos(2 * Math.PI * random.nextDouble())

    private fun chooseClass(present: Set<SlotClass>, mix: com.volna.music.wave.SlotMix, session: WaveSession, seq: List<SeqItem>, quality: Map<SlotClass, Double>, settingsOn: Boolean, exploreFactor: Double = 1.0): SlotClass {
        if (session.forcedFamiliar > 0 && SlotClass.FAMILIAR in present) return SlotClass.FAMILIAR
        if (session.forcedAdjacent > 0 && SlotClass.ADJACENT in present) return SlotClass.ADJACENT
        if (SlotClass.FAMILIAR in present && session.driftBoostLeft == 0 && anchorNeeded(session, seq)) return SlotClass.FAMILIAR
        val classes = present.toList()
        val best = quality.values.max()
        val ws = classes.map {
            val q = Math.exp(((quality[it] ?: best) - best) / cfg.classQualityTemp)
            // исследовательские слоты (новое/настроение/новинки/чарты) сокращаются с уверенностью профиля
            val explore = if (it == SlotClass.FAMILIAR || it == SlotClass.ADJACENT || settingsOn) 1.0 else exploreFactor
            mix.weight(it) * q * explore * (if (settingsOn && it == SlotClass.MOOD) cfg.settingMoodBoost else 1.0)
        }
        val total = ws.sum()
        if (total <= 0.0) return classes[random.nextInt(classes.size)]
        var r = random.nextDouble() * total
        for (i in classes.indices) { r -= ws[i]; if (r <= 0) return classes[i] }
        return classes.last()
    }

    /** «Любимый якорь»: в последних 8 треках не было знакомого — следующий слот familiar (не для «Незнакомого»). */
    private fun anchorNeeded(session: WaveSession, seq: List<SeqItem>): Boolean {
        if (session.settings.character == WaveCharacter.DISCOVER) return false
        if (seq.size < cfg.anchorWindow) return false
        return seq.takeLast(cfg.anchorWindow).none { it.cls == SlotClass.FAMILIAR }
    }

    /** top-K по score → MMR → softmax. Возвращает (кандидат, score). */
    private fun sample(scored: List<Pair<Candidate, Double>>, seq: List<SeqItem>, temperature: Double): Pair<Candidate, Double>? {
        if (scored.isEmpty()) return null
        val top = scored.sortedByDescending { it.second }.take(cfg.topK)
        val recent = seq.takeLast(cfg.mmrWindow)
        val adj = top.map { (c, s) ->
            var sim = 0.0
            for (r in recent) sim = maxOf(sim, Tags.cosine(c.meta.tags, r.meta.tags))
            s - cfg.mmrLambda * sim
        }
        val t = temperature.coerceAtLeast(0.01)
        val mx = adj.max()
        val ws = adj.map { exp((it - mx) / t) }
        var r = random.nextDouble() * ws.sum()
        for (i in ws.indices) { r -= ws[i]; if (r <= 0) return top[i] }
        return top.last()
    }

    companion object {
        const val LAST_LEVEL = 6
        /** Если после отсева «ушедшего» стиля остаётся меньше кандидатов, отсев не применяется (выбор не должен вырождаться). */
        const val MIN_AFTER_STYLE = 3
        val RADIO_SOURCES = setOf(CandSource.R_TRK, CandSource.R_ART, CandSource.SEED, CandSource.SIM_ART)

        fun dominantGenre(m: TrackMeta): String? =
            m.tags.filter { it.key.startsWith("genre:") && it.value >= 0.3f }.maxByOrNull { it.value }?.key
    }
}
