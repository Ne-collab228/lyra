package com.volna.music.wave.core

import com.volna.music.wave.RadioConfig
import kotlin.math.exp
import kotlin.random.Random

/**
 * Вид радио-потока волны. Ключ потока: `prefix` или `prefix:id` (например `lik:<videoId>`, `art:<artistId>`, `ctx:chart`).
 */
enum class StreamKind(val prefix: String, val label: String) {
    /** Явный старт волны «от» трека/артиста/альбома/плейлиста. */
    SEED("seed", "волна от"),
    /** Радио плейлиста «Мне нравится» (коллаборативная выдача YouTube по всем лайкам). */
    LIKED_MIX("lmx", "радио «Мне нравится»"),
    /** Радио лайкнутого трека. */
    LIKED("lik", "радио лайка"),
    /** Радио недавно дослушанного трека. */
    RECENT("rec", "радио дослушанного"),
    /** Радио любимого артиста. */
    ARTIST("art", "радио артиста"),
    /** Сами лайкнутые треки (знакомое). */
    LIBRARY("lib", "мои лайки"),
    /** Чарты, новинки, «Главная», настроения: малая доля и только близкое к контексту. */
    CONTEXT("ctx", "чарты/новинки/настроения"),
    /** Скачанное (без сети). */
    OFFLINE("off", "скачанное");

    fun key(id: String? = null) = if (id == null) prefix else "$prefix:$id"

    /** Личные потоки: их провал означает «профиль не работает» (провал чартов — нет). */
    val personal: Boolean get() = this != CONTEXT

    companion object {
        fun ofKey(key: String?): StreamKind? {
            if (key == null) return null
            val p = key.substringBefore(':')
            return entries.firstOrNull { it.prefix == p }
        }
    }
}

/**
 * Один радио-поток: треки в порядке выдачи YouTube, продолжение (continuation) и обратная связь пользователя.
 * Изменяется только под мьютексом движка.
 */
class RadioStream(
    val key: String,
    val kind: StreamKind,
    /** videoId трека-сида или id артиста; null — поток без сида (радио лайков, чарты). */
    val anchorId: String?,
    var title: String,
    /** Номер выданного трека сессии, когда поток появился (свежие потоки «дослушанного» весят больше). */
    val bornAt: Int,
) {
    val items = ArrayList<Candidate>()
    private val ids = HashSet<String>()
    var continuation: String? = null
    var continuations = 0
    var fetchedAtMs = 0L
    var fetching = false
    /** Идущий запрос — продолжение (а не первая страница). */
    var fetchingContinuation = false
    /** Радио получено (из сети или из кэша): только такое может считаться «потраченным»; не загрузившееся из-за сети — нет. */
    val loaded: Boolean get() = fetches > 0 || items.isNotEmpty()
    var fetches = 0
    var lastError: String? = null
    var lastFetchMs = 0L
    var downUntilMs = 0L
    /** Положительные/отрицательные исходы треков этого потока в сессии (с весами). */
    var good = 0.0
    var bad = 0.0
    var served = 0
    /** Сколько ближайших выборов отдать этому потоку (после лайка). */
    var boostLeft = 0
    /** Направление отброшено: провал потока (пропуски без единого попадания) или дизлайк сида/артиста. */
    var muted = false
    /** Заглушён дизлайком (сида или артиста): не оживает даже при нехватке треков. */
    var mutedByDislike = false
    /**
     * Направление выбрал сам пользователь прямо сейчас (лайк в этой волне или дослушанное в разведке):
     * пока поток не проваливается, стиль его треков не сверяется с прежними лайками — вкус может меняться.
     */
    var trusted = false
    /** Множитель важности (лайк сида → больше веса его радио). */
    var importance = 1.0

    /** Добавить треки в конец (порядок выдачи сохраняется); возвращает число новых. */
    fun addAll(list: List<Candidate>): Int {
        var n = 0
        for (c in list) {
            if (c.videoId == anchorId && kind != StreamKind.SEED) continue
            if (!ids.add(c.videoId)) continue
            items += c.copy(seedKey = key, seedOrder = items.size)
            n++
        }
        return n
    }

    operator fun contains(videoId: String) = videoId in ids

    fun remove(pred: (Candidate) -> Boolean) {
        val it = items.iterator()
        while (it.hasNext()) { val c = it.next(); if (pred(c)) { it.remove(); ids.remove(c.videoId) } }
    }

    /** Вес по обратной связи: (prior + good) / (prior + bad). */
    fun factor(cfg: RadioConfig): Double =
        if (muted) 0.0 else ((cfg.feedbackPrior + good) / (cfg.feedbackPrior + bad)).coerceIn(cfg.minFactor, cfg.maxFactor) * importance

    /** «Положительный» поток: по нему не было больше провалов, чем попаданий. */
    fun positive(): Boolean = !muted && good >= bad

    /** Исходы с затуханием: важно, как поток работает сейчас, а не час назад. */
    fun noteGood(w: Double, cfg: RadioConfig) { good = good * cfg.feedbackDecay + w; bad *= cfg.feedbackDecay }

    fun noteBad(w: Double, cfg: RadioConfig) {
        good *= cfg.feedbackDecay
        bad = bad * cfg.feedbackDecay + w
        if (good < cfg.muteGoodBelow && bad >= cfg.muteBad) muted = true
    }

    override fun toString() = "$key(${items.size}, +${"%.1f".format(good)}/-${"%.1f".format(bad)}${if (muted) ", заглушён" else ""})"
}

