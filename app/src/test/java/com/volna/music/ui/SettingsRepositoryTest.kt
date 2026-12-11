package com.volna.music.ui

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.volna.music.data.settings.SearchHistoryStoreImpl
import com.volna.music.data.settings.SettingsRepositoryImpl
import com.volna.music.domain.*
import com.volna.music.domain.model.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }

    private fun store() =
        PreferenceDataStoreFactory.create(scope = scope) { java.io.File(tmp.root, "${java.util.UUID.randomUUID()}.preferences_pb") }

    @Test fun defaultsWhenEmpty() {
        val repo = SettingsRepositoryImpl(store(), scope)
        assertEquals(AppSettings(), repo.settings.value)
    }

    @Test fun roundTripsAllFields() = runBlocking {
        val ds = store()
        val repo = SettingsRepositoryImpl(ds, scope)
        val want = AppSettings(
            streamQualityWifi = AudioQuality.MAX, streamQualityMobile = AudioQuality.LOW,
            downloadQuality = null, downloadWifiOnly = false, storageLimitMb = 2048,
            autoDownloadLiked = true, sendHistoryToYoutube = false, theme = ThemeMode.LIGHT,
            wave = WaveSettings(WaveActivity.WORK, WaveCharacter.DISCOVER, WaveMood.CALM, WaveLanguage.INSTRUMENTAL),
            onboardingDone = true,
        )
        repo.update { want }
        val again = SettingsRepositoryImpl(ds, scope)
        assertEquals(want, again.settings.value)
    }

    @Test fun nullWaveFieldsAreCleared() = runBlocking {
        val repo = SettingsRepositoryImpl(store(), scope)
        repo.update { it.copy(wave = WaveSettings(activity = WaveActivity.ROAD, mood = WaveMood.SAD)) }
        repo.update { it.copy(wave = WaveSettings()) }
        val flow = repo.settings.first { it.wave == WaveSettings() }
        assertNull(flow.wave.activity)
        assertNull(flow.wave.mood)
    }

    @Test fun searchHistoryDedupesAndLimits() = runBlocking {
        val h = SearchHistoryStoreImpl(store())
        h.add("a"); h.add("b"); h.add("A"); h.add("  ")
        assertEquals(listOf("A", "b"), h.queries.first())
        for (i in 1..30) h.add("q$i")
        assertEquals(15, h.queries.first().size)
        assertEquals("q30", h.queries.first().first())
        h.remove("q30")
        assertFalse(h.queries.first().contains("q30"))
        h.clear()
        assertTrue(h.queries.first().isEmpty())
    }
}
