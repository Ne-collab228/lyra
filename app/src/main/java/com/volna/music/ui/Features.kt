package com.volna.music.ui

/** Переключатели возможностей, которых нет на какой-то платформе. На Android всё включено; desktop выключает загрузки при запуске. */
object Features {
    @JvmField @Volatile var downloads: Boolean = true
}

/** true в широком окне (desktop): в строке трека показывается альбом. */
val LocalWideRows = androidx.compose.runtime.staticCompositionLocalOf { false }
