package com.volna.music.desktop

import com.volna.music.desktop.log.AppLog

/**
 * Время запуска по этапам: одна строка в журнале, миллисекунды от старта процесса Lyra.exe (щелчка по ярлыку).
 * Нужна, чтобы по журналу пользователя было видно, на что ушёл запуск.
 */
object StartupTrace {
    private val origin: Long by lazy {
        val self = ProcessHandle.current()
        // Lyra.exe поднимает JVM в дочернем процессе того же файла: щелчок — это старт родителя
        val command = self.info().command().orElse("")
        val launcher = self.parent().filter { it.info().command().orElse(null) == command }.orElse(self)
        launcher.info().startInstant().map { it.toEpochMilli() }.orElse(System.currentTimeMillis())
    }
    private val marks = LinkedHashMap<String, Long>()
    @Volatile private var reported = false
    /** Вызывается один раз, когда нарисован первый кадр каркаса (убрать заставку). */
    @Volatile var onFirstFrame: () -> Unit = {}

    /** Запуск без окна (в трей): замерять нечего. */
    fun skip() { reported = true }

    /** Отмечает этап; повторный вызов с тем же именем ничего не меняет. */
    fun mark(name: String) {
        if (reported) return
        synchronized(marks) { marks.getOrPut(name) { System.currentTimeMillis() - origin } }
    }

    /** Отмечает последний этап и пишет всё в журнал. */
    fun finish(name: String) {
        if (reported) return
        mark(name)
        reported = true
        // «sharing» — JVM взяла классы из архива (см. StartupArchive)
        val archive = if (System.getProperty("java.vm.info").orEmpty().contains("sharing")) "да" else "нет"
        AppLog.i("Lyra", "Запуск по этапам, мс от щелчка: " + synchronized(marks) { marks.entries.joinToString(", ") { "${it.key} ${it.value}" } } + "; архив классов: $archive")
        onFirstFrame()
    }
}