/**
 * Выбор очередного трека из набора потоков: сначала вид потока (веса по характеру волны × обратная связь),
 * затем поток внутри вида, затем трек из первых [RadioConfig.window] подходящих треков потока
 * (порядок YouTube + переранжирование правилами). Жёсткие правила ([Rules.hardOk]) не ослабляются никогда;
 * мягкие ([Rules.softReject]) ослабляются по уровням 0..[MAX_LEVEL], если иначе выбрать нечего.
 */
class RadioMixer(private val cfg: RadioConfig, private val random: Random) {
    data class Choice(val stream: RadioStream, val cand: Candidate, val level: Int, val score: Double)

    interface Rules {
        /** Жёсткий фильтр (дизлайки, баны, повторы, язык/занятие, «не к месту»): не ослабляется. */
        fun hardOk(c: Candidate, s: RadioStream): Boolean
        /** Мягкие правила разнообразия; null — подходит на уровне [level]. */
        fun softReject(c: Candidate, s: RadioStream, level: Int): String?
        /** Переранжирование внутри окна потока (без штрафа за позицию — его добавляет миксер). */
        fun score(c: Candidate, s: RadioStream): Double
        /** Вес вида потока (характер волны, разведка, seed). */
        fun kindWeight(kind: StreamKind): Double
        /**
         * Вес потока внутри вида (обратная связь, свежесть, настройки); ≤ 0 — поток не участвует.
         * На уровнях ≥ 2 заглушённые провалом потоки участвуют с минимальным весом: волна не должна замолчать.
         */
        fun streamWeight(s: RadioStream, level: Int = 0): Double
    }

    /** Окна подходящих треков потоков на уровне [level] (для диагностики и выбора). */
    fun windows(streams: Collection<RadioStream>, rules: Rules, level: Int): List<Pair<RadioStream, List<Pair<Candidate, Double>>>> {
        val out = ArrayList<Pair<RadioStream, List<Pair<Candidate, Double>>>>()
        for (s in streams) {
            if (rules.streamWeight(s, level) <= 0.0) continue
            val window = ArrayList<Pair<Candidate, Double>>()
            var pos = 0
            for (c in s.items) {
                if (!rules.hardOk(c, s)) continue
                val p = pos++
                if (rules.softReject(c, s, level) != null) continue
                window += c to (rules.score(c, s) - cfg.positionPenalty * p)
                if (window.size >= cfg.window) break
            }
            if (window.isNotEmpty()) out += s to window
        }
        return out
    }

    fun pick(streams: Collection<RadioStream>, rules: Rules, recentStreamKeys: List<String?>, maxLevel: Int = MAX_LEVEL): Choice? {
        for (level in 0..maxLevel.coerceIn(0, MAX_LEVEL)) {
            val avail = windows(streams, rules, level)
            if (avail.isEmpty()) continue
            val boosted = avail.filter { it.first.boostLeft > 0 }
            val chosen = if (boosted.isNotEmpty() && random.nextDouble() < cfg.boostProb) boosted.maxBy { rules.streamWeight(it.first, level) }
            else chooseStream(avail, rules, recentStreamKeys, level) ?: continue
            val (c, sc) = softmax(chosen.second) ?: continue
            return Choice(chosen.first, c, level, sc)
        }
        return null
    }

    private fun chooseStream(
        avail: List<Pair<RadioStream, List<Pair<Candidate, Double>>>>, rules: Rules, recent: List<String?>, level: Int,
    ): Pair<RadioStream, List<Pair<Candidate, Double>>>? {
        val run = recent.size >= 2 && recent[recent.size - 1] != null && recent[recent.size - 1] == recent[recent.size - 2]
        fun sw(s: RadioStream): Double = rules.streamWeight(s, level) * (if (run && s.key == recent.last()) cfg.sameStreamRunFactor else 1.0)
        val byKind = avail.groupBy { it.first.kind }
        val kinds = byKind.keys.toList()
        val kw = kinds.map { k ->
            val list = byKind.getValue(k)
            rules.kindWeight(k) * list.map { sw(it.first) }.average()
        }
        val kind = sample(kinds, kw) ?: return null
        val list = byKind.getValue(kind)
        return sample(list, list.map { sw(it.first) })
    }

    private fun <T> sample(items: List<T>, weights: List<Double>): T? {
        val total = weights.sumOf { maxOf(0.0, it) }
        if (items.isEmpty() || total <= 0.0) return null
        var r = random.nextDouble() * total
        for (i in items.indices) { r -= maxOf(0.0, weights[i]); if (r <= 0) return items[i] }
        return items.last()
    }

    private fun softmax(window: List<Pair<Candidate, Double>>): Pair<Candidate, Double>? {
        if (window.isEmpty()) return null
        val t = cfg.temperature.coerceAtLeast(0.01)
        val mx = window.maxOf { it.second }
        val ws = window.map { exp((it.second - mx) / t) }
        var r = random.nextDouble() * ws.sum()
        for (i in ws.indices) { r -= ws[i]; if (r <= 0) return window[i] }
        return window.last()
    }

    /**
     * Уровни: 0 — все правила; 1 — без лимитов окна (артист в 30, альбом, доля лайков: лучше ещё один лайк, чем чужое);
     * 2 — незнакомое «в стиле» по половине свидетельств и заглушённые провалом потоки с минимальным весом;
     * 3 — без проверки стиля; 4 — + зазор артиста 3 (крайний случай).
     */
    companion object { const val MAX_LEVEL = 4 }
}
