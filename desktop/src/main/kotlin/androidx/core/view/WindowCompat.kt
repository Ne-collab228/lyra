// ПОДМЕНА androidx.core.view.WindowCompat (см. android/view/View.kt).
package androidx.core.view

import android.view.View
import android.view.Window

class WindowInsetsControllerCompat {
    var isAppearanceLightStatusBars = false
    var isAppearanceLightNavigationBars = false
}

object WindowCompat {
    @JvmStatic fun getInsetsController(window: Window, view: View) = WindowInsetsControllerCompat()
}
