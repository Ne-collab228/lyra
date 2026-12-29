package com.volna.music.player.clip

import com.volna.music.domain.ClipMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Правила клипа на фоне без Android: когда показывать, как догонять звук, когда сдаваться, как кадрировать.
 */

/** Всё, от чего зависит, можно ли сейчас держать видеоплеер. */
data class ClipConditions(
    val mode: ClipMode = ClipMode.OFF,
    val online: Boolean = false,
    /** Wi-Fi/Ethernet без метки metered — то же, что у качества звука ([com.volna.music.domain.NetworkMonitor.isWifi]). */
    val wifi: Boolean = false,
    /** Режим энергосбережения системы. */
    val powerSave: Boolean = false,
    /** Приложение на экране. */
    val foreground: Boolean = false,
    /** Экран горит: с погашенным ни декодера, ни сети. */
    val screenOn: Boolean = true,
    /** Есть где показывать: раскрыт плеер или под основными экранами виден фон. */
    val surfaceVisible: Boolean = false,
) {
    val allowed: Boolean
        get() = foreground && screenOn && surfaceVisible && !powerSave && online && when (mode) {
            ClipMode.ALWAYS -> true
            ClipMode.WIFI_ONLY -> wifi
            ClipMode.OFF -> false
        }
}

/** Видео следует за звуком: небольшое расхождение правится скоростью, большое — перемоткой. */
object ClipSync {
    /** Расхождение, с которого перематываем. */
    const val SEEK_MS = 1_000L
    /** Чаще этого во время игры не перематываем: медленная сеть не должна дать череду рывков. */
    const val SEEK_COOLDOWN_MS = 1_500L
    /** Начинаем подгонять скоростью… */
    const val START_MS = 120L
    /** …и продолжаем, пока не станет меньше этого (без дрожания у порога). */
    const val STOP_MS = 40L
    /** На паузе кадр должен быть примерно тем же местом, что и звук. */
    const val PAUSED_TOLERANCE_MS = 250L
    /** Видео сразу после старта/перемотки убежало не дальше этого — ждём звук стоя. */
    const val HOLD_MAX_MS = 3_000L
    const val MIN_SPEED = 0.8f
    const val MAX_SPEED = 1.2f

    sealed interface Plan {
        data object Seek : Plan
        /** Видео впереди звука: стоп-кадр, пока звук не догонит. */
        data object Hold : Plan
        data class Play(val speed: Float) : Plan
    }

    /**
     * [driftMs] — позиция видео минус нужная по звуку; [advancing] — звук действительно идёт;
     * [aligning] — после старта/перемотки расхождение ещё не выправлено.
     */
    fun plan(driftMs: Long, advancing: Boolean, sinceSeekMs: Long, correcting: Boolean, aligning: Boolean): Plan {
        val off = abs(driftMs)
        if (!advancing) return if (off > PAUSED_TOLERANCE_MS) Plan.Seek else Plan.Play(1f)
        if (aligning && driftMs > START_MS && driftMs <= HOLD_MAX_MS) return Plan.Hold
        if (off > SEEK_MS && sinceSeekMs >= SEEK_COOLDOWN_MS) return Plan.Seek
        return if (off > START_MS || (correcting && off > STOP_MS)) Plan.Play(speedFor(driftMs)) else Plan.Play(1f)
    }

    /** Шаг 0,05: скорость не меняется на каждый миллисекундный дрейф. */
    fun speedFor(driftMs: Long): Float = ((1f - driftMs / 2_000f).coerceIn(MIN_SPEED, MAX_SPEED) * 20f).roundToInt() / 20f
}

/** Много потерянных кадров за короткое время — телефон не тянет этот клип. */
class DropWatch(
    private val limit: Int = 90,
    private val windowMs: Long = 15_000L,
    /** Сразу после старта и перемотки кадры теряются и на исправном телефоне. */
    private val graceMs: Long = 3_000L,
) {
    private val drops = ArrayDeque<Pair<Long, Int>>()
    private var total = 0

    /** true — пора выключать клип. */
    fun add(nowMs: Long, count: Int, sinceSeekMs: Long): Boolean {
        if (sinceSeekMs < graceMs) return false
        drops.addLast(nowMs to count)
        total += count
        while (drops.isNotEmpty() && nowMs - drops.first().first > windowMs) total -= drops.removeFirst().second
        return total >= limit
    }

    fun reset() {
        drops.clear()
        total = 0
    }
}

/**
 * Кадрирование «cover» по центру для TextureView, который сам растягивает кадр на весь view:
 * множители по X и Y (вокруг центра). Горизонтальный клип на вертикальном экране обрезается по бокам.
 */
fun coverScale(viewW: Int, viewH: Int, videoW: Int, videoH: Int, pixelRatio: Float = 1f): Pair<Float, Float> {
    if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return 1f to 1f
    val w = videoW * (if (pixelRatio > 0f) pixelRatio else 1f)
    val scale = max(viewW / w, viewH.toFloat() / videoH)
    return (w * scale / viewW) to (videoH * scale / viewH)
}
