package com.volna.music.wave

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Результат одного источника кандидатов при пополнении (для экрана «Проверка воспроизведения»). */
data class WaveSourceStat(
    val name: String,
    val group: String,
    /** Сколько кандидатов вернул источник (-1 — не запускался/упал). */
    val count: Int,
    val error: String? = null,
    val ms: Long = 0,
    val attempts: Int = 1,
    val atMs: Long = 0,
)

/** Доли слотов текущей сессии. */
data class WaveSlotShares(
    val total: Int = 0,
    val familiar: Int = 0,
    val adjacent: Int = 0,
    val novel: Int = 0,
    val other: Int = 0,
    /** Сколько из выданных — лайкнутые пользователем треки. */
    val liked: Int = 0,
)

/** Чем кончился выданный трек. */
enum class WaveServedOutcome(val label: String) { WAITING("в очереди"), PLAYING("играет"), COMPLETED("дослушан"), SKIPPED("пропущен"), LIKED("лайк"), DISLIKED("дизлайк") }

/** Выданный волной трек: откуда взялся и чем кончился. Хранится только в памяти телефона, никуда не отправляется. */
data class WaveServedTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    /** Поток словами, с названием трека-сида: «лайк: MONTAGEM XONADA». */
    val from: String,
    /** Сколько ваших радио содержат этот трек (вместе с тем, из которого он взят) и сколько — его артиста. */
    val radios: Int = 0,
    val artistRadios: Int = 0,
    /** Лайкнут пользователем до выдачи. */
    val liked: Boolean = false,
    /** Взят с ослаблением правил (треков в стиле не хватило). */
    val relaxed: Boolean = false,
    val outcome: WaveServedOutcome = WaveServedOutcome.WAITING,
) {
    fun line(): String = "$title — $artist | $from | " +
        (if (liked) "ваш лайк" else "в радио: $radios, артист: $artistRadios" + (if (relaxed) ", правила ослаблены" else "")) + " | ${outcome.label}"
}

data class WaveDiagSnapshot(
    val lastRefillAtMs: Long = 0,
    val refillCount: Int = 0,
    val sources: List<WaveSourceStat> = emptyList(),
    val errors: List<String> = emptyList(),
    /** Сколько раз источник вернул пустой ответ (не ошибка). */
    val emptyResponses: Int = 0,
    val poolSize: Int = 0,
    val poolLiked: Int = 0,
    val slots: WaveSlotShares = WaveSlotShares(),
    /** Последние выданные треки (старые первыми, не больше [WaveDiagnostics.MAX_SERVED]). */
    val served: List<WaveServedTrack> = emptyList(),
) {
    /** Текст карточки «Волна» для отчёта, который пользователь копирует сам. */
    fun reportText(): String = buildString {
        appendLine("Волна: пополнений $refillCount, пул $poolSize (лайкнутых $poolLiked)")
        for (st in sources) appendLine("  ${st.name}: ${if (st.count >= 0) st.count.toString() else "ошибка"}, ${st.ms} мс" + (st.error?.let { " — $it" } ?: ""))
        if (slots.total > 0) appendLine("Выдано ${slots.total}: из лайков ${slots.liked}, знакомое ${slots.familiar}, смежное ${slots.adjacent}, новое ${slots.novel}, прочее ${slots.other}")
        if (errors.isNotEmpty()) { appendLine("Последние ошибки:"); errors.forEach { appendLine("  $it") } }
        if (served.isNotEmpty()) {
            appendLine("Последние треки (новые сверху): трек | откуда | в скольких радио | итог")
            for (t in served.asReversed()) appendLine("  ${t.line()}")
        }
    }.trimEnd()
}

/** Потокобезопасный сборщик диагностики волны; пишет движок, читает экран диагностики. */
@Singleton
class WaveDiagnostics @Inject constructor() {
    private val _snapshot = MutableStateFlow(WaveDiagSnapshot())
    val snapshot: StateFlow<WaveDiagSnapshot> = _snapshot.asStateFlow()

    fun recordRefill(now: Long, stats: List<WaveSourceStat>, poolSize: Int, poolLiked: Int) = _snapshot.update { cur ->
        val merged = (cur.sources.filter { o -> stats.none { it.name == o.name } } + stats).takeLast(MAX_SOURCES)
        cur.copy(lastRefillAtMs = now, refillCount = cur.refillCount + 1, sources = merged, poolSize = poolSize, poolLiked = poolLiked)
    }

    /**
     * Полный список активных потоков волны (заменяет прошлый): название, сколько треков осталось, вес и исходы — в [WaveSourceStat.error].
     */
    fun replaceSources(now: Long, stats: List<WaveSourceStat>, poolSize: Int, poolLiked: Int, refills: Int) = _snapshot.update { cur ->
        cur.copy(lastRefillAtMs = maxOf(cur.lastRefillAtMs, stats.maxOfOrNull { it.atMs } ?: 0L), refillCount = maxOf(cur.refillCount, refills),
            sources = stats.takeLast(MAX_SOURCES), poolSize = poolSize, poolLiked = poolLiked)
    }

    fun recordError(now: Long, message: String) = _snapshot.update { cur ->
        cur.copy(errors = (cur.errors + "${stamp(now)} $message").takeLast(MAX_ERRORS))
    }

    fun recordEmpty() = _snapshot.update { it.copy(emptyResponses = it.emptyResponses + 1) }

    fun recordSlots(slots: WaveSlotShares) = _snapshot.update { it.copy(slots = slots) }

    fun recordServed(list: List<WaveServedTrack>) = _snapshot.update { it.copy(served = (it.served + list).takeLast(MAX_SERVED)) }

    /** Итог последней выдачи трека; лайк/дизлайк — явное слово, дослушивание и пропуск его не перетирают. */
    fun recordOutcome(videoId: String, outcome: WaveServedOutcome) = _snapshot.update { cur ->
        val i = cur.served.indexOfLast { it.videoId == videoId }
        if (i < 0) return@update cur
        val old = cur.served[i].outcome
        val explicit = old == WaveServedOutcome.LIKED || old == WaveServedOutcome.DISLIKED
        if (explicit && outcome != WaveServedOutcome.LIKED && outcome != WaveServedOutcome.DISLIKED) cur
        else cur.copy(served = cur.served.toMutableList().also { it[i] = it[i].copy(outcome = outcome) })
    }

    fun recordPool(size: Int, liked: Int) = _snapshot.update { it.copy(poolSize = size, poolLiked = liked) }

    private fun stamp(ms: Long): String {
        val s = (ms / 1000) % 86400
        return "%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    }

    companion object { const val MAX_ERRORS = 8; const val MAX_SOURCES = 24; const val MAX_SERVED = 30 }
}
