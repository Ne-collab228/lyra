package com.volna.music.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.volna.music.ui.season.Festive

/** Базовые тона «Ауры»: почти чёрный фон и стекло. */
object Aura {
    val Base = Color(0xFF0A0A0C)
    val Black = Color(0xFF000000)
    /** Фирменный градиент Lyra #2EE6C5 → #4FB2F5 → #8B7CFF. */
    val Brand = listOf(Color(0xFF2EE6C5), Color(0xFF4FB2F5), Color(0xFF8B7CFF))
    val GlassFill = Color(0x14FFFFFF)
    val GlassRim = Color(0x33FFFFFF)
}

/** Акцент «Лагуна» и остальные токены из docs/research/ui.md (2.3). */
object Lagoon {
    val Aqua = Color(0xFF2EE6C5)
    val Blue = Color(0xFF4FB2F5)
    val Violet = Color(0xFF8B7CFF)
    val Coral = Color(0xFFFF6F91)
}

internal val DarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF2EE6C5),
    onPrimary = Color(0xFF04201B),
    primaryContainer = Color(0xFF0F4A40),
    onPrimaryContainer = Color(0xFFB8FFF0),
    secondary = Color(0xFF8B7CFF),
    onSecondary = Color(0xFF110B3D),
    secondaryContainer = Color(0xFF2E2A6B),
    onSecondaryContainer = Color(0xFFE3DFFF),
    tertiary = Color(0xFFFF6F91),
    onTertiary = Color(0xFF3F0016),
    tertiaryContainer = Color(0xFF5E1A32),
    onTertiaryContainer = Color(0xFFFFD9E1),
    background = Aura.Base,
    onBackground = Color(0xFFF4F5F8),
    surface = Color(0xFF111114),
    onSurface = Color(0xFFF4F5F8),
    surfaceVariant = Color(0xFF26262E),
    onSurfaceVariant = Color(0xFFA6A8B4),
    surfaceTint = Color(0xFF2EE6C5),
    surfaceContainerLowest = Aura.Base,
    surfaceContainerLow = Color(0xFF121216),
    surfaceContainer = Color(0xFF18181D),
    surfaceContainerHigh = Color(0xFF202026),
    surfaceContainerHighest = Color(0xFF2A2A32),
    outline = Color(0xFF45454F),
    outlineVariant = Color(0x1FFFFFFF),
    error = Color(0xFFFF5A5F),
    onError = Color(0xFF410004),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFFF2F4F8),
    inverseOnSurface = Color(0xFF12151C),
    inversePrimary = Color(0xFF007A67),
)

/** «Чёрная»: чистый #000000, плашки едва светлее (#0E0E10–#1C1C21), цвета только у бренд-акцентов. */
internal val BlackScheme: ColorScheme = DarkScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF0E0E10),
    surfaceVariant = Color(0xFF1C1C21),
    onSurfaceVariant = Color(0xFF9B9DA7),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0E0E10),
    surfaceContainer = Color(0xFF121215),
    surfaceContainerHigh = Color(0xFF16161A),
    surfaceContainerHighest = Color(0xFF1C1C21),
    outline = Color(0xFF3A3A42),
    outlineVariant = Color(0x1AFFFFFF),
)

internal val LightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF00A88E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBDF5E9),
    onPrimaryContainer = Color(0xFF00382F),
    secondary = Color(0xFF6A5CF0),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5E1FF),
    onSecondaryContainer = Color(0xFF1B1259),
    tertiary = Color(0xFFE0457A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD9E3),
    onTertiaryContainer = Color(0xFF3F0019),
    background = Color(0xFFF7F8FB),
    onBackground = Color(0xFF11141B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF11141B),
    surfaceVariant = Color(0xFFE6EAF2),
    onSurfaceVariant = Color(0xFF5A6275),
    surfaceTint = Color(0xFF00A88E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F5F9),
    surfaceContainer = Color(0xFFEEF1F6),
    surfaceContainerHigh = Color(0xFFE7EBF2),
    surfaceContainerHighest = Color(0xFFDFE4ED),
    outline = Color(0xFFB4BCCB),
    outlineVariant = Color(0xFFDDE2EB),
    error = Color(0xFFD93A3F),
    onError = Color(0xFFFFFFFF),
    scrim = Color(0xFF000000),
    inverseSurface = Color(0xFF1A1E27),
    inverseOnSurface = Color(0xFFF2F4F8),
    inversePrimary = Color(0xFF2EE6C5),
)

/** Токены, которых нет в Material 3. */
@Immutable
class VolnaColors(
    val isDark: Boolean,
    val waveStart: Color,
    val waveMid: Color,
    val waveEnd: Color,
    val like: Color,
    /** Цвет текста по акценту, когда primary используется как текст (в светлой теме темнее). */
    val accentText: Color,
    val genreTiles: List<Color>,
    /** Всегда тёмная подложка, поверх которой белый текст (hero волны, плеер). */
    val onMedia: Color = Color(0xFFF2F4F8),
    val onMediaVariant: Color = Color(0xFFD0D5E0),
    /** Цветное свечение фона от обложки на всех экранах (только «Аура»). */
    val glow: Boolean = false,
    /** Чистая чёрная тема: стекло плотнее и темнее, фон без цвета. */
    val black: Boolean = false,
    /** Градиент акцента: фирменный или праздничный. */
    val brand: List<Color> = Aura.Brand,
    /** Включено новогоднее оформление (гирлянда, снег). */
    val festive: Boolean = false,
    /** Цвет отмеченного лайка, если акцент темы подменён праздничным; иначе Unspecified (акцент темы). */
    val likedThumb: Color = Color.Unspecified,
)

private val Genres = listOf(
    Color(0xFF3D5AFE), Color(0xFF8E24AA), Color(0xFF00897B), Color(0xFFE64A19),
    Color(0xFFC2185B), Color(0xFF5E35B1), Color(0xFF00838F), Color(0xFF6D4C41),
)

internal val DarkVolna = VolnaColors(
    isDark = true,
    waveStart = Lagoon.Aqua, waveMid = Lagoon.Blue, waveEnd = Lagoon.Violet,
    like = Color(0xFFFF6F91), accentText = Color(0xFF2EE6C5), genreTiles = Genres,
)

internal val AuraVolna = DarkVolna.copy(glow = true)
internal val BlackVolna = DarkVolna.copy(black = true)

internal val LightVolna = VolnaColors(
    isDark = false,
    waveStart = Lagoon.Aqua, waveMid = Lagoon.Blue, waveEnd = Lagoon.Violet,
    like = Color(0xFFE0457A), accentText = Color(0xFF007A67), genreTiles = Genres,
)

private fun VolnaColors.copy(glow: Boolean = this.glow, black: Boolean = this.black) = VolnaColors(
    isDark, waveStart, waveMid, waveEnd, like, accentText, genreTiles, onMedia, onMediaVariant, glow, black, brand, festive, likedThumb,
)

/** Праздничные акценты; цвет лайков и плитки жанров не меняются. */
internal fun VolnaColors.festive() = VolnaColors(
    isDark, Festive.Brand[0], Festive.Brand[1], Festive.Brand[2], like, if (isDark) Color(0xFF6FD19B) else Color(0xFF1B6B42),
    genreTiles, onMedia, onMediaVariant, glow, black, Festive.Brand, festive = true,
    likedThumb = (if (isDark) DarkScheme else LightScheme).primary,
)

val LocalVolnaColors = staticCompositionLocalOf { DarkVolna }
