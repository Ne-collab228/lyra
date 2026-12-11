package com.volna.music.data.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Расположение файлов загрузок: app-specific storage (удаляются вместе с приложением, разрешений не нужно). */
@Singleton
class DownloadStorage @Inject constructor(@ApplicationContext context: Context) {
    val audioDir: File = File(context.filesDir, "downloads/audio")
    val coversDir: File = File(context.filesDir, "downloads/covers")

    fun partFile(videoId: String) = File(audioDir, "${safe(videoId)}.part")
    fun audioFile(videoId: String, extension: String) = File(audioDir, "${safe(videoId)}.$extension")
    fun audioFile(fileName: String) = File(audioDir, fileName)
    fun coverFile(fileName: String) = File(coversDir, fileName)
    fun coverTarget(videoId: String) = File(coversDir, "${safe(videoId)}.jpg")

    /** Удаляет все файлы трека: аудио любого расширения, частичный файл и обложку. */
    fun deleteAll(videoId: String) {
        val prefix = safe(videoId) + "."
        audioDir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
        coversDir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
