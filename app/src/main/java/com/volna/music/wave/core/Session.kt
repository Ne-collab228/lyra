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
        boostSeeds.clear(); seedForced.clear()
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
    }
}
