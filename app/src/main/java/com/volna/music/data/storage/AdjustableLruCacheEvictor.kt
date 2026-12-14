package com.volna.music.data.storage

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicLong

/**
 * LRU-вытеснение как в `LeastRecentlyUsedCacheEvictor`, но с лимитом, который можно менять на лету:
 * [setMaxBytes] применяется сразу (лишнее вытесняется), перезапуск не нужен. [NO_LIMIT] — без ограничения.
 */
@UnstableApi
class AdjustableLruCacheEvictor(initialMaxBytes: Long) : CacheEvictor {
    private val max = AtomicLong(initialMaxBytes)
    private val leastRecentlyUsed = TreeSet<CacheSpan> { a, b ->
        val d = a.lastTouchTimestamp - b.lastTouchTimestamp
        if (d == 0L) a.compareTo(b) else if (d < 0) -1 else 1
    }
    private var currentSize = 0L
    @Volatile private var cache: Cache? = null

    val maxBytes: Long get() = max.get()

    override fun requiresCacheSpanTouches() = true

    override fun onCacheInitialized() = Unit

    @Synchronized
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        this.cache = cache
        if (length != -1L) evict(cache, length)
    }

    @Synchronized
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        this.cache = cache
        leastRecentlyUsed.add(span)
        currentSize += span.length
        evict(cache, 0)
    }

    @Synchronized
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        leastRecentlyUsed.remove(span)
        currentSize -= span.length
    }

    @Synchronized
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Меняет лимит и тут же вытесняет лишнее. */
    fun setMaxBytes(bytes: Long) {
        max.set(bytes)
        val c = cache ?: return
        // Под замком эвиктора только выбираем жертв; removeSpan берёт замок кэша, а колбэки кэша идут
        // в обратном порядке (кэш -> эвиктор), поэтому удаляем вне synchronized (иначе дедлок).
        val victims = synchronized(this) {
            val limit = max.get()
            if (limit == NO_LIMIT) return
            var size = currentSize
            val list = ArrayList<CacheSpan>()
            for (span in leastRecentlyUsed) {
                if (size <= limit) break
                list.add(span)
                size -= span.length
            }
            list
        }
        for (span in victims) runCatching { c.removeSpan(span) }.onFailure {
            synchronized(this) { if (leastRecentlyUsed.remove(span)) currentSize -= span.length }
        }
    }

    private fun evict(cache: Cache, requiredSpace: Long) {
        val limit = max.get()
        if (limit == NO_LIMIT) return
        while (currentSize + requiredSpace > limit && leastRecentlyUsed.isNotEmpty()) {
            val first = leastRecentlyUsed.first()
            runCatching { cache.removeSpan(first) }.onFailure { leastRecentlyUsed.remove(first); currentSize -= first.length }
        }
    }

    companion object {
        const val NO_LIMIT = Long.MAX_VALUE
        const val DEFAULT_BYTES = 512L * 1024 * 1024
    }
}
