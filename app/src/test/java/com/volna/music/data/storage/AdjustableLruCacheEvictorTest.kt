package com.volna.music.data.storage

import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AdjustableLruCacheEvictorTest {
    @get:Rule val tmp = TemporaryFolder()
    private var cache: SimpleCache? = null

    @After fun tearDown() { cache?.release() }

    private fun put(c: SimpleCache, key: String, bytes: Int) {
        val hole = c.startReadWrite(key, 0, bytes.toLong())
        val f = c.startFile(key, 0, bytes.toLong())
        f.writeBytes(ByteArray(bytes))
        c.commitFile(f, bytes.toLong())
        c.releaseHoleSpan(hole)
    }

    @Test fun `limit applies on the fly without restart`() {
        val evictor = AdjustableLruCacheEvictor(10_000)
        val c = SimpleCache(tmp.newFolder(), evictor, StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext())).also { cache = it }
        listOf("a", "b", "c", "d").forEach { put(c, it, 1_000) }
        assertEquals(4_000L, c.cacheSpace)
        evictor.setMaxBytes(2_000)
        assertTrue("после снижения лимита кэш ужат: ${c.cacheSpace}", c.cacheSpace <= 2_000)
        // Новый лимит работает и дальше.
        put(c, "e", 1_000); put(c, "f", 1_000)
        assertTrue(c.cacheSpace <= 2_000)
        evictor.setMaxBytes(AdjustableLruCacheEvictor.NO_LIMIT)
        listOf("g", "h", "i").forEach { put(c, it, 1_000) }
        assertTrue(c.cacheSpace >= 4_000)
    }
}
