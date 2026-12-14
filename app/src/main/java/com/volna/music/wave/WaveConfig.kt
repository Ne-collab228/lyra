package com.volna.music.wave

import com.volna.music.domain.WaveActivity
import com.volna.music.domain.WaveCharacter
import com.volna.music.wave.core.CandSource

/**
 * Все настраиваемые параметры «Моей волны». Значения по умолчанию — из docs/research/wave.md (раздел 2).
 * Это стартовые гипотезы: подбираются на реальных данных, поэтому всё вынесено сюда.
 */
data class WaveConfig(
    // ───── 2.1 Сигналы ─────
    val wComplete: Double = 1.0,
    val wAlmost: Double = 0.3,
    val wNeutral: Double = -0.1,
    val wSkip: Double = -0.5,
    val wEarlySkip: Double = -0.8,
    val wLike: Double = 3.0,
    val wDislike: Double = -4.0,
    val wAddToPlaylist: Double = 2.0,
    val wSeedStart: Double = 1.0,
    val fComplete: Double = 0.85,
    val fAlmost: Double = 0.5,
    val fNeutral: Double = 0.25,
    val fSkip: Double = 0.08,
    val earlySkipMs: Long = 5_000,
    /** «Следующий» быстрее этого — случайное нажатие, вес 0. */
    val accidentalSkipMs: Long = 1_500,
    /** Пропуск лайкнутого/часто слушанного трека — вес × это. */
    val skipOfKnownFactor: Double = 0.3,
    val knownPlaysThreshold: Int = 3,
    /** Множитель за 2-й, 3-й и дальше подряд пропуск. */
    val skipStreakFactors: List<Double> = listOf(1.0, 1.2, 1.5),
    val skipFloor: Double = -1.2,
    /** Пропуски вне волны (альбом, плейлист) значат меньше. */
    val nonWaveSkipFactor: Double = 0.4,
    /** Пока событий < coldStartEvents — реакции на пропуски сильнее. */
    val coldLearningFactor: Double = 1.5,
    val discoverSkipFactor: Double = 0.5,
    val discoverLikeFactor: Double = 1.2,

    // ───── затухание (в днях) ─────
    val halfLifePosDays: Double = 45.0,
    val halfLifeNegDays: Double = 120.0,
    val halfLifeDislikeArtistDays: Double = 365.0,
    val sessionLambda: Double = 0.8,
    /** Нормализация аффинити: tanh(x / S). */
    val affinityScale: Double = 6.0,

    // ───── контексты ─────
    val ctxMinEvents: Int = 30,
    val ctxGlobalShare: Double = 0.7,

    // ───── дизлайк ─────
    /** Сырое изменение аффинити артиста при дизлайке трека (tanh(-6/6) ≈ -0.76). */
    val dislikeArtistRaw: Double = -6.0,
    val dislikeSessionArtistWeight: Double = 0.8,
    val dislikeTagFactor: Double = 2.0,
    /** После стольких дизлайков треков артиста он блокируется на banArtistDays. */
    val artistBanAfterDislikes: Int = 2,
    val banArtistDays: Int = 365,
    /** Сколько треков артиста, которому поставили дизлайк, не показываем в этой сессии. */
    val dislikedArtistSessionBlock: Int = 60,

    // ───── скоринг (2.4) ─────
    val aArt: Double = 1.0,
    val aTrk: Double = 0.6,
    val aTag: Double = 0.8,
    val aSess: Double = 0.9,
    val aSet: Double = 1.2,
    val aSrc: Double = 0.4,
    val aNov: Double = 0.7,
    val aFresh: Double = 0.2,
    val aSeed: Double = 1.0,
    /** Вес «соседства» по радио/related: кандидат из радио трека/артиста, которые пользователю нравятся (или нет). */
    val aSeedAff: Double = 0.8,
    /** Доля тегов артиста, переносимая на его неразмеченные треки. */
    val artistTagFactor: Double = 0.8,
    val remixPenalty: Double = 0.4,
    val livePenalty: Double = 0.6,
    val recentFavoritePenalty: Double = 0.5,
    val skipClusterCoef: Double = 0.3,
    val skipClusterCosThreshold: Double = 0.7,
    val skipSameArtistPenalty: Double = 0.5,
    val avoidTagPenalty: Double = 0.8,
    /** Слабая настройка-нейтраль для треков без тегов настроения/занятия. */
    val neutralSettingMatch: Double = 0.3,
    /** Нейтраль для неразмеченных, когда размеченных подходящих треков уже ≥ [settingKnownPoolMin]. */
    val neutralSettingMatchRich: Double = 0.1,
    val settingKnownPoolMin: Int = 12,
    /** При заданных занятии/настроении/языке доля слотов MOOD (треки из плейлистов категорий) умножается на это. */
    val settingMoodBoost: Double = 4.0,
    /** Вес слота умножается на exp((качество класса − лучшее качество) / classQualityTemp); качество — среднее score топ-3 класса. */
    val classQualityTemp: Double = 0.5,
    /** Тег из исключающих для занятия с весом выше этого — трек исключается (в спецификации 0.5; наши веса тегов мельче). */
    val activityExcludeMin: Double = 0.2,
    val tagWeightMoodPl: Double = 0.6,
    val tagWeightKeyword: Double = 0.3,
    val tagWeightRadioProp: Double = 0.5,
    val tagWeightScript: Double = 0.6,
    val tagWeightScriptForeign: Double = 0.4,
    val tagWeightArtistLang: Double = 0.7,

    // ───── выбор трека ─────
    val topK: Int = 15,
    /** ε-исследование убывает с уверенностью профиля: ε = max(epsilonMin, epsilon·(1 − totalEvents/matureEvents)). */
    val epsilon: Double = 0.12,
    val epsilonPool: Int = 40,
    val mmrLambda: Double = 0.35,
    val mmrWindow: Int = 5,
    val artistGapDefault: Int = 8,
    val artistGapDiscover: Int = 25,
    val artistMaxInWindow: Int = 3,
    val artistWindow: Int = 30,
    /** Не более [artistMaxInLongWindow] треков одного артиста в окне [artistLongWindow] (доля самого частого артиста ≤ 7%). */
    val artistLongWindow: Int = 50,
    val artistMaxInLongWindow: Int = 99,
    val albumGap: Int = 15,
    val recentTracksGap: Int = 200,
    val recentDays: Int = 7,
    val favoriteReturnAfterTracks: Int = 50,
    val favoriteReturnAfterDays: Int = 3,
    val newWindow: Int = 20,
    val newMaxShare: Double = 0.3,
    val newMaxInRow: Int = 2,
    /** С какого трека сессии действует лимит доли нового в окне, даже если профиль ещё «холодный». */
    val newWindowRuleFromTrack: Int = 10_000,
    val anchorWindow: Int = 8,
    val anchorAffinity: Double = 0.5,
    val familiarAffinity: Double = 0.4,
    val adjacentAffinity: Double = 0.1,
    val discoverArtistMaxPlays: Int = 3,
    val maxSameGenreInRow: Int = 3,
    val duplicateTitleDedupe: Boolean = true,

    // ───── онлайн-адаптация (2.5) ─────
    val queueSize: Int = 10,
    val minBuffer: Int = 40,
    val rebuildEvery: Int = 5,
    val srcBoostStep: Double = 0.1,
    val srcBoostMax: Double = 0.5,
    val likeRadioTracks: Int = 2,
    val skipSimilarRemoveCos: Double = 0.75,
    /** На сколько треков блокируются артисты двух подряд пропущенных треков. */
    val skipArtistBlockTracks: Int = 10,
    val skipStreakTemperatureBump: Double = 0.1,
    val avoidTagsTtlTracks: Int = 20,
    val avoidTagsCount: Int = 2,
    val directionChangeStreak: Int = 3,
    val safeModeStreak: Int = 5,
    val safeModeTracks: Int = 5,
    val safeModeTemperature: Double = 0.2,
    val changeDirectionOtherCos: Double = 0.3,
    val seedForcedTracks: Int = 3,
    val seedMixShare: Double = 0.5,
    val seedBiasDecayPerTrack: Double = 0.05,
    val shakeNoveltyBonus: Double = 0.2,
    val shakeBonusTracks: Int = 10,
    val sessionVecKeepNegative: Boolean = true,

    // ───── холодный старт (2.7) ─────
    val coldStartEvents: Int = 50,
    val matureEvents: Int = 200,
    val coldStartArtistBoost: Double = 3.0,
    val coldStartTracks: Int = 15,
    val coldStartTemperature: Double = 0.5,
    val importLikeAgeDays: Int = 14,
    val importHistoryWeight: Double = 0.5,
    val importHistoryLimit: Int = 200,
    val importLikedLimit: Int = 300,
    /** Повторный импорт раньше этого интервала — no-op (импорт вызывается при каждом открытии приложения). */
    val importMinIntervalMs: Long = 60_000,
    /** Полная сверка лайков (все страницы, снятие снятых в YouTube) — не чаще, чем раз в столько минут. */
    val importFullSyncMinutes: Int = 360,
    val importLibraryArtistWeight: Double = 1.0,

    // ───── кандидаты (2.3) ─────
    val poolMax: Int = 700,
    val candidateTtlDays: Int = 7,
    val refillTimeoutMs: Long = 12_000,
    val refillRadioSeeds: Int = 3,
    val refillArtistSeeds: Int = 2,
    /** Артистов за подкачку при холодном старте с выбранными на онбординге любимыми. */
    val refillColdArtistSeeds: Int = 5,
    val refillSimilarArtists: Int = 2,
    val refillMoodPlaylists: Int = 2,
    val refillNewAlbums: Int = 3,
    val seedRefetchMinutes: Int = 360,
    val sourceBackoffMinutes: Int = 10,
    /** Повторы источника кандидатов при сбое сети (не для гостя) и пауза перед повтором. */
    val sourceRetries: Int = 1,
    val sourceRetryDelayMs: Long = 700,
    /** Сколько ждёт start() первого сетевого пополнения, если «не лайкнутых» кандидатов мало. */
    val startRefillWaitMs: Long = 2_500,
    /** Общий потолок ожидания старта (мс): дальше — что есть в пуле, включая лайкнутые. */
    val startMaxWaitMs: Long = 9_000,
    /** Сколько незнакомых (не лайкнутых) кандидатов должно быть в пуле, чтобы start() не ждал сеть. */
    val startUnfamiliarMin: Int = 15,
    /** Лайкнутые треки пользователя: не больше [likedMaxShare] в скользящем окне [likedShareWindow] (кроме «Любимого»). */
    val likedMaxShare: Double = 0.30,
    val likedShareWindow: Int = 10,
    val moodCategoryTtlDays: Int = 3,
    val radioPropMinTagged: Int = 3,
    val minPoolForHardFilters: Int = 12,
    val startReturnCount: Int = 2,
    val playedHistoryLimit: Int = 100,
    val eventRetentionDays: Int = 400,

    // ───── офлайн ─────
    val offlinePoolMax: Int = 2_000,

    // ───── прочее ─────
    /** Доверие к источнику (0..1) по характеру: A_src · SourcePrior. */
    val sourcePriors: Map<WaveCharacter, Map<CandSource, Double>> = defaultSourcePriors,
    /** Параметры обучения (граф радио, затухание по событиям, исследование) — отдельным классом из-за лимита JVM на число аргументов. */
    val learn: WaveLearning = WaveLearning(),
) {
    val halfLifePosEvents get() = learn.halfLifePosEvents
    val halfLifeNegEvents get() = learn.halfLifeNegEvents
    val posCap get() = learn.posCap
    val aGraph get() = learn.aGraph
    val graphRankTau get() = learn.graphRankTau
    val graphCoMember get() = learn.graphCoMember
    val graphScale get() = learn.graphScale
    val graphTrackScale get() = learn.graphTrackScale
    val graphSessionBoost get() = learn.graphSessionBoost
    val radioGraphMaxSeeds get() = learn.radioGraphMaxSeeds
    val radioGraphTtlDays get() = learn.radioGraphTtlDays
    val aSessArt get() = learn.aSessArt
    val sessionEvidenceLambda get() = learn.sessionEvidenceLambda
    val sessionEvidenceScale get() = learn.sessionEvidenceScale
    val failedSeedMinSkips get() = learn.failedSeedMinSkips
    val failedSeedRate get() = learn.failedSeedRate
    val failedSeedPenalty get() = learn.failedSeedPenalty
    val epsilonMin get() = learn.epsilonMin
    val thompsonScale get() = learn.thompsonScale
    val positiveReturnAfterTracks get() = learn.positiveReturnAfterTracks
    val returnAffinity get() = learn.returnAffinity
    val graphHalfLifeEvents get() = learn.graphHalfLifeEvents
    val skipPosShrink get() = learn.skipPosShrink
    val adjacentGraph get() = learn.adjacentGraph
    val exploreMixDecay get() = learn.exploreMixDecay
    val familiarGraph get() = learn.familiarGraph
    val failMinOutcomes get() = learn.failMinOutcomes
    val settingsHistoryFactor get() = learn.settingsHistoryFactor
    val settingsExploreFactor get() = learn.settingsExploreFactor
    val graphSettingsFactor get() = learn.graphSettingsFactor
    val boostNeighbours get() = learn.boostNeighbours
    val boostMinQuantile get() = learn.boostMinQuantile
    val failHitRate get() = learn.failHitRate
    val epsilonFailing get() = learn.epsilonFailing
    val failExploreBoost get() = learn.failExploreBoost
    val outcomeAlpha get() = learn.outcomeAlpha
    val aStyle get() = learn.aStyle
    val aStylePos get() = learn.aStylePos
    val styleScale get() = learn.styleScale
    val styleLambda get() = learn.styleLambda
    val styleLambdaNeg get() = learn.styleLambdaNeg
    val styleNeighbourGain get() = learn.styleNeighbourGain
    val styleCarry get() = learn.styleCarry
    val styleSkipBoost get() = learn.styleSkipBoost
    val likedSkipShareDrop get() = learn.likedSkipShareDrop
    val likedSkipWindow get() = learn.likedSkipWindow
    val likedMinShare get() = learn.likedMinShare
    val styleExploreMinWeight get() = learn.styleExploreMinWeight
    val exploreCategory get() = learn.exploreCategory
    val stylePivotThreshold get() = learn.stylePivotThreshold
    val stylePivotGap get() = learn.stylePivotGap
    val pivotCategories get() = learn.pivotCategories
    val styleCapPos get() = learn.styleCapPos
    val styleCapNeg get() = learn.styleCapNeg
    val confirmArtistWeight get() = learn.confirmArtistWeight
    val styleRejectBelow get() = learn.styleRejectBelow
    val styleKnownAbove get() = learn.styleKnownAbove
    val styleCompleteGain get() = learn.styleCompleteGain
    val stylePopularFactor get() = learn.stylePopularFactor
    val styleSettingsFactor get() = learn.styleSettingsFactor
    val ctxWindow get() = learn.ctxWindow
    val ctxFailWindow get() = learn.ctxFailWindow
    val ctxFailSkips get() = learn.ctxFailSkips
    val ctxFailFactor get() = learn.ctxFailFactor
    val ctxFullAfter get() = learn.ctxFullAfter
    val ctxSeedStrength get() = learn.ctxSeedStrength
    val ctxProfileStrength get() = learn.ctxProfileStrength
    val ctxAnchorMinWeight get() = learn.ctxAnchorMinWeight
    val ctxProfileArtists get() = learn.ctxProfileArtists
    val closenessGraph get() = learn.closenessGraph
    val closenessAffinity get() = learn.closenessAffinity
    val closenessGenre get() = learn.closenessGenre
    val closenessStyle get() = learn.closenessStyle
    val closenessFree get() = learn.closenessFree
    val alienMinStrength get() = learn.alienMinStrength
    val alienCloseness get() = learn.alienCloseness
    val aAlien get() = learn.aAlien

    fun characterParams(c: WaveCharacter): CharacterParams = when (c) {
        WaveCharacter.FAVORITE -> CharacterParams(
            noveltyTarget = 0.10, temperature = 0.25,
            mix = SlotMix(familiar = .70, adjacent = .15, novel = .05, mood = .05, new = .05, chart = 0.0),
        )
        WaveCharacter.DISCOVER -> CharacterParams(
            noveltyTarget = 1.00, temperature = 0.60,
            mix = SlotMix(familiar = .05, adjacent = .10, novel = .45, mood = .25, new = .15, chart = 0.0),
        )
        WaveCharacter.POPULAR -> CharacterParams(
            noveltyTarget = 0.30, temperature = 0.35,
            mix = SlotMix(familiar = .20, adjacent = .10, novel = .10, mood = .10, new = .10, chart = .40),
            tagFactor = 0.7,
        )
        WaveCharacter.DEFAULT -> CharacterParams(
            noveltyTarget = 0.35, temperature = 0.35,
            mix = SlotMix(familiar = .50, adjacent = .20, novel = .10, mood = .08, new = .08, chart = .04),
        )
    }

    /** Смесь слотов для первых [coldStartTracks] треков при пустом профиле (2.7.3). */
    val coldStartMix: SlotMix get() = SlotMix(familiar = .35, adjacent = .25, novel = .25, mood = .07, new = 0.0, chart = .08)

    fun activityProfile(a: WaveActivity?): ActivityProfile? = when (a) {
        null -> null
        WaveActivity.WAKE_UP -> ActivityProfile(
            tags = mapOf("act:wake_up" to 1.0, "mood:calm" to 0.5, "mood:happy" to 0.5),
            excluded = setOf("mood:sad"), energyStart = 0.4, energyEnd = 0.7, rampTracks = 10,
        )
        WaveActivity.ROAD -> ActivityProfile(
            tags = mapOf("act:road" to 1.0, "mood:happy" to 0.5, "mood:energetic" to 0.5),
            energyStart = 0.6, energyEnd = 0.6, temperature = 0.3,
        )
        WaveActivity.WORK -> ActivityProfile(
            tags = mapOf("act:work" to 1.0, "vocal:instrumental" to 0.4),
            energyStart = 0.35, energyEnd = 0.35, noveltyFactor = 0.7,
        )
        WaveActivity.WORKOUT -> ActivityProfile(
            tags = mapOf("act:workout" to 1.0, "mood:energetic" to 0.8),
            excluded = setOf("mood:calm", "mood:sad"), energyStart = 0.85, energyEnd = 0.85, temperature = 0.35,
        )
        WaveActivity.SLEEP -> ActivityProfile(
            tags = mapOf("act:sleep" to 1.0, "mood:calm" to 0.8, "vocal:instrumental" to 0.5),
            excluded = setOf("mood:energetic"), energyStart = 0.15, energyEnd = 0.05, rampTracks = 10, excludeExplicit = true,
        )
    }
}

