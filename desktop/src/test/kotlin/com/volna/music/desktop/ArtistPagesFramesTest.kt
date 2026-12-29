@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.compose.ui.unit.Density
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.NavProbe
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.model.AlbumSummary
import com.volna.music.domain.model.BrowseEndpoint
import com.volna.music.domain.model.BrowseItem
import com.volna.music.domain.model.Page
import com.volna.music.domain.model.Section
import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import javax.swing.SwingUtilities

/** «Синглы и выпуски» и «Все треки» в окне ПК на демо-данных; кадры ложатся в build/frames. */
class ArtistPagesFramesTest {
    private val demo = DemoMusic()
    private val releases = demo.albums.sortedByDescending { it.year }.map { AlbumSummary(it.id, it.title, it.artists, it.year, null, it.type) }
    private var releasesAsked = 0

    private val music = object : MusicRepository by demo {
        override suspend fun browsePage(endpoint: BrowseEndpoint, continuation: String?) =
            Page(listOf(Section("", null, releases.map { BrowseItem.AlbumItem(it) })))

        override suspend fun artistReleases(artistId: String, continuation: String?): Page<AlbumSummary> {
            releasesAsked++
            return Page(releases)
        }
    }

    @Test(timeout = 120_000) fun releasesGridAndAllTracks() {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        // свой файл настроек: второй AppContainer в той же JVM не может открыть тот же DataStore
        val prefs = File.createTempFile("frames", ".preferences_pb").apply { delete(); deleteOnExit() }
        container.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        var nav: AppNavState? = null
        NavProbe.listener = { nav = it }
        var scene: ImageComposeScene? = null
        var frame = 0L
        fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
        fun frames(n: Int = 60) = repeat(n) {
            ui { frame += 50_000_000L; scene!!.render(frame) }
            Thread.sleep(20)
        }
        fun shot(name: String) = ui {
            frame += 50_000_000L
            val png = scene!!.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File("build/frames").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        }
        try {
            DemoMode.install(container)
            container.registry.bind<MusicRepository> { music }
            ui { scene = ImageComposeScene(1600, 1000, Density(1.25f)) { LyraRoot(container, BackDispatcher()) } }
            var waited = 0
            while (nav == null && waited++ < 100) frames(5)
            ui { nav!!.push(Route.Browse("MPADDEMO_A0", null, "Синглы и выпуски")) }
            frames()
            shot("artist-releases-grid-pc")
            ui { nav!!.back(); nav!!.push(Route.ArtistTracks("DEMO_A0")) }
            frames(100)
            shot("artist-all-tracks-pc")
            assertEquals(Route.ArtistTracks("DEMO_A0"), nav!!.top)
            assertTrue(releasesAsked > 0)
        } finally {
            NavProbe.listener = null
            ui { scene?.close() }
            container.close()
        }
    }
}
