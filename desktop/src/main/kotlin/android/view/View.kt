// ПОДМЕНА android.view.View/Window и android.app.Activity: нужны только теме (цвет значков статус-бара) — на desktop ничего не делают.
package android.view

import android.content.Context

class Window
open class View(val context: Context?) {
    val isInEditMode: Boolean get() = true
}
