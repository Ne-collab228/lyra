package com.volna.music.desktop.platform

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.atomic.AtomicReference

private interface JobApi : StdCallLibrary {
    fun CreateJobObjectW(attributes: Pointer?, name: Pointer?): Pointer?
    fun SetInformationJobObject(job: Pointer, infoClass: Int, info: Pointer, length: Int): Boolean
    fun AssignProcessToJobObject(job: Pointer, process: Pointer): Boolean
    fun OpenProcess(access: Int, inherit: Boolean, pid: Int): Pointer?
    fun CloseHandle(handle: Pointer): Boolean
}

/**
 * Job Object Windows с KILL_ON_JOB_CLOSE: процесс и всё, что он запустит после назначения, завершаются при [close]
 * и тогда, когда наш процесс исчезает любым способом (дескриптор закрывает система). Вложенные job самого браузера
 * разрешены с Windows 8.
 */
internal class KillOnCloseJob private constructor(private val api: JobApi, handle: Pointer) : AutoCloseable {
    private val handle = AtomicReference<Pointer?>(handle)

    override fun close() { handle.getAndSet(null)?.let { api.CloseHandle(it) } }

    companion object {
        private const val EXTENDED_LIMIT_CLASS = 9
        /** JOBOBJECT_EXTENDED_LIMIT_INFORMATION на x64 и смещение поля LimitFlags в нём. */
        private const val EXTENDED_LIMIT_SIZE = 144
        private const val LIMIT_FLAGS_OFFSET = 16L
        private const val KILL_ON_JOB_CLOSE = 0x2000
        private const val PROCESS_TERMINATE_AND_SET_QUOTA = 0x0101

        /** null, если не Windows или система отказала: тогда остаётся обычное завершение. */
        fun attach(process: Process, log: (String) -> Unit): KillOnCloseJob? {
            if (!isWindows()) return null
            return try {
                val api = Native.load("kernel32", JobApi::class.java)
                val job = api.CreateJobObjectW(null, null) ?: return null.also { log("job для браузера не создан") }
                val result = KillOnCloseJob(api, job)
                val info = Memory(EXTENDED_LIMIT_SIZE.toLong()).apply { clear(); setInt(LIMIT_FLAGS_OFFSET, KILL_ON_JOB_CLOSE) }
                // дескриптор process держит Java, поэтому этот PID не может достаться другому процессу
                val target = api.OpenProcess(PROCESS_TERMINATE_AND_SET_QUOTA, false, process.pid().toInt())
                val ok = target != null && api.SetInformationJobObject(job, EXTENDED_LIMIT_CLASS, info, EXTENDED_LIMIT_SIZE) &&
                    api.AssignProcessToJobObject(job, target)
                target?.let { api.CloseHandle(it) }
                if (ok) result else { log("браузер не помещён в job"); result.close(); null }
            } catch (e: Throwable) {
                log("job для браузера недоступен: ${e.javaClass.simpleName}")
                null
            }
        }
    }
}
