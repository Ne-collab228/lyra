@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.volna.music.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.volna.music.desktop.clip.ClipMedia
import com.volna.music.desktop.clip.RangeServer
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.QueueSource
import com.volna.music.domain.model.Track
import kotlinx.coroutines.delay
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

/**
 * По журналу пользователя: клип показан, трек быстро сменился дважды, дальше клипа нет. Плеер развёрнут всё время.
 * Настоящий поиск и показ клипа (ролик с локального сервера); после отказа обычный плеер должен вернуться и нажиматься.
 */
class ClipLostReproTest {
    private var scene: ImageComposeScene? = null
    private var frame = 0L
    private var time = 0L

    private fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
    private fun frames(n: Int = 20) = repeat(n) {
        ui { frame += 50_000_000L; scene!!.render(frame) }
        Thread.sleep(10)
    }
    private fun labels(): List<Pair<String, Rect>> {
        val found = ArrayList<Pair<String, Rect>>()
        fun walk(n: SemanticsNode) {
            val texts = n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
            val descriptions = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            (texts + descriptions).forEach { found += it to n.boundsInRoot }
            n.children.forEach(::walk)
        }
        ui { scene!!.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) } }
        return found
    }
    private fun has(label: String) = labels().any { it.first == label }
    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 30_000
        while (!condition()) { check(System.currentTimeMillis() < until) { "не дождались: $what" }; frames(3) }
    }
    private fun click(label: String) {
        val at = labels().first { it.first == label }.second.center
        for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
            time += 20
            ui { scene!!.sendPointerEvent(type, at, timeMillis = time, button = PointerButton.Primary) }
            frames(2)
        }
        time += 20
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f), timeMillis = time) }
        frames(15)
    }

    private fun repro(width: Int, height: Int, density: Float) {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val tracks = DemoMusic().allTracks.take(8)
        val server = RangeServer(ClipMedia.bytes("frames.mp4"))
        val container = AppContainer()
        val prefs = File.createTempFile("repro", ".preferences_pb").apply { delete(); deleteOnExit() }
        container.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        try {
            DemoMode.install(container)
            container.registry.bind<ClipResolver> {
                object : ClipResolver {
                    override suspend fun clip(track: Track): ClipStream? = when (track.videoId) {
                        tracks[0].videoId -> server.stream(track.videoId, length = server.size)
                        tracks[1].videoId -> { delay(20_000); null }
                        else -> null
                    }
                    override fun invalidate(trackId: String) {}
                }
            }
            val surface = container.clips.surface
            ui { scene = ImageComposeScene(width, height, Density(density)) { LyraRoot(container, BackDispatcher()) } }
            frames()
            container.player.playQueue(tracks, 0, QueueSource.Other)
            waitFor("трек") { has("Открыть плеер") && container.player.state.value.current != null }
            click("Открыть плеер")
            waitFor("клип показан, чистый вид") { surface.visible && !has("Таймер сна") }
            // две смены подряд: у второго трека клип не успевает, у третьего его нет
            container.player.next()
            frames(8)
            container.player.next()
            waitFor("третий трек") { container.player.state.value.current?.videoId == tracks[2].videoId }
            waitFor("обычный плеер вернулся") { has("Таймер сна") && has("Не нравится") }
            frames(30)
            File("build/frames/lyrics-over-clip").apply { mkdirs() }.resolve("repro-${width}x$height-${(density * 100).toInt()}.png")
                .writeBytes(run { var png = ByteArray(0); ui { frame += 50_000_000L; png = scene!!.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes }; png })
            val shown = labels()
            for (label in listOf("Очередь", "Текст", "Таймер сна", "Не нравится")) {
                val at = shown.firstOrNull { it.first == label }?.second
                assertTrue("«$label» не видно: $at", at != null && at.width > 10f && at.height > 10f && at.right <= width && at.bottom <= height)
            }
            assertTrue("очереди нет", shown.any { it.first.startsWith("Очередь · ") })
            click("Текст")
            waitFor("вкладка «Текст» нажимается") { has("Тише, тише, ветер, не буди тишину") || has("Город засыпает, гаснут окна одно за одним") }
            click("Очередь")
            assertTrue("вкладка «Очередь» не нажимается", labels().any { it.first.startsWith("Очередь · ") })
            click("Таймер сна")
            assertTrue("таймер сна не нажимается", has("30 мин"))
        } finally {
            ui { scene?.close(); scene = null }
            container.close()
            server.close()
        }
    }

    /** Наименьшее окно (960×600) при масштабе экрана 125 %. */
    @Test(timeout = 180_000) fun smallestAt125() = repro(1200, 750, 1.25f)

    /** Развёрнутое на 1920×1080 окно при 150 %. */
    @Test(timeout = 180_000) fun maximizedAt150() = repro(1920, 1010, 1.5f)

    @Test(timeout = 180_000) fun usualAt125() = repro(1600, 1000, 1.25f)
}
