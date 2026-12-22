// ПОДМЕНА android.provider.Settings: системного масштаба анимаций в desktop нет — всегда 1.
package android.provider

import android.content.ContentResolver

object Settings {
    object Global {
        const val ANIMATOR_DURATION_SCALE = "animator_duration_scale"
        @JvmStatic fun getFloat(cr: ContentResolver, name: String, def: Float): Float = def
    }
    const val EXTRA_APP_PACKAGE = "app_package"
}
