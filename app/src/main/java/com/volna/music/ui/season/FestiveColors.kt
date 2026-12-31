package com.volna.music.ui.season

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Праздничные цвета поверх выбранной темы: хвоя, тёплое золото и немного красного. Фон, поверхности, текст и цвет
 * лайков остаются от темы.
 */
object Festive {
    /** Вместо фирменного градиента: золото → хвоя. Тёмный текст на нём читается. */
    val Brand = listOf(Color(0xFFF4CF7A), Color(0xFFB7D68A), Color(0xFF5FC796))
    /** Свечение фона, когда обложки нет. */
    val Aura = listOf(Color(0xFF1E7A4A), Color(0xFF8A6420), Color(0xFF7E2730))
    val Gold = Color(0xFFF2C25B)
    val Red = Color(0xFFD9484F)
    val Pine = Color(0xFF3FA873)
    val Warm = Color(0xFFFFE9B8)
}

internal fun ColorScheme.festive(dark: Boolean): ColorScheme = if (dark) copy(
    primary = Color(0xFF6FD19B), onPrimary = Color(0xFF04210F),
    primaryContainer = Color(0xFF174A30), onPrimaryContainer = Color(0xFFC8F5D9),
    secondary = Color(0xFFEBC673), onSecondary = Color(0xFF2B1F00),
    secondaryContainer = Color(0xFF4A3A14), onSecondaryContainer = Color(0xFFFFE7B0),
    surfaceTint = Color(0xFF6FD19B), inversePrimary = Color(0xFF1B6B42),
) else copy(
    primary = Color(0xFF1F7A4C), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCBEBD8), onPrimaryContainer = Color(0xFF05381F),
    secondary = Color(0xFF8A6510), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF7E6B8), onSecondaryContainer = Color(0xFF2E2100),
    surfaceTint = Color(0xFF1F7A4C), inversePrimary = Color(0xFF6FD19B),
)
