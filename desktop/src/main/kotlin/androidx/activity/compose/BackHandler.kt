// ПОДМЕНА androidx.activity.compose.BackHandler: на desktop «назад» — Esc и кнопка мыши «назад» (подключаются в DesktopRoot через LocalBackDispatcher).
package androidx.activity.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.volna.music.desktop.ui.LocalBackDispatcher

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val dispatcher = LocalBackDispatcher.current
    val current by rememberUpdatedState(onBack)
    DisposableEffect(dispatcher, enabled) {
        val entry = if (enabled) dispatcher.push { current() } else null
        onDispose { entry?.let(dispatcher::remove) }
    }
}
