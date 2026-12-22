package androidx.compose.ui.platform

import android.view.View
import androidx.compose.runtime.compositionLocalOf

/** ПОДМЕНА LocalView: фиктивный View (isInEditMode = true), чтобы тема пропускала Android-специфичный блок. */
val LocalView = compositionLocalOf { View(null) }
