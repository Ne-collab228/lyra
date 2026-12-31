// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/AppSheet.kt: шторки — диалог по центру окна, меню — всплывающее меню у курсора.
package com.volna.music.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.volna.music.ui.theme.sheetContainerColor

/** Последняя позиция указателя в координатах окна (обновляет корень desktop). */
/** Сколько всплывающих окон открыто: пока открыто хотя бы одно, Esc закрывает его, а не уводит экран «назад». */
object DesktopPopups {
    @Volatile var open: Int = 0
}

@Composable
private fun TrackOpenPopup() {
    androidx.compose.runtime.DisposableEffect(Unit) { DesktopPopups.open++; onDispose { DesktopPopups.open-- } }
}

object DesktopPointer {
    @Volatile var x: Int = 0
    @Volatile var y: Int = 0
}

@Composable
fun AppSheet(
    onDismissRequest: () -> Unit,
    skipPartiallyExpanded: Boolean = false,
    containerColor: Color = sheetContainerColor,
    /** Затемнение позади окна задаёт сам Dialog: параметр — только чтобы совпадать с телефоном. */
    scrimColor: Color = Color.Unspecified,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        TrackOpenPopup()
        Surface(
            Modifier.widthIn(max = 560.dp).width(560.dp).heightIn(max = 640.dp),
            shape = RoundedCornerShape(24.dp), color = containerColor, tonalElevation = 6.dp, shadowElevation = 12.dp,
        ) {
            Column { content() }
        }
    }
}

@Composable
fun AppContextMenu(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val provider = object : PopupPositionProvider {
        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
            val x = DesktopPointer.x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
            val y = DesktopPointer.y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
            return IntOffset(x, y)
        }
    }
    Popup(popupPositionProvider = provider, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        TrackOpenPopup()
        Surface(
            Modifier.width(340.dp).heightIn(max = 620.dp).shadow(16.dp, RoundedCornerShape(14.dp)),
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 4.dp,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) { content() }
        }
    }
}
