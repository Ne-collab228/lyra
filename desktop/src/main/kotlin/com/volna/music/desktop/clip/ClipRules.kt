package com.volna.music.desktop.clip

import com.volna.music.desktop.platform.ScreenState
import com.volna.music.ui.navigation.Route

/**
 * Почему сейчас в окне негде показать клип; null — есть где. Под экранами клип виден только в тёмной теме и не под «Моей
 * волной» и входом (у них сплошной свой фон); в полном плеере — всегда. То же, что в Android.
 */
internal fun clipHiddenReason(
    tour: Boolean, onboarding: Boolean, graphics: String?, lowPower: Boolean, lowPowerAuto: Boolean,
    dark: Boolean, playerOpen: Boolean, top: Route?,
): String? = when {
    tour -> "открыто знакомство"
    onboarding -> "идёт выбор артистов"
    graphics != null -> graphics
    lowPower -> if (lowPowerAuto) "меньшая нагрузка: компьютер слабый" else "включена меньшая нагрузка"
    playerOpen -> null
    top == Route.Wave -> "открыта «Моя волна»"
    top == Route.Login -> "открыт вход"
    !dark -> "светлая тема, полный плеер закрыт"
    else -> null
}

/** Причины из [ClipSurroundings], после которых клип возвращается сам: окна просто не видно. */
internal val WINDOW_REASONS = setOf("компьютер заблокирован", "монитор выключен", "окно закрыто другим окном")

/**
 * Обстановка вокруг окна, при которой клип не нужен. Перекрытие другим окном должно держаться два опроса подряд
 * (переключение окон через Alt+Tab клип не дёргает), возвращается клип сразу. Стоимость сети спрашивается раз в 30 с.
 */
internal class ClipSurroundings(
    private val screen: ScreenState,
    private val window: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var coveredChecks = 0
    private var metered = false
    private var meteredAt: Long? = null

    @Synchronized
    fun reason(): String? {
        coveredChecks = if (screen.covered(window())) coveredChecks + 1 else 0
        val now = clock()
        if (meteredAt.let { it == null || now - it >= METERED_EVERY_MS }) {
            metered = screen.meteredNetwork()
            meteredAt = now
        }
        return when {
            screen.sessionLocked() -> "компьютер заблокирован"
            screen.displayOff() -> "монитор выключен"
            coveredChecks >= 2 -> "окно закрыто другим окном"
            metered -> "лимитное подключение"
            else -> null
        }
    }

    private companion object { const val METERED_EVERY_MS = 30_000L }
}
