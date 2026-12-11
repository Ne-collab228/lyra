package com.volna.music.data.stream

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val MAX_SAMPLES = 40
private const val TRUST_MIN_OK = 5

/** Статистика здоровья одного варианта клиента (ключ — например "VISIONOS" или "VISIONOS+auth"). */
@Serializable
data class ClientStats(
    val ok: Int = 0,
    val fail: Int = 0,
    val consecutiveFails: Int = 0,
    /** Отказы УЖЕ выданного URL (403 при воспроизведении/загрузке): resolve их не видит, поэтому считаются отдельно. */
    val lateFails: Int = 0,
    val lastOkAtMs: Long = 0,
    val lastFailAtMs: Long = 0,
) {
    /** Стабильно хороший клиент: Range-проверку можно пропустить (и сделать фоном). */
    fun trusted(): Boolean = ok >= TRUST_MIN_OK && fail * 10 <= ok && consecutiveFails == 0 && lateFails == 0

    /** URL, ранее принятый как успешный, отдал 403: успех отзывается, отказ записывается. */
    fun recordLateFailure(nowMs: Long): ClientStats =
        copy(ok = maxOf(0, ok - 1), fail = fail + 1, lateFails = lateFails + 1, lastFailAtMs = nowMs)

    fun record(success: Boolean, nowMs: Long): ClientStats {
        var n = if (success) copy(
            ok = ok + 1, consecutiveFails = 0, lastOkAtMs = nowMs,
            lateFails = if (nowMs - lastFailAtMs > ChainOrder.DEMOTE_WINDOW_MS) 0 else lateFails,
        )
        else copy(fail = fail + 1, consecutiveFails = consecutiveFails + 1, lastFailAtMs = nowMs)
        // старые данные постепенно «забываются»
        if (n.ok + n.fail > MAX_SAMPLES) n = n.copy(ok = n.ok / 2, fail = n.fail / 2)
        return n
    }

}

object ChainOrder {
    /** Клиент, получивший подряд столько неудач, временно уходит в конец цепочки. */
    const val DEMOTE_AFTER = 3
    const val LATE_DEMOTE_AFTER = 2
    const val DEMOTE_WINDOW_MS = 30 * 60 * 1000L

    fun score(index: Int, st: ClientStats?, nowMs: Long): Double {
        val s = st ?: ClientStats()
        // сглаженная доля успехов: без данных = 0.5; порядок по умолчанию разрешает ничьи
        var v = (s.ok + 1.0) / (s.ok + s.fail + 2.0)
        if ((s.consecutiveFails >= DEMOTE_AFTER || s.lateFails >= LATE_DEMOTE_AFTER) && nowMs - s.lastFailAtMs < DEMOTE_WINDOW_MS) v -= 1.0
        return v - index * 0.001
    }

    /** Переупорядочивает [defaults] по статистике. Стабильно и детерминированно. */
    fun order(defaults: List<String>, stats: Map<String, ClientStats>, nowMs: Long): List<String> =
        defaults.withIndex().sortedByDescending { (i, k) -> score(i, stats[k], nowMs) }.map { it.value }
}

/** Хранилище статистики: JSON в [persistence], кэш в памяти. */
class ClientHealth(private val persistence: Persistence, private val clock: () -> Long = { System.currentTimeMillis() }) {
    interface Persistence { fun load(): String?; fun save(text: String) }

    private val json = Json { ignoreUnknownKeys = true }
    private var stats: Map<String, ClientStats> = persistence.load()?.let {
        runCatching { json.decodeFromString<Map<String, ClientStats>>(it) }.getOrNull()
    } ?: emptyMap()

    @Synchronized fun snapshot(): Map<String, ClientStats> = stats

    @Synchronized fun record(key: String, success: Boolean) {
        stats = stats + (key to (stats[key] ?: ClientStats()).record(success, clock()))
        runCatching { persistence.save(json.encodeToString(stats)) }
    }

    @Synchronized fun recordLateFailure(key: String) {
        stats = stats + (key to (stats[key] ?: ClientStats()).recordLateFailure(clock()))
        runCatching { persistence.save(json.encodeToString(stats)) }
    }

    @Synchronized fun reset() {
        stats = emptyMap()
        runCatching { persistence.save("{}") }
    }
}
