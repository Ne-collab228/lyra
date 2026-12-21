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
)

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

    fun recordPool(size: Int, liked: Int) = _snapshot.update { it.copy(poolSize = size, poolLiked = liked) }

    private fun stamp(ms: Long): String {
        val s = (ms / 1000) % 86400
        return "%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    }

    companion object { const val MAX_ERRORS = 8; const val MAX_SOURCES = 24 }
}
