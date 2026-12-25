package com.volna.music.desktop

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit

/**
 * Архив классов (CDS): разобранные и проверенные классы Java и Lyra в одном файле `app\lyra.jsa`, который JVM
 * отображает в память вместо разбора jar. Запуск с ним заметно короче.
 *
 * Java сверяет с архивом полные пути, размеры и даты jar, поэтому построить его можно только на компьютере пользователя,
 * из уже установленных файлов: это делает установщик (`Lyra.exe --build-cds`). Список классов (`app\lyra.classlist`)
 * кладётся в программу при сборке. Подключает архив строка `-XX:SharedArchiveFile` в Lyra.cfg; если файла нет, он
 * испорчен или от других jar, Java молча запускается без него. Новая версия стирает папку app вместе с архивом.
 */
object StartupArchive {
    /** Служебный ключ Lyra.exe: построить архив и выйти. */
    const val KEY = "--build-cds"
    const val ARCHIVE = "lyra.jsa"
    const val CLASS_LIST = "lyra.classlist"
    private const val TIMEOUT_MIN = 5L

    /** Код выхода: 0 — архив построен, 1 — нет (Lyra будет работать без него). Окон и журнала нет, данные пользователя не трогаются. */
    fun build(): Int = runCatching {
        val exe = listOfNotNull(System.getProperty("jpackage.app-path"), ProcessHandle.current().info().command().orElse(null))
            .firstOrNull { File(it).isFile && File(it).name.equals("Lyra.exe", ignoreCase = true) } ?: return 1
        val appDir = File(System.getProperty("java.class.path").substringBefore(File.pathSeparator)).absoluteFile.parentFile
        if (build(appDir, listOf(exe))) 0 else 1
    }.getOrDefault(1)

    /**
     * Запускает [command] ещё раз в режиме записи архива. Параметры идут через `_JAVA_OPTIONS`: эта переменная читается
     * после строк Lyra.cfg и потому сильнее их. Пути относительные (папка app — рабочая), так что кириллица и пробелы
     * в пути к программе на параметры не влияют. Пишется во временный файл: оборванная запись не заменит рабочий архив.
     */
    internal fun build(appDir: File, command: List<String>): Boolean {
        if (!File(appDir, CLASS_LIST).isFile) return false
        val tmp = File(appDir, "$ARCHIVE.tmp")
        remove(tmp)
        val builder = ProcessBuilder(command).directory(appDir)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        builder.environment()["_JAVA_OPTIONS"] = dumpOptions()
        val process = builder.start()
        val finished = process.waitFor(TIMEOUT_MIN, TimeUnit.MINUTES)
        if (!finished) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        }
        val target = File(appDir, ARCHIVE)
        val ok = finished && process.exitValue() == 0 && tmp.length() > 0 && run {
            tmp.setWritable(true) // Java помечает архив «только чтение»: тогда его не удалить ни здесь, ни деинсталлятору
            flush(tmp) && (!target.exists() || remove(target)) && tmp.renameTo(target)
        }
        if (!ok) remove(tmp)
        return ok
    }

    internal fun dumpOptions(): String =
        "-Xshare:dump -XX:SharedArchiveFile=$ARCHIVE.tmp -XX:SharedClassListFile=$CLASS_LIST -Xlog:disable"

    /** Содержимое на диск до переименования: иначе после сбоя питания под рабочим именем мог бы оказаться пустой файл. */
    private fun flush(file: File): Boolean = runCatching {
        FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
    }.isSuccess

    private fun remove(file: File): Boolean {
        file.setWritable(true)
        return !file.exists() || file.delete()
    }
}
