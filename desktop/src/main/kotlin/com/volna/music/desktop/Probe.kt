package com.volna.music.desktop

import androidx.compose.material3.Text
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.theme.VolnaTheme

/** Проверка графики без остального приложения: java -cp … com.volna.music.desktop.ProbeKt [theme] */
fun main(args: Array<String>) = application {
    Window(onCloseRequest = ::exitApplication, title = "probe") {
        if (args.isNotEmpty()) VolnaTheme(ThemeMode.AURA) { Text("Привет, Lyra") } else Text("Hello Lyra")
    }
}
