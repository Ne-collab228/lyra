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
) {
    fun isLikedTrack(c: Candidate): Boolean = profile.isLiked(c.videoId) || c.meta.track.likeStatus == LikeStatus.LIKE

    fun isNew(c: Candidate): Boolean {
        val m = c.meta
        return profile.trackPlays(m.videoId) == 0 && !isLikedTrack(c) &&
            profile.artistPlays(m.artistKey) <= 1 && !profile.artistLiked(m.artistKey)
    }

    /** Тип слота кандидата: знакомое по аффинити, иначе по источнику (чарты/новинки/настроения) или «смежное/новое». */
    fun classify(c: Candidate, bucket: Int, now: Long): SlotClass {
        val m = c.meta
        val aff = profile.artistAffinity(m.artistKey, bucket, now)
        if (isLikedTrack(c) || aff > cfg.familiarAffinity || profile.trackAffinity(m.videoId, now) > 0.3) return SlotClass.FAMILIAR
        return when (c.source) {
            CandSource.CHART -> SlotClass.CHART
            CandSource.NEW -> SlotClass.NEW
            CandSource.MOOD -> SlotClass.MOOD
            else -> if (aff > cfg.adjacentAffinity || (c.source == CandSource.R_ART && profile.artistPlays(m.artistKey) > 0)) SlotClass.ADJACENT else SlotClass.NOVEL
        }
    }

    private class Idx(seq: List<SeqItem>, cfg: WaveConfig) {
        val artistPos = HashMap<String, Int>()
        val artistWindowCount = HashMap<String, Int>()
        val albumPos = HashMap<String, Int>()
        val videoPos = HashMap<String, Int>()
        val normPos = HashMap<String, Int>()
        var newInRow = 0
        var newInWindow = 0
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
                if (it.isNew) { if (pos <= cfg.newWindow - 1) newInWindow++; if (rowOpen) newInRow++ } else rowOpen = false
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
    ): Pick? {
        val params = scorer.params
        val idx = Idx(seq, cfg)
        for (level in 0..LAST_LEVEL) {
            var eligible = pool.filter { eligible(it, level, idx, session, scorer, now, bucket) }
            if (eligible.isEmpty()) continue
            if (session.safeModeLeft > 0) {
                val safe = eligible.filter { isSafe(it, session, now, bucket) }
                if (safe.isNotEmpty()) eligible = safe
            }
            return choose(eligible, level, session, scorer, seq, now, bucket, queueSeedPicks) ?: continue
        }
        return null
    }

    private fun isSafe(c: Candidate, session: WaveSession, now: Long, bucket: Int): Boolean {
        val good = isLikedTrack(c) || profile.trackAffinity(c.videoId, now) > 0.3 || profile.artistAffinity(c.meta.artistKey, bucket, now) > 0.4
        if (!good) return false
        return session.skipped.none { Tags.cosine(c.meta.tags, it.tags) > cfg.skipClusterCosThreshold || it.artistKey == c.meta.artistKey }
    }

    /**
     * Лестница ослабления (чем выше уровень, тем меньше правил), в порядке убывания важности правил:
     * 0 — всё; 1 — без «жанр не >3 подряд» и «не два подряд из одного радио»; 2 — + без лимита нового;
     * 3 — + без зазора по альбому и «≤3 артиста в окне»; 4 — + зазор артиста вдвое меньше, без исключений «Незнакомого» по артисту;
     * 5 — + без фильтров языка/занятия, антиповтор только последних 10, зазор 3; 6 — антиповтор последних 3, зазор 2.
     * Баны и блокировки не ослабляются никогда.
     */
    private fun eligible(c: Candidate, level: Int, idx: Idx, session: WaveSession, scorer: Scorer, now: Long, bucket: Int): Boolean {
        val m = c.meta
        val params = scorer.params
        // всегда
        if (profile.isTrackBanned(m.videoId, m.normKey, now)) return false
        if (profile.isArtistBanned(m.artistKey, now)) return false
        if (session.blockedArtists.containsKey(m.artistKey)) return false

        // язык / «без слов» / исключающие теги занятия
        if (level <= 4) {
            if (!scorer.languageOk(m)) return false
            if (scorer.activityExcluded(m)) return false
        }
        // после серии пропусков — исключаем кластер пропущенных
        if (level <= 4 && session.skipExclude.isNotEmpty()) {
            for (sk in session.skipExclude) {
                if (sk.artistKey == m.artistKey || Tags.cosine(m.tags, sk.tags) > cfg.skipSimilarRemoveCos) return false
            }
        }
        // антиповтор
        val seqPos = idx.videoPos[m.videoId] ?: idx.normPos[m.normKey]
        val last = profile.lastPlayedAt(m.videoId, m.normKey)
        when {
            level <= 4 -> {
                val returning = params.character == WaveCharacter.FAVORITE &&
                    (isLikedTrack(c) || profile.trackAffinity(m.videoId, now) > 0.3)
                if (returning) {
                    if (seqPos != null && seqPos <= cfg.favoriteReturnAfterTracks) return false
                    if (last != null && now - last < cfg.favoriteReturnAfterDays * DAY_MS) return false
                } else {
                    if (seqPos != null && seqPos <= cfg.recentTracksGap) return false
                    if (last != null && now - last < cfg.recentDays * DAY_MS) return false
                }
            }
            level == 5 -> if (seqPos != null && seqPos <= 10) return false
            else -> if (seqPos != null && seqPos <= 3) return false
        }
        // «Незнакомое»: артисты с ≥3 прослушиваний или лайком и треки с play_count > 0 исключаются
        if (params.discover) {
            if (level <= 4 && (profile.trackPlays(m.videoId) > 0 || isLikedTrack(c))) return false
            if (level <= 3 && (profile.artistPlays(m.artistKey) >= cfg.discoverArtistMaxPlays || profile.artistLiked(m.artistKey))) return false
        }
        // разнообразие артистов
        val gap = gapFor(level, params.artistGap)
        val ap = idx.artistPos[m.artistKey]
        if (ap != null && ap < gap) return false
        if (level <= 2) {
            if ((idx.artistWindowCount[m.artistKey] ?: 0) + 1 > cfg.artistMaxInWindow) return false
            val alb = m.albumId
            if (alb != null) { val p = idx.albumPos[alb]; if (p != null && p < cfg.albumGap) return false }
        }
        if (level <= 1 && params.character == WaveCharacter.DEFAULT && !params.coldStart && isNew(c)) {
            val maxNew = (cfg.newMaxShare * cfg.newWindow).toInt()
            if (idx.newInWindow + 1 > maxNew || idx.newInRow >= cfg.newMaxInRow) return false
        }
        if (level == 0) {
            if (c.seedKey != null && c.seedKey == idx.lastSeedKey && c.source in RADIO_SOURCES) return false
            val g = dominantGenre(m)
            if (g != null && g == idx.genreRun) return false
        }
        return true
    }

    private fun choose(
        eligible: List<Candidate>, level: Int, session: WaveSession, scorer: Scorer,
        seq: List<SeqItem>, now: Long, bucket: Int, queueSeedPicks: Map<String, Int>,
    ): Pick? {
        val params = scorer.params
        val cfgK = cfg.topK

        fun finish(c: Candidate, score: Double) = Pick(c, classify(c, bucket, now), score, isNew(c), level)

        // ε-исследование
        if (random.nextDouble() < cfg.epsilon && eligible.size > 1) {
            val top = eligible.map { it to scorer.score(it) }.sortedByDescending { it.second }.take(cfg.epsilonPool)
            val (c, s) = top[random.nextInt(top.size)]
            return finish(c, s)
        }

        // бусты после лайка: 2 трека из радио лайкнутого
        val boostKeys = session.boostSeeds.filter { it.remaining - (queueSeedPicks[it.seedKey] ?: 0) > 0 }.map { it.seedKey }.toSet()
        if (boostKeys.isNotEmpty()) {
            val pool = eligible.filter { it.seedKey in boostKeys }
            if (pool.isNotEmpty()) return sample(pool.map { it to scorer.score(it) }, seq, params.temperature)?.let { finish(it.first, it.second) }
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
        val scored = eligible.map { it to scorer.score(it) }
        val byClass = scored.groupBy { classify(it.first, bucket, now) }
        val quality = HashMap<SlotClass, Double>()
        for ((cl, list) in byClass) quality[cl] = list.map { it.second }.sortedDescending().take(3).average()
        val cls = chooseClass(byClass.keys, params.mix, session, seq, quality, settingsOn)
        val r = sample(byClass.getValue(cls), seq, params.temperature) ?: return null
        return Pick(r.first, cls, r.second, isNew(r.first), level)
    }

    private fun chooseClass(present: Set<SlotClass>, mix: com.volna.music.wave.SlotMix, session: WaveSession, seq: List<SeqItem>, quality: Map<SlotClass, Double>, settingsOn: Boolean): SlotClass {
        if (session.forcedFamiliar > 0 && SlotClass.FAMILIAR in present) return SlotClass.FAMILIAR
        if (session.forcedAdjacent > 0 && SlotClass.ADJACENT in present) return SlotClass.ADJACENT
        if (SlotClass.FAMILIAR in present && anchorNeeded(session, seq)) return SlotClass.FAMILIAR
        val classes = present.toList()
        val best = quality.values.max()
        val ws = classes.map {
            val q = Math.exp(((quality[it] ?: best) - best) / cfg.classQualityTemp)
            mix.weight(it) * q * (if (settingsOn && it == SlotClass.MOOD) cfg.settingMoodBoost else 1.0)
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
        val RADIO_SOURCES = setOf(CandSource.R_TRK, CandSource.R_ART, CandSource.SEED, CandSource.SIM_ART)

        fun dominantGenre(m: TrackMeta): String? =
            m.tags.filter { it.key.startsWith("genre:") && it.value >= 0.3f }.maxByOrNull { it.value }?.key
    }
}
