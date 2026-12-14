package com.volna.music.data.download

import java.io.File

/**
 * Связь записей БД с файлами. Запись удаляется только если файла нет И это достоверно ([DownloadStorage.canTrustMissing]):
 * не идёт перенос и ни один корень, где мог лежать файл (SD-карта), не пропал.
 */
class DownloadFiles(private val dao: DownloadDao, private val storage: DownloadStorage) {

    suspend fun localFile(videoId: String): File? {
        val e = dao.get(videoId) ?: return null
        if (e.status != "DONE") return null
        val f = e.fileName?.let(storage::findAudio)
        if (f != null && f.length() > 0) return f
        if (storage.canTrustMissing()) dao.delete(listOf(videoId))
        return null
    }

    /** Удаляет записи DONE без файлов, если отсутствие достоверно. Возвращает число удалённых. */
    suspend fun dropMissing(): Int {
        if (!storage.canTrustMissing()) return 0
        var n = 0
        for (e in dao.all()) {
            if (e.status == "DONE" && e.fileName?.let(storage::findAudio) == null && storage.canTrustMissing()) {
                dao.delete(listOf(e.videoId)); n++
            }
        }
        return n
    }
}
