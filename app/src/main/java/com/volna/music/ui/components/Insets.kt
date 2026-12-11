package com.volna.music.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Нижний отступ под мини-плеер и нижнее меню (выставляет корневой каркас). */
val LocalChromeBottomPadding = compositionLocalOf { 0.dp }

/** Сигнал «прокрутить корневой экран вверх» (повторный тап по вкладке). */
val LocalReselectTick = compositionLocalOf { 0 }

fun listPadding(top: Dp, bottom: Dp, horizontal: Dp = 0.dp) = PaddingValues(start = horizontal, end = horizontal, top = top, bottom = bottom)
