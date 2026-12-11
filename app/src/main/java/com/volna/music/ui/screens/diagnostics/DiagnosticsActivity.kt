package com.volna.music.ui.screens.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import dagger.hilt.android.AndroidEntryPoint

/** Отдельная точка входа («Волна · проверка») для тестового APK. MainActivity не затрагивает. */
@AndroidEntryPoint
class DiagnosticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                DiagnosticsScreen(onBack = { finish() })
            }
        }
    }
}
