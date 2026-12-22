package com.volna.music.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Горизонтальная прокрутка колесом мыши. На Android заглушка; на desktop подменяется файлом из модуля desktop. */
fun Modifier.horizontalWheelScroll(state: LazyListState): Modifier = this

/** Стрелки «влево/вправо» у горизонтальной полки. На Android ничего не рисует; на desktop подменяется. */
@Composable
fun ShelfArrows(state: LazyListState, modifier: Modifier = Modifier) {}
