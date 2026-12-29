package com.volna.music.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Клип на фоне вместо градиента. Видео рисует платформа ПОД экраном, а фон-свечение поверх него растворяется:
 * 0 — виден только градиент (клипа нет), 1 — только видео. Читается в draw, поэтому кадры анимации не пересобирают экран.
 */
val LocalClipReveal = staticCompositionLocalOf<() -> Float> { NoClipReveal }

/** Клипа нет: фон рисуется как обычно. */
val NoClipReveal: () -> Float = { 0f }