/** Доли слотов по классам кандидатов (таблица 2.3). Нормируются при использовании. */
data class SlotMix(
    val familiar: Double, val adjacent: Double, val novel: Double,
    val mood: Double, val new: Double, val chart: Double,
) {
    fun weight(c: SlotClass): Double = when (c) {
        SlotClass.FAMILIAR -> familiar
        SlotClass.ADJACENT -> adjacent
        SlotClass.NOVEL -> novel
        SlotClass.MOOD -> mood
        SlotClass.NEW -> new
        SlotClass.CHART -> chart
    }
}

enum class SlotClass { FAMILIAR, ADJACENT, NOVEL, MOOD, NEW, CHART }

data class CharacterParams(
    val noveltyTarget: Double,
    val temperature: Double,
    val mix: SlotMix,
    /** Множитель A_tag (Популярное ограничивает личным вкусом ×0.7). */
    val tagFactor: Double = 1.0,
)

data class ActivityProfile(
    val tags: Map<String, Double>,
    val excluded: Set<String> = emptySet(),
    val energyStart: Double,
    val energyEnd: Double,
    val rampTracks: Int = 1,
    val temperature: Double? = null,
    val noveltyFactor: Double = 1.0,
    val excludeExplicit: Boolean = false,
)

private val defaultSourcePriors: Map<WaveCharacter, Map<CandSource, Double>> = mapOf(
    WaveCharacter.FAVORITE to mapOf(
        CandSource.LIB to 1.0, CandSource.R_TRK to 0.8, CandSource.R_ART to 0.6, CandSource.HOME to 0.5, CandSource.SEED to 0.6,
        CandSource.SIM_ART to 0.2, CandSource.MOOD to 0.2, CandSource.NEW to 0.2, CandSource.CHART to 0.1,
    ),
    WaveCharacter.DISCOVER to mapOf(
        CandSource.SIM_ART to 1.0, CandSource.MOOD to 0.7, CandSource.NEW to 0.7, CandSource.R_TRK to 0.5, CandSource.R_ART to 0.4,
        CandSource.HOME to 0.4, CandSource.CHART to 0.3, CandSource.LIB to 0.0, CandSource.SEED to 0.6,
    ),
    WaveCharacter.POPULAR to mapOf(
        CandSource.CHART to 1.0, CandSource.HOME to 0.6, CandSource.NEW to 0.5, CandSource.R_TRK to 0.5, CandSource.R_ART to 0.4,
        CandSource.LIB to 0.4, CandSource.SIM_ART to 0.4, CandSource.MOOD to 0.4, CandSource.SEED to 0.6,
    ),
    WaveCharacter.DEFAULT to mapOf(
        CandSource.LIB to 0.8, CandSource.R_TRK to 0.7, CandSource.R_ART to 0.6, CandSource.HOME to 0.6, CandSource.SEED to 0.7,
        CandSource.SIM_ART to 0.4, CandSource.MOOD to 0.4, CandSource.NEW to 0.4, CandSource.CHART to 0.3,
    ),
)

