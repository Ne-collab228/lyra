package com.volna.music.ui.screens.stats

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Отдаёт файл экспорта в системное меню «Поделиться» (через FileProvider, только cache/exports). */
fun shareExportFile(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Статистика Lyra")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Экспорт статистики").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
