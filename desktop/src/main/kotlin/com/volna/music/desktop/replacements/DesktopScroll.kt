// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/DesktopScroll.kt: колесо мыши прокручивает полку по горизонтали, у краёв — стрелки.
package com.volna.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.horizontalWheelScroll(state: LazyListState): Modifier = composed2(state)

@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.composed2(state: LazyListState): Modifier = composed {
    val scope = rememberCoroutineScope()
    onPointerEvent(PointerEventType.Scroll) { e ->
        val d = e.changes.firstOrNull()?.scrollDelta ?: return@onPointerEvent
        // горизонтальное колесо (или Shift+колесо) прокручивает полку; обычное вертикальное — страницу
        val dx = if (d.x != 0f) d.x else if (e.keyboardModifiers.isShiftPressed) d.y else 0f
        if (dx != 0f) {
            e.changes.forEach { it.consume() }
            scope.launch { state.scrollBy(dx * 60f) }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ShelfArrows(state: LazyListState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Box(modifier) {
        ArrowButton(Icons.Rounded.ChevronLeft, "Назад по полке", state.canScrollBackward, Modifier.align(Alignment.CenterStart)) {
            scope.launch { state.animateScrollBy(-state.layoutInfo.viewportSize.width * 0.8f) }
        }
        ArrowButton(Icons.Rounded.ChevronRight, "Вперёд по полке", state.canScrollForward, Modifier.align(Alignment.CenterEnd)) {
            scope.launch { state.animateScrollBy(state.layoutInfo.viewportSize.width * 0.8f) }
        }
    }
}

@Composable
private fun ArrowButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, visible: Boolean, modifier: Modifier, onClick: () -> Unit) {
    AnimatedVisibility(visible, modifier.padding(horizontal = 6.dp), enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.72f)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, desc, Modifier.size(28.dp), tint = Color.White) }
    }
}
