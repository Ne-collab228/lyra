package com.volna.music.data.download

import android.content.Context
import com.volna.music.data.storage.StoragePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Расположение файлов загрузок: app-specific storage (удаляются вместе с приложением, разрешений не нужно). */
@Singleton
class DownloadStorage @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = StoragePrefs(context)
    private val internalRoot: File = context.filesDir

    /** Корень хранения: внутренняя память или том (SD-карта), выбранный в «Настройки → Память». Если том пропал — внутренняя. */
    val root: File
        get() = prefs.downloadRoot?.takeIf { it.isDirectory || it.mkdirs() } ?: internalRoot
    val audioDir: File get() = File(root, "downloads/audio")
    val coversDir: File get() = File(root, "downloads/covers")

    /** Все каталоги, где могут лежать скачанные файлы (текущий и внутренний). */
    fun allAudioDirs(): List<File> = listOf(audioDir, File(internalRoot, "downloads/audio")).distinct()
    fun allCoversDirs(): List<File> = listOf(coversDir, File(internalRoot, "downloads/covers")).distinct()

    fun partFile(videoId: String) = File(audioDir, "${safe(videoId)}.part")
    fun audioFile(videoId: String, extension: String) = File(audioDir, "${safe(videoId)}.$extension")
    /** Файл ищется в текущем каталоге, затем во внутреннем (после смены места или при недоступной SD-карте). */
    fun audioFile(fileName: String) = File(audioDir, fileName).takeIf { it.exists() }
        ?: File(internalRoot, "downloads/audio/$fileName").takeIf { it.exists() } ?: File(audioDir, fileName)
    fun coverFile(fileName: String) = File(coversDir, fileName).takeIf { it.exists() }
        ?: File(internalRoot, "downloads/covers/$fileName").takeIf { it.exists() } ?: File(coversDir, fileName)
    fun coverTarget(videoId: String) = File(coversDir, "${safe(videoId)}.jpg")

    /** Удаляет все файлы трека: аудио любого расширения, частичный файл и обложку. */
    fun deleteAll(videoId: String) {
        val prefix = safe(videoId) + "."
        allAudioDirs().forEach { d -> d.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() } }
        allCoversDirs().forEach { d -> d.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() } }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
