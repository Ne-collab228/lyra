package com.volna.music.data.storage

import android.content.Context
import java.io.File

/**
 * Небольшие настройки памяти, которые нужны ещё до Hilt/DataStore (кэш стриминга и каталог загрузок
 * создаются на потоках плеера) — поэтому SharedPreferences, читаются синхронно из кэша в памяти.
 */
class StoragePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("volna_storage", Context.MODE_PRIVATE)

    /** Лимит кэша стриминга в байтах; [AdjustableLruCacheEvictor.NO_LIMIT] — без лимита. */
    var streamLimitBytes: Long
        get() = prefs.getLong(KEY_STREAM_LIMIT, AdjustableLruCacheEvictor.DEFAULT_BYTES)
        set(v) { prefs.edit().putLong(KEY_STREAM_LIMIT, v).apply() }

    /** Корень хранения скачанного (внутри — downloads/audio и downloads/covers); null — внутренняя память. */
    var downloadRoot: File?
        get() = prefs.getString(KEY_DOWNLOAD_ROOT, null)?.let(::File)
        set(v) { prefs.edit().apply { if (v == null) remove(KEY_DOWNLOAD_ROOT) else putString(KEY_DOWNLOAD_ROOT, v.path) }.apply() }

    companion object {
        private const val KEY_STREAM_LIMIT = "stream_limit_bytes"
        private const val KEY_DOWNLOAD_ROOT = "download_root"
    }
}
