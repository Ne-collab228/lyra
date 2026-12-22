package com.volna.music.wave

import com.volna.music.domain.WaveCharacter
import com.volna.music.wave.core.StreamKind

/**
 * Параметры волны «как радио» (19.12): волна собирается из нескольких радио-потоков YouTube Music
 * (радио плейлиста «Мне нравится», радио лайкнутых и недавно дослушанных треков, любимых артистов),
 * а наш алгоритм только выбирает поток и трек внутри потока (разнообразие, без повторов, вкус сессии).
 */
data class RadioConfig(
    // ───── смесь потоков ─────
    /** Сколько первых подходящих треков потока рассматривается при выборе (порядок YouTube важен). */
    val window: Int = 8,
    /** Штраф за позицию в окне потока: score −= positionPenalty · pos. */
    val positionPenalty: Double = 0.05,
    /** Температура softmax внутри окна потока. */
    val temperature: Double = 0.12,
    /** Вероятность взять трек из «подогретого» потока (после лайка), если он доступен. */
    val boostProb: Double = 0.85,
    /** Сколько ближайших выборов подогревает лайк. */
    val likeBoostPicks: Int = 2,
    /** Три выбора подряд из одного потока — вес потока × это (чередование потоков). */
    val sameStreamRunFactor: Double = 0.25,

    // ───── обратная связь потоков ─────
    /** Априор: вес потока = (prior + good) / (prior + bad), в пределах [minFactor, maxFactor]. */
    val feedbackPrior: Double = 2.0,
    val minFactor: Double = 0.05,
    val maxFactor: Double = 3.0,
    val goodComplete: Double = 1.0,
    val goodLike: Double = 2.5,
    val badEarlySkip: Double = 1.0,
    val badSkip: Double = 0.5,
    /** Пропуск знакомого (лайк/часто слушал) — «не сейчас», поток почти не штрафуется. */
    val badKnownSkipFactor: Double = 0.3,
    val badDislike: Double = 3.0,
    /** Поток без недавних попаданий (good < muteGoodBelow) и с таким «минусом» — направление отброшено (поток заглушён). */
    val muteBad: Double = 2.4,
    val muteGoodBelow: Double = 0.5,
    /** Затухание обратной связи потока на каждый новый исход (0.8 — пять исходов назад весят треть). */
    val feedbackDecay: Double = 0.8,

    // ───── набор потоков ─────
    val maxLikedStreams: Int = 6,
    val maxRecentStreams: Int = 6,
    val maxArtistStreams: Int = 3,
    /** Сколько радио лайков открывать на старте (самые свежие лайки + случайные из свежих). */
    val startLikedStreams: Int = 3,
    /** Из скольких самых свежих лайков выбираются сиды радио. */
    val likedSeedPool: Int = 40,
    /** Радио недавно дослушанных (вне текущей сессии) — не старше стольких часов. */
    val recentCompletedHours: Int = 72,
    val startRecentStreams: Int = 2,
    /** Поток пополняется продолжением, когда подходящих в нём меньше этого. */
    val continueBelow: Int = 4,
    /** Сколько продолжений (страниц) запрашивать у одного потока. */
    val maxContinuations: Int = 4,
    /** Радио с хотя бы столькими треками, где в стиле меньше [continueMinInStyle], не продолжаем (продолжение уходит от сида ещё дальше). */
    val continueMinItems: Int = 20,
    val continueMinInStyle: Int = 3,
    /** Не больше стольких продолжений радио одновременно. */
    val maxContinuationsInFlight: Int = 3,
    /** Исчерпанное радио лайка сменяется радио другого лайка не чаще раза в столько треков (экономия запросов). */
    val reseedEvery: Int = 2,
    /** Сколько подходящих кандидатов во всех потоках держать (меньше — открываем новые сиды). */
    val minAvailable: Int = 25,
    /** В запасе должно быть разных артистов не меньше стольких зазоров артиста. */
    val supplyArtistGaps: Double = 1.6,
    /** Кэш списков радио в Room: моложе — поток восстанавливается без сети (быстрый старт). */
    val cacheFreshHours: Int = 12,

    // ───── старт ─────
    /** Старт ждёт первый ответивший поток не дольше этого (остальные догружаются в фоне). */
    val startWaitMs: Long = 4_000,
    /** Таймаут одного запроса потока. */
    val fetchTimeoutMs: Long = 10_000,
    /** Бэкофф потока после ошибки. */
    val streamBackoffMs: Long = 5 * 60_000L,

    // ───── повторы ─────
    /** Лайкнутый трек возвращается не раньше, чем через столько часов. */
    val likedRepeatHours: Int = 12,
    /** Дослушанный (нелайкнутый) трек — не раньше, чем через столько часов. */
    val playedRepeatHours: Int = 72,
    /** Пропущенный и ни разу не дослушанный трек — не раньше, чем через столько дней. */
    val skippedRepeatDays: Int = 30,

    // ───── разнообразие ─────
    val artistGapDefault: Int = 8,
    val artistGapDiscover: Int = 25,
    val artistMaxInWindow: Int = 3,
    val artistWindow: Int = 30,
    /** Сколько несыгранных треков в личных потоках нужно, чтобы чарты/«Главная» проходили фильтр близости. */
    val personalMinAvailable: Int = 30,
    /** Поток дослушанного, родившийся во время разведки, весит больше: так волна быстро идёт за новым вкусом. */
    val exploreBornImportance: Double = 2.0,
    /** При разведке личные потоки, которые сейчас проваливаются, теряют вес (× это) — профиль при этом не трогаем. */
    val exploreFailingImportance: Double = 0.4,
    val albumGap: Int = 15,
    /** Доля лайкнутых в последних [likedWindow] выданных: не больше likedCap(character). */
    val likedWindow: Int = 10,
    val mmrWindow: Int = 3,
    val mmrLambda: Double = 0.15,

    // ───── «мой ли это стиль» (StyleIndex: согласие радио между собой) ─────
    /** Сколько первых треков радио — свидетельство о стиле (дальше выдача уходит от сида). */
    val styleListSize: Int = 50,
    /** Сколько радио (в т.ч. прошлых дней из базы) помнить как свидетельства. */
    val styleMaxLists: Int = 150,
    /** Сколько первых треков каждого радио читать из базы при старте (и так хранится только [styleListSize]). */
    val styleLoadRanks: Int = 60,
    /** core считается, если хотя бы в одном радио нашлось столько других лайков (иначе все радио равны). */
    val styleMinHits: Int = 2,
    /** core радио = доля лайков в нём / (styleCoreFull · доля в лучших трёх радио), не больше 1. */
    val styleCoreFull: Double = 0.6,
    /** …или, если лайков нашлось не меньше стольких, доля / [styleTasteShare]: второй, менее «дружный» вкус — тоже вкус. */
    val styleTasteHits: Int = 3,
    val styleTasteShare: Double = 0.05,
    /** Вес радио «Мне нравится» как свидетельства: оно смешивает все вкусы сразу. */
    val styleMixWeight: Double = 0.5,
    /** В чужом радио есть не сам трек, а его артист — слабее. */
    val styleArtistWeight: Double = 0.6,
    /** О стиле судим, когда радио (не считая «Мне нравится») не меньше стольких… */
    val styleMinRadios: Int = 3,
    /** …и хотя бы такая доля их треков подтверждена другими радио. */
    val styleMinAgreement: Double = 0.15,
    /** Незнакомому треку нужно свидетельств не меньше этого (≈ его артист есть в ещё одном радио с хорошим core)… */
    val styleMinEvidence: Double = 0.5,
    /** …и не меньше этой доли от «типично своих» треков того же радио. Уровни 0–1; на уровне 2 — половина, на 3 — без проверки. */
    val styleTypicalShare: Double = 0.35,
    /** Нижняя граница веса радио с низким core (чужого вкусу) при выборе потока. */
    val styleCoreFloor: Double = 0.1,
    /** Артист с такой аффинити — «свой», стиль его треков не проверяем. */
    val styleArtistAffinity: Double = 0.35,
    /** Пока судить рано (мало радио), берём только первые столько треков радио — они ближе всего к сиду. */
    val styleBlindHead: Int = 12,

    // ───── вкус сессии и долгий профиль в переранжировании ─────
    val aSupport: Double = 0.15,
    val supportCap: Int = 4,
    val aArtist: Double = 0.5,
    val aSessionArtist: Double = 0.6,
    val aTrack: Double = 0.3,
    val skippedBeforePenalty: Double = 0.6,
    val aSetting: Double = 1.2,
    /** Два ранних пропуска артиста в сессии — артист скрыт на столько треков. */
    val artistSkipBlockAfter: Int = 2,
    val artistSkipBlockTracks: Int = 15,

    // ───── «не к месту» (чарты/новинки/настроения) ─────
    /** Аффинити артиста, с которого кандидат из чартов/новинок/настроений считается «близким». */
    val contextArtistAffinity: Double = 0.2,
    /** Плейлисты «Настроений» по жанру близки, если аффинити этого жанра у пользователя не ниже этого. */
    val contextGenreAffinity: Double = 0.2,
    /** Кандидат из чартов близок, если он есть хотя бы в стольких положительных радио-потоках (одно радио — слабый признак). */
    val contextMinSupport: Int = 2,

    // ───── «профиль не работает» ─────
    /** Если из последних [failWindow] оценённых треков личных потоков попаданий ≤ [failMaxHits] — разведка. */
    val failWindow: Int = 8,
    val failMinOutcomes: Int = 5,
    val failMaxHits: Int = 1,
    val exploreTracks: Int = 10,
    val exploreContextFactor: Double = 6.0,
) {
    /** Базовые веса видов потоков по характеру волны (нормируются при выборе). */
    fun kindBase(character: WaveCharacter, kind: StreamKind): Double = when (character) {
        WaveCharacter.DEFAULT -> when (kind) {
            StreamKind.SEED -> 2.5; StreamKind.LIKED_MIX -> 1.0; StreamKind.LIKED -> 1.0; StreamKind.RECENT -> 1.2
            StreamKind.ARTIST -> 0.35; StreamKind.LIBRARY -> 0.35; StreamKind.CONTEXT -> 0.08; StreamKind.OFFLINE -> 1.0
        }
        WaveCharacter.FAVORITE -> when (kind) {
            StreamKind.SEED -> 2.5; StreamKind.LIKED_MIX -> 1.4; StreamKind.LIKED -> 1.0; StreamKind.RECENT -> 0.5
            StreamKind.ARTIST -> 0.15; StreamKind.LIBRARY -> 0.9; StreamKind.CONTEXT -> 0.0; StreamKind.OFFLINE -> 1.0
        }
        WaveCharacter.DISCOVER -> when (kind) {
            StreamKind.SEED -> 2.5; StreamKind.LIKED_MIX -> 0.8; StreamKind.LIKED -> 0.8; StreamKind.RECENT -> 1.2
            StreamKind.ARTIST -> 0.3; StreamKind.LIBRARY -> 0.0; StreamKind.CONTEXT -> 0.15; StreamKind.OFFLINE -> 1.0
        }
        WaveCharacter.POPULAR -> when (kind) {
            StreamKind.SEED -> 2.5; StreamKind.LIKED_MIX -> 0.5; StreamKind.LIKED -> 0.5; StreamKind.RECENT -> 0.8
            StreamKind.ARTIST -> 0.2; StreamKind.LIBRARY -> 0.2; StreamKind.CONTEXT -> 1.6; StreamKind.OFFLINE -> 1.0
        }
    }

    /** Сколько лайкнутых треков допустимо в окне [likedWindow]. */
    fun likedCap(character: WaveCharacter): Int = when (character) {
        WaveCharacter.DEFAULT -> 3
        WaveCharacter.FAVORITE -> 6
        WaveCharacter.DISCOVER -> 0
        WaveCharacter.POPULAR -> 3
    }
}
