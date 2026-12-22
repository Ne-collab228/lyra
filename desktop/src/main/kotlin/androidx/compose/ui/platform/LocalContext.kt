// ПОДМЕНА androidx.compose.ui.platform.LocalContext: на desktop это Context-подмена из android.content (значение задаёт DesktopApp).
package androidx.compose.ui.platform

import android.content.Context
import androidx.compose.runtime.compositionLocalOf

val LocalContext = compositionLocalOf<Context> { error("LocalContext не предоставлен (см. DesktopApp)") }
