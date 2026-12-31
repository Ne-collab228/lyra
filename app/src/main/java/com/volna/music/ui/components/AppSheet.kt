package com.volna.music.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.volna.music.ui.theme.SheetShape
import com.volna.music.ui.theme.sheetContainerColor

/**
 * Нижняя шторка. На Android — обычный ModalBottomSheet; на desktop подменяется файлом из модуля desktop
 * (диалог по центру окна с ограниченной шириной).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismissRequest: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    containerColor: Color = sheetContainerColor,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
        containerColor = containerColor, shape = SheetShape, scrimColor = scrimColor, content = content,
    )
}

/** Меню действий. На Android — шторка; на desktop — обычное всплывающее меню у курсора мыши. */
@Composable
fun AppContextMenu(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    AppSheet(onDismissRequest, skipPartiallyExpanded = false, content = content)
