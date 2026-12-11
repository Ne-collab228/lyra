package com.volna.music.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.volna.music.R

/** Manrope (SIL OFL 1.1). */
val Manrope = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

private fun s(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
    TextStyle(fontFamily = Manrope, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

val VolnaTypography = Typography(
    displayLarge = s(44, 50, FontWeight.ExtraBold, -0.5),
    displayMedium = s(34, 40, FontWeight.ExtraBold, -0.3),
    displaySmall = s(28, 34, FontWeight.Bold),
    headlineLarge = s(28, 34, FontWeight.Bold),
    headlineMedium = s(26, 32, FontWeight.Bold),
    headlineSmall = s(24, 30, FontWeight.Bold),
    titleLarge = s(20, 26, FontWeight.Bold),
    titleMedium = s(16, 22, FontWeight.SemiBold),
    titleSmall = s(14, 20, FontWeight.SemiBold),
    bodyLarge = s(16, 24, FontWeight.Medium),
    bodyMedium = s(14, 20, FontWeight.Medium),
    bodySmall = s(12, 16, FontWeight.Medium),
    labelLarge = s(14, 20, FontWeight.Bold),
    labelMedium = s(12, 16, FontWeight.SemiBold),
    labelSmall = s(11, 14, FontWeight.SemiBold),
)

/** Текст песни. */
val LyricsStyle = s(24, 34, FontWeight.ExtraBold)

/** Табличные цифры для времени и счётчиков. */
val TimeStyle = TextStyle(fontFamily = Manrope, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
