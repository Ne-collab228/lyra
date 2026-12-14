package com.volna.music.wave.core

import com.volna.music.domain.WaveSeed
import com.volna.music.domain.WaveSettings

enum class Outcome { PENDING, COMPLETED, SKIPPED }

/** Элемент последовательности выданных плееру треков (для разнообразия, MMR и антиповторов). */
data class SeqItem(
    val meta: TrackMeta,
    val cls: SlotClass?,
    val isNew: Boolean,
    val seedKey: String?,
    val source: CandSource?,
    var outcome: Outcome = Outcome.PENDING,
    /** Уровень ослабления ограничений, на котором выбран трек (0 — без ослаблений). */
    val level: Int = 0,
    /** Лайкнутый пользователем трек (на момент выбора): доля таких в окне ограничена ([com.volna.music.wave.WaveConfig.likedMaxShare]). */
    val liked: Boolean = false,
) {
    val videoId get() = meta.videoId
}

typealias SlotClass = com.volna.music.wave.SlotClass

data class SkipRecord(val tags: Map<String, Float>, val artistKey: String, val atCount: Int)

class BoostSeed(val seedKey: String, var remaining: Int)

/** Состояние текущей сессии волны (2.5). Изменяется только под мьютексом движка. */
class WaveSession(
    val id: String,
    var seed: WaveSeed,
    var settings: WaveSettings,
    val startedAt: Long,
    styleCapPos: Double = 2.0,
    styleCapNeg: Double = 4.0,
) {
    /** «Куда идём»: λ-затухание по числу треков, со знаком (минус — «от чего уходим»). */
    val sessionVec = HashMap<String, Float>()
    val skipped = ArrayDeque<SkipRecord>()
    val avoidTags = HashMap<String, Int>()
    val srcBoost = HashMap<CandSource, Double>()
    val sequence = ArrayList<SeqItem>()
    val blockedArtists = HashMap<String, Int>()
    /** Кластер двух последних пропущенных: после серии пропусков его треки в очередь не попадают. */
    val skipExclude = ArrayList<SkipRecord>()
    val boostSeeds = ArrayList<BoostSeed>()
    /** Сессионная модель вкуса по стилю (теги + соседние артисты): быстрое обучение на пропусках/дослушиваниях. */
    /** Артисты, которых пользователь в этой сессии подтвердил (дослушал/лайкнул) и не отверг пропуском. */
    val confirmedArtists = HashSet<String>()
    val taste = SessionTaste(styleCapPos, styleCapNeg)
    /** Исходы недавних лайкнутых треков сессии (true — пропущен): доля лайкнутых в волне падает после их пропусков. */
    val likedOutcomes = ArrayDeque<Boolean>()

    /** Допустимая доля лайкнутых в скользящем окне: базовая − [drop] за каждый пропуск лайкнутого среди последних лайкнутых, но не меньше [minShare]. */
    fun likedShare(base: Double, drop: Double, minShare: Double): Double =
        (base - drop * likedOutcomes.count { it }).coerceAtLeast(minShare)
    /** Номер выдачи, на котором последний раз запускалась подкачка «других жанров» из-за негативной реакции на стиль. */
    var lastPivotAt = -1000

    /** Сессионные оценки с затуханием по числу событий (быстрая память: «что нравится прямо сейчас»). */
    private class Ev(var w: Double, var at: Int)
    private val trackEv = HashMap<String, Ev>()
    private val artistEv = HashMap<String, Ev>()
    private var evIdx = 0
    /** Статистика seed'ов сессии: (дослушано/лайкнуто, пропущено) по seedKey выданных треков. */
    val seedStats = HashMap<String, IntArray>()

    fun addEvidence(videoId: String, artistKey: String, w: Double, lambda: Double) {
        evIdx++
        for ((m, k) in listOf(trackEv to videoId, artistEv to artistKey)) {
            val e = m.getOrPut(k) { Ev(0.0, evIdx) }
            e.w = e.w * Math.pow(lambda, (evIdx - e.at).toDouble()) + w
            e.at = evIdx
        }
    }

    private fun read(m: HashMap<String, Ev>, k: String, lambda: Double): Double {
        val e = m[k] ?: return 0.0
        return e.w * Math.pow(lambda, (evIdx - e.at).toDouble())
    }
    fun sessionTrack(videoId: String, lambda: Double) = read(trackEv, videoId, lambda)
    fun sessionArtist(artistKey: String, lambda: Double) = read(artistEv, artistKey, lambda)

    /** «Провалившийся» seed сессии: треки из него в основном пропускают. */
    fun isFailedSeed(seedKey: String, minSkips: Int, rate: Double): Boolean {
        val st = seedStats[seedKey] ?: return false
        return st[1] >= minSkips && st[1].toDouble() / (st[0] + st[1]) >= rate
    }

    fun noteSeedOutcome(seedKey: String?, good: Boolean) {
        if (seedKey == null) return
        val a = seedStats.getOrPut(seedKey) { IntArray(2) }
        if (good) a[0]++ else a[1]++
    }

    /** Скользящая доля попаданий (дослушал/лайк = 1, пропуск = 0) и число оценённых треков: сигнал «профиль не работает». */
    var recentHit = 0.5
        private set
    var outcomes = 0
        private set
    /** После мягкого забывания счётчик сбрасывается: повторный триггер — только после новой серии оценок. */
    fun resetOutcomes() { recentHit = 0.5; outcomes = 0 }
    /** Смена вкуса: сессионные оценки и статистика сидов устарели. */
    fun clearEvidence() { trackEv.clear(); artistEv.clear(); seedStats.clear() }
    fun noteOutcome(hit: Boolean, alpha: Double) { recentHit += alpha * ((if (hit) 1.0 else 0.0) - recentHit); outcomes++ }

    /**
     * Детектор смены вкуса (Bernoulli CUSUM) по исходам «эксплуатационных» выборов (знакомое/смежное — то, что модель
     * считала хорошим): нулевая гипотеза — долгосрочная доля попаданий таких выборов [exploitRate], альтернатива — [changeRate].
     * Статистика растёт на промахах и падает на попаданиях; порог → смена вкуса.
     */
    var exploitRate = 0.5
        private set
    var exploitN = 0
        private set
    var cusum = 0.0
        private set
    /** Сколько треков ещё действует режим «после смены вкуса» (больше исследования, без якорей старого). */
    var driftBoostLeft = 0
    var driftDetections = 0
    /** Подкачка «разведки» других жанров при подозрении на смену вкуса (одна на эпизод подозрения). */
    var exploreRefillDone = false
    var exploreGenres = false
    private var refractory = 0

    /** Учесть исход эксплуатационного выбора; true — сработал детектор смены вкуса. */
    fun noteExploitOutcome(hit: Boolean, cfg: com.volna.music.wave.WaveLearning): Boolean {
        val p0 = exploitRate.coerceIn(cfg.changeBaseMin, cfg.changeBaseMax)
        val q = cfg.changeRate
        val llr = if (hit) Math.log(q / p0) else Math.log((1 - q) / (1 - p0))
        cusum = maxOf(0.0, cusum + llr)
        exploitN++
        if (refractory > 0) refractory--
        // долгосрочная база обновляется только вне подозрения на смену (иначе она «съедает» сам сдвиг)
        if (cusum < cfg.changeThreshold / 2) exploitRate += cfg.changeBaseAlpha * ((if (hit) 1.0 else 0.0) - exploitRate)
        if (cusum >= cfg.changeThreshold && exploitN >= cfg.changeMinOutcomes && refractory == 0) {
            cusum = 0.0; refractory = cfg.changeRefractory; driftDetections++
            return true
        }
        return false
    }

    var skipStreak = 0
    var temperatureBump = 0.0
    var handedOut = 0
    var tracksSinceRebuild = 0
    var seedKey: String? = null
    var seedBias = 0.0
    var forcedFamiliar = 0
    var forcedAdjacent = 0
    var safeModeLeft = 0
    var noveltyBonus = 0.0
    var noveltyBonusLeft = 0
    /** Принудительные первые треки (seed и его ближайшие). */
    val seedForced = ArrayDeque<String>()
    var coldStartMixLeft = 0

    fun resetDirection() {
        sessionVec.clear(); skipped.clear(); skipExclude.clear(); avoidTags.clear(); srcBoost.clear()
        skipStreak = 0; temperatureBump = 0.0; seedBias = 0.0; forcedFamiliar = 0; forcedAdjacent = 0; safeModeLeft = 0
        boostSeeds.clear(); seedForced.clear(); taste.clear(); likedOutcomes.clear(); confirmedArtists.clear()
        trackEv.clear(); artistEv.clear(); seedStats.clear(); outcomes = 0
    }

    /** λ-затухание сессионного вектора и добавление вклада трека. */
    fun updateVec(lambda: Double, tags: Map<String, Float>, w: Double) {
        val it = sessionVec.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val v = (e.value * lambda).toFloat()
            if (kotlin.math.abs(v) < 0.005f) it.remove() else e.setValue(v)
        }
        for ((t, tw) in tags) {
            val nv = (sessionVec[t] ?: 0f) + (w * tw).toFloat()
            sessionVec[t] = nv
        }
    }

    /** Шаг «по треку»: уменьшает TTL штрафных тегов и блокировок артистов. */
    fun tickTrack() {
        val a = avoidTags.entries.iterator()
        while (a.hasNext()) { val e = a.next(); if (e.value <= 1) a.remove() else e.setValue(e.value - 1) }
        val b = blockedArtists.entries.iterator()
        while (b.hasNext()) { val e = b.next(); if (e.value <= 1) b.remove() else e.setValue(e.value - 1) }
        if (noveltyBonusLeft > 0) { noveltyBonusLeft--; if (noveltyBonusLeft == 0) noveltyBonus = 0.0 }
        if (coldStartMixLeft > 0) coldStartMixLeft--
        if (driftBoostLeft > 0) driftBoostLeft--
    }
}
