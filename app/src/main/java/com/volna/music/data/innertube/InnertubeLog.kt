package com.volna.music.data.innertube

import android.util.Log

/**
 * Логирование сбоев парсинга. В JVM-тестах android.util.Log недоступен, поэтому есть подменяемый [sink].
 */
object InnertubeLog {
    private const val TAG = "Innertube"

    @Volatile
    var sink: (level: Int, message: String, error: Throwable?) -> Unit = { level, message, error ->
        try {
            if (level >= Log.WARN) Log.w(TAG, message, error) else Log.d(TAG, message, error)
        } catch (_: Throwable) {
            System.err.println("[$TAG] $message" + (error?.let { ": $it" } ?: ""))
        }
    }

    fun warn(message: String, error: Throwable? = null) = sink(Log.WARN, message, error)
    fun debug(message: String) = sink(Log.DEBUG, message, null)
}
