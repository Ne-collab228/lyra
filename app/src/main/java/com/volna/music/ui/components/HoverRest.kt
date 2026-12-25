package com.volna.music.ui.components

import androidx.compose.ui.Modifier

/** Указатель замер на строке трека: desktop заранее готовит поток. На Android мыши нет (заглушка); на desktop подменяется файлом из модуля desktop. */
fun Modifier.onHoverRest(videoId: String): Modifier = this
