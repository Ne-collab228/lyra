package com.volna.music.desktop.remote

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * «Управление из Minecraft»: запуск и остановка вместе с приложением и по переключателю в настройках.
 * Всё в отдельном потоке — интерфейс не ждёт ни сокета, ни диска; сбой здесь не мешает Lyra.
 */
class MinecraftRemote internal constructor(
    private val dataDir: Path,
    private val deps: (show: () -> Boolean) -> RemoteDeps,
    private val log: (String) -> Unit,
) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyra-remote").apply { isDaemon = true } }
    private var server: RemoteServer? = null
    private var control: RemoteControl? = null

    /** Вывести окно вперёд (команда `show`); задаётся окном приложения. */
    @Volatile var onShow: (() -> Unit)? = null

    fun setEnabled(enabled: Boolean) {
        if (worker.isShutdown) return
        worker.execute {
            try { if (enabled) start() else stop() }
            catch (e: Throwable) { log("Управление из Minecraft: не удалось переключить (${e.javaClass.simpleName})"); stop() }
        }
    }

    private fun start() {
        if (server != null) return
        val c = RemoteControl(deps { onShow?.let { it(); true } ?: false })
        control = c
        server = RemoteServer(dataDir, c, log).also { it.start() }
        log("Управление из Minecraft включено")
    }

    private fun stop() {
        if (server == null && control == null) {
            // файл от прошлого запуска, оборвавшегося без уборки
            runCatching { Files.deleteIfExists(dataDir.resolve("remote.port")) }
            return
        }
        runCatching { server?.close() }
        runCatching { control?.close() }
        server = null; control = null
        log("Управление из Minecraft выключено")
    }

    override fun close() {
        if (worker.isShutdown) return
        // не включали — чужой remote.port не трогаем (его мог записать работающий рядом экземпляр)
        worker.execute { if (server != null || control != null) stop() }
        worker.shutdown()
        worker.awaitTermination(500, TimeUnit.MILLISECONDS)
    }
}
