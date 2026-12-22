// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/SecondaryClick.kt: правая кнопка мыши вызывает действие.
package com.volna.music.ui.components

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent

@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.onSecondaryClick(action: () -> Unit): Modifier =
    onPointerEvent(PointerEventType.Press) { e -> if (e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; action() } }
