package com.volna.music.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.volna.music.data.storage.DownloadedFile
import com.volna.music.data.storage.QualityUsage
import com.volna.music.data.storage.StorageBreakdown
import com.volna.music.data.storage.StorageCategory
import com.volna.music.data.storage.StorageVolume
import com.volna.music.domain.ThemeMode
import com.volna.music.ui.components.AuraBackground
import com.volna.music.ui.components.BrandAura
import com.volna.music.ui.components.LocalChromeBottomPadding
import com.volna.music.ui.components.LocalWaveFrozenTime
import com.volna.music.ui.components.LocalWaveRenderMode
import com.volna.music.ui.components.WaveRenderMode
import com.volna.music.ui.components.glass
import com.volna.music.ui.screens.storage.DownloadSort
import com.volna.music.ui.screens.storage.DownloadsUi
import com.volna.music.ui.screens.storage.MoveProgress
import com.volna.music.ui.screens.storage.StorageContent
import com.volna.music.ui.screens.storage.StorageDownloadsContent
import com.volna.music.ui.screens.storage.StorageEntryRow
import com.volna.music.ui.screens.storage.StorageUi
import com.volna.music.ui.theme.VolnaTheme
import com.volna.music.ui.theme.volna
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Скриншоты «Настройки → Память» в docs/screenshots/ и логика списка скачанного. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class StorageScreenshotsTest {
    @get:Rule val rule = createComposeRule()
    private val dir = File(System.getProperty("roborazzi.output.dir") ?: "build/screenshots")

    private fun shot(name: String, theme: ThemeMode = ThemeMode.BLACK, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalWaveRenderMode provides WaveRenderMode.Canvas, LocalWaveFrozenTime provides 2.4f, LocalChromeBottomPadding provides 24.dp) {
                VolnaTheme(theme) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            if (MaterialTheme.volna.isDark) AuraBackground(BrandAura, Modifier.fillMaxSize())
                            content()
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File(dir, "$name.png").path)
    }

    private val mb = 1024L * 1024

    private val files = listOf(
        DownloadedFile("a1", "Midnight Current", "Lumen Drift", "HIGH", 9L * mb, 5, null),
        DownloadedFile("a2", "Северный Берег", "Приливы", "MAX", 21L * mb, 4, null),
        DownloadedFile("a3", "Glass Hours", "Lumen Drift", "NORMAL", 4L * mb, 3, null),
        DownloadedFile("a4", "Тихий свет", "Аврора", "HIGH", 11L * mb, 2, null),
        DownloadedFile("a5", "Low Tide", "Northern Shore", "LOW", 2L * mb, 1, null),
    )

    private val ui = StorageUi(
        breakdown = StorageBreakdown(
            bytes = mapOf(
                StorageCategory.DOWNLOADS to 842L * mb, StorageCategory.STREAM to 318L * mb, StorageCategory.IMAGES to 96L * mb,
                StorageCategory.APP_DATA to 24L * mb, StorageCategory.OTHER to 11L * mb,
            ),
            freeBytes = 38L * 1024 * mb, totalBytes = 128L * 1024 * mb,
        ),
        downloads = files,
        byQuality = listOf(QualityUsage("MAX", 21, 520L * mb), QualityUsage("HIGH", 17, 260L * mb), QualityUsage("NORMAL", 4, 62L * mb)),
        streamLimitBytes = 512L * mb, downloadLimitMb = 2048,
        volumes = listOf(
            StorageVolume("Внутренняя память", null, 38L * 1024 * mb, 128L * 1024 * mb, false),
            StorageVolume("SD-карта", File("/sd"), 50L * 1024 * mb, 64L * 1024 * mb, true),
        ),
    )

    @Composable
    private fun Content(ui: StorageUi) = StorageContent(ui, {}, {}, {}, {}, {}, { _, _ -> })

    @Test fun storage() = shot("storage") { Content(ui) }

    @Test fun storageLight() = shot("storage_light", ThemeMode.LIGHT) { Content(ui) }

    @Test fun storageLoading() = shot("storage_loading") { Content(StorageUi()) }

    @Test fun storageMoving() = shot("storage_moving") { Content(ui.copy(move = MoveProgress("SD-карта", 310L * mb, 842L * mb))) }

    @Test fun downloadsList() = shot("storage_downloads") {
        StorageDownloadsContent(DownloadsUi(files, true, DownloadSort.SIZE, setOf("a2", "a4")), {}, {}, {}, {}, {}, {})
    }

    @Test fun downloadsListLight() = shot("storage_downloads_light", ThemeMode.LIGHT) {
        StorageDownloadsContent(DownloadsUi(files, true, DownloadSort.DATE), {}, {}, {}, {}, {}, {})
    }

    @Test fun downloadsListPlaying() = shot("storage_downloads_playing") {
        StorageDownloadsContent(DownloadsUi(files, true, DownloadSort.DATE), {}, {}, {}, {}, {}, {}, nowVideoId = "a2", nowPlaying = false)
    }

    private fun entry(name: String, theme: ThemeMode) = shot(name, theme) {
        Column(Modifier.padding(16.dp).padding(top = 48.dp)) {
            val shape = RoundedCornerShape(28.dp)
            Column(Modifier.fillMaxWidth().clip(shape).glass(shape, density = 0.45f)) { StorageEntryRow(184L * mb, {}) }
        }
    }

    @Test fun settingsEntryRow() = entry("settings_storage_entry", ThemeMode.BLACK)

    @Test fun settingsEntryRowLight() = entry("settings_storage_entry_light", ThemeMode.LIGHT)

    @Test fun downloadsSortAndSelection() {
        val u = DownloadsUi(files, true)
        assertEquals(listOf("a1", "a2", "a3", "a4", "a5"), u.copy(sort = DownloadSort.DATE).sorted.map { it.videoId })
        assertEquals(listOf("a2", "a4", "a1", "a3", "a5"), u.copy(sort = DownloadSort.SIZE).sorted.map { it.videoId })
        assertEquals(listOf("a3", "a5", "a1", "a2", "a4"), u.copy(sort = DownloadSort.TITLE).sorted.map { it.videoId })
        val sel = u.copy(selected = setOf("a2", "a4"))
        assertEquals(32L * mb, sel.selectedBytes)
        assertEquals(true, sel.selecting)
    }
}
