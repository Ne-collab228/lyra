package com.volna.music.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.season.festive

val VolnaShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

/** Скругление верхних углов шторок. */
val SheetShape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)

/** Шкала отступов (docs/research/ui.md, 2.3). */
object Dimens {
    val ScreenPadding = 16.dp
    val SectionGap = 28.dp
    val ItemGap = 12.dp
    /** Плавающая навигация-капсула: высота + отступ снизу. */
    val NavBarHeight = 72.dp
    val NavBarMargin = 8.dp
    val MiniPlayerHeight = 68.dp
    val MiniPlayerGap = 8.dp
    val TopBarHeight = 56.dp
    val MinTouch = 48.dp
}

@Composable
fun VolnaTheme(
    themeMode: ThemeMode = ThemeMode.BLACK,
    /** Новогоднее оформление: праздничные акценты поверх выбранной темы. Вложенная тема (тёмный плеер) берёт у внешней. */
    festive: Boolean = LocalVolnaColors.current.festive,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.DARK, ThemeMode.BLACK, ThemeMode.AURA -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val aura = themeMode == ThemeMode.AURA
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    // Масштаб шрифта ограничиваем, чтобы не ломать мини-плеер и нижнее меню.
    val density = LocalDensity.current
    val capped = Density(density.density, density.fontScale.coerceAtMost(1.6f))
    CompositionLocalProvider(
        LocalVolnaColors provides (if (!dark) LightVolna else if (aura) AuraVolna else BlackVolna).let { if (festive) it.festive() else it },
        LocalMotionEnabled provides rememberMotionEnabled(),
        LocalDensity provides capped,
    ) {
        MaterialTheme(
            colorScheme = (if (!dark) LightScheme else if (aura) DarkScheme else BlackScheme).let { if (festive) it.festive(dark) else it },
            typography = VolnaTypography,
            shapes = VolnaShapes,
            content = content,
        )
    }
}

val MaterialTheme.volna: VolnaColors
    @Composable get() = LocalVolnaColors.current

/** Цвет шторок: в светлой теме — поверхность темы, на «Чёрной» — #0E0E10, иначе тёмно-графитовый. */
val sheetContainerColor: androidx.compose.ui.graphics.Color
    @Composable get() = if (!LocalVolnaColors.current.isDark) MaterialTheme.colorScheme.surface else if (LocalVolnaColors.current.black) androidx.compose.ui.graphics.Color(0xFF0E0E10) else androidx.compose.ui.graphics.Color(0xFF141418)
