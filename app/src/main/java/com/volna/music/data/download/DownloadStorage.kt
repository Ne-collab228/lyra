package com.volna.music.data.download

import android.content.Context
import com.volna.music.data.storage.StoragePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Расположение файлов загрузок: app-specific storage (удаляются вместе с приложением, разрешений не нужно). */
@Singleton
open class DownloadStorage @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = StoragePrefs(context)
    private val internalRoot: File = context.filesDir

    private val _moving = MutableStateFlow(false)
    /** Идёт перенос файлов между томами: воркеры загрузок ждут его окончания, записи не удаляются. */
    val movingFlow: StateFlow<Boolean> = _moving.asStateFlow()
    var moving: Boolean
        get() = _moving.value
        set(v) { _moving.value = v }

    /** Тома из getExternalFilesDirs (только смонтированные). */
    protected open fun externalRoots(): List<File> =
        runCatching { context.getExternalFilesDirs(null) }.getOrNull().orEmpty().filterNotNull()

    /** Все корни, где могут лежать файлы: текущий, внутренний, цель переноса, запомненные и смонтированные тома. */
    fun allRoots(): List<File> =
        (listOf(root, internalRoot) + listOfNotNull(prefs.pendingRoot) + prefs.knownRoots.map(::File) + externalRoots()).distinct()

    /**
     * Можно ли считать, что файла нет на самом деле: не идёт перенос и все корни, где что-то могло лежать
     * (текущий, цель переноса, запомненные), доступны. Иначе (SD не смонтирована) запись удалять нельзя.
     */
    fun canTrustMissing(): Boolean {
        if (moving) return false
        val roots = listOfNotNull(prefs.downloadRoot, prefs.pendingRoot) + prefs.knownRoots.map(::File)
        return roots.all { it.isDirectory }
    }

    fun findAudio(fileName: String): File? = allRoots().firstNotNullOfOrNull { File(it, "downloads/audio/$fileName").takeIf { f -> f.isFile } }
    fun findCover(fileName: String): File? = allRoots().firstNotNullOfOrNull { File(it, "downloads/covers/$fileName").takeIf { f -> f.isFile } }

    /** Корень хранения: внутренняя память или том (SD-карта), выбранный в «Настройки → Память». Если том пропал — внутренняя. */
    val root: File
        get() = prefs.downloadRoot?.takeIf { it.isDirectory } ?: internalRoot
    val audioDir: File get() = File(root, "downloads/audio")
    val coversDir: File get() = File(root, "downloads/covers")

    /** Все каталоги, где могут лежать скачанные файлы (текущий и внутренний). */
    fun allAudioDirs(): List<File> = allRoots().map { File(it, "downloads/audio") }.filter { it.isDirectory || it == audioDir }.distinct()
    fun allCoversDirs(): List<File> = allRoots().map { File(it, "downloads/covers") }.filter { it.isDirectory || it == coversDir }.distinct()

    fun partFile(videoId: String) = File(audioDir, "${safe(videoId)}.part")
    fun audioFile(videoId: String, extension: String) = File(audioDir, "${safe(videoId)}.$extension")
    /** Файл ищется в текущем каталоге, затем во внутреннем (после смены места или при недоступной SD-карте). */
    fun audioFile(fileName: String) = findAudio(fileName) ?: File(audioDir, fileName)
    fun coverFile(fileName: String) = findCover(fileName) ?: File(coversDir, fileName)
    fun coverTarget(videoId: String) = File(coversDir, "${safe(videoId)}.jpg")

    /** Удаляет все файлы трека: аудио любого расширения, частичный файл и обложку. */
    fun deleteAll(videoId: String) {
        val prefix = safe(videoId) + "."
        allAudioDirs().forEach { d -> d.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() } }
        allCoversDirs().forEach { d -> d.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() } }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
