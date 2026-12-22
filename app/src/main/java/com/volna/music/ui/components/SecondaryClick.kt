package com.volna.music.ui.components

import androidx.compose.ui.Modifier

/** Правая кнопка мыши. На Android её нет (заглушка); на desktop подменяется файлом из модуля desktop. */
fun Modifier.onSecondaryClick(action: () -> Unit): Modifier = this
