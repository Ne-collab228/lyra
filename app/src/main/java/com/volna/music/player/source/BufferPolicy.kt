package com.volna.music.player.source

import com.volna.music.domain.AppSettings
import com.volna.music.domain.NetworkMonitor
import com.volna.music.domain.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

/**
 * Политика трафика: сколько секунд держать буфер вперёд, какими кусками качать и сколько заранее подгружать
 * у следующего трека. Чистые функции — без Android, покрыты тестами.
 *
 * «Ограниченный» режим ([Mode.constrained]) — мобильная сеть при включённой «Экономии трафика»:
 * буфер вперёд максимум 15 с (решение пользователя), мелкие Range-куски, минимум предзагрузки.
 * Иначе (Wi-Fi или экономия выключена) — как на Wi-Fi: ~45 с.
 */
object BufferPolicy {
    const val MOBILE_MAX_BUFFER_MS = 15_000L
    const val WIFI_MAX_BUFFER_MS = 45_000L

    /** Первые секунды трека в волне (часто пропускают): буфер вперёд держим минимальным. */
    const val WAVE_EARLY_WINDOW_MS = 12_000L
    const val MOBILE_WAVE_EARLY_BUFFER_MS = 5_000L
    const val WIFI_WAVE_EARLY_BUFFER_MS = 8_000L

    /** Сколько секунд СЛЕДУЮЩЕГО трека основной плеер подгружает заранее (сверх конца текущего). */
    const val MOBILE_NEXT_PRELOAD_MS = 6_000L
    const val WIFI_NEXT_PRELOAD_MS = 15_000L

    const val BUFFER_FOR_PLAYBACK_MS = 1_500L
    const val BUFFER_FOR_REBUFFER_MS = 3_000L

    /** Состояние сети и настройки, от которых зависят лимиты; читается заново при каждом решении (сеть меняется на лету). */
    data class Mode(val wifi: Boolean, val saver: Boolean) {
        val constrained: Boolean get() = !wifi && saver
    }

    fun maxBufferMs(mode: Mode, waveEarly: Boolean): Long = when {
        waveEarly && mode.constrained -> MOBILE_WAVE_EARLY_BUFFER_MS
        waveEarly -> WIFI_WAVE_EARLY_BUFFER_MS
        mode.constrained -> MOBILE_MAX_BUFFER_MS
        else -> WIFI_MAX_BUFFER_MS
    }

    fun nextPreloadMs(mode: Mode): Long = if (mode.constrained) MOBILE_NEXT_PRELOAD_MS else WIFI_NEXT_PRELOAD_MS

    // ───── Range-куски ─────
    const val MIN_FIRST_CHUNK_BYTES = 128L * 1024
    const val MIN_CHUNK_BYTES = 256L * 1024
    const val FIRST_CHUNK_SECONDS = 6
    const val MOBILE_CHUNK_SECONDS = 10
    const val WIFI_CHUNK_SECONDS = 20
    /** Битрейт неизвестен: берём ~160 кбит/с (Opus/AAC среднего качества) с запасом. */
    const val FALLBACK_BYTES_PER_SECOND = 24_000L

    fun bytesPerSecond(bitrateBps: Int, contentLength: Long?, durationMs: Long?): Long = when {
        bitrateBps > 0 -> bitrateBps / 8L
        contentLength != null && durationMs != null && durationMs > 0 -> max(1L, contentLength * 1000 / durationMs)
        else -> FALLBACK_BYTES_PER_SECOND
    }

    /**
     * Размер Range-запроса. Первый запрос после open() маленький (быстрый старт, нет трафика «в никуда» при пропуске),
     * дальше — на [MOBILE_CHUNK_SECONDS]/[WIFI_CHUNK_SECONDS] секунд звука; не больше [maxChunkBytes] (прежние ~10 МБ).
     */
    fun chunkBytes(mode: Mode, requestIndex: Int, bytesPerSecond: Long, maxChunkBytes: Long): Long {
        val bps = bytesPerSecond.coerceAtLeast(1)
        val raw = when {
            requestIndex == 0 -> max(MIN_FIRST_CHUNK_BYTES, bps * FIRST_CHUNK_SECONDS)
            mode.constrained -> max(MIN_CHUNK_BYTES, bps * MOBILE_CHUNK_SECONDS)
            else -> max(MIN_CHUNK_BYTES, bps * WIFI_CHUNK_SECONDS)
        }
        return min(raw, maxChunkBytes.coerceAtLeast(1))
    }

    // ───── предзагрузка следующего трека ─────
    const val MOBILE_HEAD_SECONDS = 3
    const val WIFI_HEAD_SECONDS = 10
    /** Заголовок контейнера (moov/EBML+Cues) нужен целиком, пока плеер не начнёт читать звук. */
    const val HEAD_OVERHEAD_BYTES = 96L * 1024

    /** Сколько байт с начала следующего трека кладём в кэш заранее: заголовок + несколько секунд. */
    fun headPrefetchBytes(mode: Mode, bytesPerSecond: Long): Long {
        val seconds = if (mode.constrained) MOBILE_HEAD_SECONDS else WIFI_HEAD_SECONDS
        return HEAD_OVERHEAD_BYTES + bytesPerSecond.coerceAtLeast(1) * seconds
    }

    fun toUs(ms: Long): Long = ms * 1000L
}

/** Текущий [BufferPolicy.Mode] из монитора сети и настроек (значения читаются в момент вызова). */
@Singleton
class TrafficMode @Inject constructor(
    private val network: NetworkMonitor,
    private val settings: SettingsRepository,
) {
    fun current(): BufferPolicy.Mode = BufferPolicy.Mode(wifi = network.isWifi.value, saver = settings.settings.value.dataSaverMobile)
}
