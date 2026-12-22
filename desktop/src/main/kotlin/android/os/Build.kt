// ПОДМЕНА android.os.Build: desktop ведёт себя как «Android 13 (API 33)»: общий код включает размытие и шейдерный фон.
package android.os

object Build {
    object VERSION { const val SDK_INT = 30; const val RELEASE = "desktop" }
    object VERSION_CODES { const val TIRAMISU = 33 }
    const val MANUFACTURER = "desktop"
    const val MODEL = "Windows"
}
