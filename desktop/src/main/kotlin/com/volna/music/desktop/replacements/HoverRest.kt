// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/HoverRest.kt: через 150 мс неподвижного наведения просит плеер подготовить трек.
package com.volna.music.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Что делать, когда указатель постоял на треке (задаётся корнем desktop). */
val LocalHoverPrepare = compositionLocalOf<(String) -> Unit> { {} }

private const val REST_MS = 150L

@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.onHoverRest(videoId: String): Modifier = composed {
    val prepare = LocalHoverPrepare.current
    val scope = rememberCoroutineScope()
    val holder = remember { arrayOfNulls<Job>(1) }
    this
        .onPointerEvent(PointerEventType.Enter) { holder[0]?.cancel(); holder[0] = scope.launch { delay(REST_MS); prepare(videoId) } }
        .onPointerEvent(PointerEventType.Exit) { holder[0]?.cancel(); holder[0] = null }
}
