// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/screens/stats/ShareExport.kt: файл экспорта показывается в Проводнике.
package com.volna.music.ui.screens.stats

import android.content.Context
import android.content.Intent
import java.io.File

fun shareExportFile(context: Context, file: File, mime: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW).also { it.dataString = file.absolutePath })
}