/**
 * Обучение «Моей волны» поверх спецификации: граф соседства из радио YouTube (item-item), затухание по числу событий,
 * сессионная память, исследование (ε, убывающий с уверенностью, и Thompson-шум по артистам), возврат любимого.
 */
data class WaveLearning(
    /** Затухание по числу событий (полувремя в событиях профиля), перемножается с временным: за минуты симуляции время ничего не значит. */
    val halfLifePosEvents: Double = 120.0,
    val halfLifeNegEvents: Double = 240.0,
    /** Потолок положительной части ячейки: без него аффинити насыщается (tanh) и профиль не может «переучиться». */
    val posCap: Double = 12.0,
    /** Вес графа радио (item-item): Σ по оценённым трекам вес ребра × оценка трека. */
    val aGraph: Double = 1.5,
    /** Дисконт ребра по рангу в радио: exp(−rank / tau). */
    val graphRankTau: Double = 15.0,
    /** Вес «со-членства»: оценённый трек в том же радио, что и кандидат. */
    val graphCoMember: Double = 0.35,
    /** Нормировка суммы графа: tanh(Σ / scale). */
    val graphScale: Double = 1.0,
    /** Оценка трека для графа: tanh(raw / scale). */
    val graphTrackScale: Double = 2.0,
    /** Вклад свежей сессионной оценки трека в оценку для графа. */
    val graphSessionBoost: Double = 1.0,
    val radioGraphMaxSeeds: Int = 800,
    val radioGraphTtlDays: Int = 30,
    /** Сессионное аффинити артиста (затухание по событиям): вес, λ на событие, масштаб. */
    val aSessArt: Double = 0.8,
    val sessionEvidenceLambda: Double = 0.93,
    val sessionEvidenceScale: Double = 2.0,
    /** «Провалившийся» seed: ≥ N пропусков и доля пропусков ≥ rate среди оценённых его треков. */
    val failedSeedMinSkips: Int = 2,
    val failedSeedRate: Double = 0.75,
    val failedSeedPenalty: Double = 0.8,
    val epsilonMin: Double = 0.02,
    /** Thompson-шум по артистам: σ = thompsonScale / √(1 + прослушиваний артиста), затухает с уверенностью. */
    val thompsonScale: Double = 0.35,
    /** Лайкнутый трек в «Умном/Популярном» может вернуться через столько треков сессии. */
    val positiveReturnAfterTracks: Int = 20,
    /** Порог аффинити трека (кроме лайка), с которого он может вернуться. */
    val returnAffinity: Double = 0.3,
    /** Полураспад оценки трека в графе радио, в событиях профиля (свежесть важнее давности). */
    val graphHalfLifeEvents: Double = 40.0,
    /** Пропуск уменьшает положительную часть аффинити артиста: pos /= 1 + k·|w| (0 — выключено). */
    val skipPosShrink: Double = 1.5,
    /** Порог оценки графа, с которого кандидат (сосед понравившегося) относится к «смежным». */
    val adjacentGraph: Double = 0.3,
    /** Доля, на которую при полной уверенности профиля сокращаются исследовательские слоты смеси (novel/mood/new/chart). */
    val exploreMixDecay: Double = 0.0,
    /** Порог оценки графа, с которого предсказанно-любимый кандидат считается «знакомым» слотом. */
    val familiarGraph: Double = 9.0,
    /** «Профиль не работает»: скользящая доля попаданий (EMA, alpha) < failHitRate после ≥ failMinOutcomes треков → больше исследования. */
    /** Буст радио после лайка/смены направления действует, только если трек в верхней доле скоров допустимых (квантиль). */
    val boostMinQuantile: Double = 0.5,
    /** Множитель веса аффинити артиста при заданных настроении/занятии/языке. */
    val settingsHistoryFactor: Double = 0.2,
    /** Множитель Thompson-шума при заданных настроении/занятии/языке: пользователь явно сказал, чего хочет. */
    val settingsExploreFactor: Double = 0.3,
    /** Множитель веса графа при заданных настроении/занятии/языке. */
    val graphSettingsFactor: Double = 0.15,
    /** Сколько ближайших соседей по радио трека считаются «его радио» для буста после лайка. */
    val boostNeighbours: Int = 15,
    val failMinOutcomes: Int = 8,
    val failHitRate: Double = 0.3,
    val outcomeAlpha: Double = 0.15,
    val epsilonFailing: Double = 0.25,
    val failExploreBoost: Double = 2.0,
    /** Детектор смены вкуса (CUSUM по исходам знакомых/смежных выборов): доля попаданий «после смены», порог, мин. исходов. */
    val changeRate: Double = 0.15,
    val changeThreshold: Double = 3.5,
    val changeMinOutcomes: Int = 12,
    val changeRefractory: Int = 12,
    val changeBaseAlpha: Double = 0.05,
    val changeBaseMin: Double = 0.35,
    val changeBaseMax: Double = 0.75,
    /** Реакция на смену вкуса: забывание накопленного (pos и neg ×), треков режима «больше исследования». */
    val changeForget: Double = 0.2,
    val changeBoostTracks: Int = 15,
    /** Порог «подозрения» (CUSUM) и забывание на каждый промах при подозрении (1.0 — выключено). */
    val changeSuspect: Double = 1.5,
    val changeSuspectForget: Double = 1.0,
    val suspectExplore: Boolean = true,
    /** Лайкнутое/дослушанное возвращается, только если по его артисту в сессии нет свежих пропусков. */
    val returnNeedsArtistOk: Boolean = true,
    /**
     * Сессионная модель вкуса по стилю ([com.volna.music.wave.core.SessionTaste]): вес в скоринге, масштаб tanh,
     * затухание на событие, вклад «соседних артистов» (граф радио) относительно тегов, доля переноса в следующую сессию.
     */
    val aStyle: Double = 4.0,
    /** Вес положительной части стиля (дослушивание/лайк похожего). */
    val aStylePos: Double = 2.5,
    val styleScale: Double = 3.0,
    val styleLambda: Double = 0.93,
    /** Затухание отрицательных весов стиля на событие (медленнее положительных). */
    val styleLambdaNeg: Double = 0.93,
    val styleNeighbourGain: Double = 3.0,
    val styleCarry: Double = 0.25,
    /** Вес сессионного пропуска «знакомого» трека не ослабляется (в профиле — ×[WaveConfig.skipOfKnownFactor]). */
    val styleSkipBoost: Double = 1.0,
    /** Ранний пропуск лайкнутого трека в сессии: на столько снижается доля лайкнутых (за каждый в последних [likedSkipWindow] лайкнутых). */
    val likedSkipShareDrop: Double = 0.12,
    val likedSkipWindow: Int = 12,
    val likedMinShare: Double = 0.05,
    /** Жанр с сессионным весом ниже −этого не подмешивается в «исследовательские» категории; одна категория подкачки — исследовательская. */
    val styleExploreMinWeight: Double = 0.8,
    val exploreCategory: Boolean = true,
    /** Негативная реакция на стиль (вес стиля трека ниже −этого после пропуска) запускает подкачку «других жанров»; не чаще раза в [stylePivotGap] треков. */
    val stylePivotThreshold: Double = 0.3,
    val stylePivotGap: Int = 3,
    /** Сколько категорий «других жанров» подкачивается при развороте стиля. */
    val pivotCategories: Int = 3,
    /** Потолки накопления весов стиля (плюс / минус): минус больше — пропуски перевешивают дослушивания. */
    val styleCapPos: Double = 2.0,
    val styleCapNeg: Double = 4.0,
    /** Вес события (дослушал/лайк), с которого артист считается подтверждённым в сессии и перестаёт быть «новым». */
    val confirmArtistWeight: Double = 0.6,
    /** Кандидаты со сессионным стилем ниже −этого не берутся на уровнях ослабления 0..3 (0 — выключено). */
    val styleRejectBelow: Double = 1.2,
    /** Кандидат со сессионным стилем выше этого не считается «новым» (сосед подтверждённых артистов); 0 — выключено. */
    val styleKnownAbove: Double = 1.0,
    /** Вес дослушивания в сессионной модели стиля = вес события × это. */
    val styleCompleteGain: Double = 1.0,
    /** Множитель веса сессионного стиля в «Популярном». */
    val stylePopularFactor: Double = 0.25,
    /** Множитель сессионного стиля при заданных настроении/занятии/языке: явный запрос важнее выученного стиля. */
    val styleSettingsFactor: Double = 0.5,
    /**
     * Близость к контексту сессии: кандидаты из чартов/«Главной»/настроений/новинок (источники без привязки к контексту) и сезонные хиты
     * проходят проверку сходства с сессионным вкусом и профилем, когда контекст сильный.
     * Сила контекста = max(дослушанные в сессии / [ctxFullAfter], seed [ctxSeedStrength], зрелость профиля × [ctxProfileStrength]).
     */
    val ctxWindow: Int = 12,
    /** Контекст «не работает»: пропущено ≥ [ctxFailSkips] из последних [ctxFailWindow] оценённых → сила контекста × [ctxFailFactor]. */
    val ctxFailWindow: Int = 4,
    val ctxFailSkips: Int = 3,
    val ctxFailFactor: Double = 0.3,
    val ctxFullAfter: Double = 3.0,
    val ctxSeedStrength: Double = 0.7,
    val ctxProfileStrength: Double = 0.7,
    /** Артист сессии с положительным весом не ниже этого — «якорь» контекста; плюс столько лучших артистов профиля. */
    val ctxAnchorMinWeight: Double = 0.6,
    val ctxProfileArtists: Int = 8,
    /** Значение сигнала, при котором близость = 1: оценка графа, аффинити артиста, косинус жанровых тегов. */
    val closenessGraph: Double = 0.3,
    val closenessAffinity: Double = 0.3,
    val closenessGenre: Double = 0.5,
    /** Положительный сессионный стиль (squash 0..1), при котором близость = 1. */
    val closenessStyle: Double = 0.5,
    /** Близость, с которой штраф за отдалённость снимается полностью. */
    val closenessFree: Double = 0.5,
    /** Фильтр «чужого» работает при силе контекста не ниже этого (слабый контекст — холодный старт: чарты допустимы). */
    val alienMinStrength: Double = 0.5,
    /** Кандидат из «свободного» источника с близостью ниже этого отсекается (уровни ослабления 0..3). */
    val alienCloseness: Double = 0.15,
    /** Вес мягкого штрафа за отдалённость (× сила контекста). */
    val aAlien: Double = 1.5,
)
