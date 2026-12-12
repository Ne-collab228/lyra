package com.volna.music.wave

import android.util.Log

/** Логирование модуля волны; в JVM-тестах android.util.Log не реализован — тогда сообщение просто теряется. */
internal object WaveLog {
    private const val TAG = "Wave"

    fun warn(message: String, error: Throwable? = null) {
        try { Log.w(TAG, message, error) } catch (_: Throwable) { if (System.getenv("WAVE_LOG") != null) { System.err.println("WAVELOG $message"); error?.printStackTrace() } }
    }
}
