// ПОДМЕНА android.os.Build. SDK_INT решает, включит ли общий код размытие (31+) и шейдерный фон (33+).
// Значение выбирается при запуске (RenderMode) и может быть понижено до 30, если окно рисует программно.
package android.os

object Build {
    object VERSION {
        @JvmField @Volatile var SDK_INT: Int = 30
        const val RELEASE = "desktop"
    }
    object VERSION_CODES { const val TIRAMISU = 33 }
    const val MANUFACTURER = "desktop"
    const val MODEL = "Windows"
}
