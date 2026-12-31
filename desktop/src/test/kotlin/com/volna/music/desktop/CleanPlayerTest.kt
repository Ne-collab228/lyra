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
import com.volna.music.desktop.debug.DemoMode
import com.volna.music.desktop.debug.DemoMusic
import com.volna.music.desktop.di.AppContainer
import com.volna.music.desktop.ui.BackDispatcher
import com.volna.music.desktop.ui.CLEAN_HOLD_MS
import com.volna.music.desktop.ui.LyraRoot
import com.volna.music.desktop.ui.cleanPlace
import com.volna.music.domain.ClipResolver
import com.volna.music.domain.ClipStream
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.Track
import com.volna.music.domain.QueueSource
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.swing.SwingUtilities

/**
 * Развёрнутый плеер с клипом: всё, кроме меню слева и панели снизу, убрано; «Очередь» и «Текст» открываются панелью.
 * Окна нет, кадры клипа подставляются прямо в поверхность; снимки ложатся в build/frames/clean-player.
 */
class CleanPlayerTest {
    private var scene: ImageComposeScene? = null
    private var frame = 0L
    private var time = 0L
    /** Верх нижней панели в пикселях (окно 1600×1000, плотность 1,25). */
    private val barTop = 1000 - 92 * 1.25f

    private fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
    private fun frames(n: Int = 40) = repeat(n) {
        ui { frame += 50_000_000L; scene!!.render(frame) }
        Thread.sleep(10)
    }
    private fun shot(name: String) = ui {
        frame += 50_000_000L
        val png = scene!!.render(frame).encodeToData(EncodedImageFormat.PNG)!!.bytes
        val file = File("build/frames/clean-player/$name.png")
        file.absoluteFile.parentFile.mkdirs()
        file.writeBytes(png)
    }

    /** Все подписи на экране (тексты и описания значков) с их местами. */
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
    private fun bounds(label: String): Rect = labels().first { it.first == label }.second

    private fun click(at: Offset) {
        for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
            time += 20
            ui { scene!!.sendPointerEvent(type, at, timeMillis = time, button = PointerButton.Primary) }
            frames(2)
        }
    }
    private fun click(label: String) {
        click(bounds(label).center)
        // мышь уводится в угол, чтобы подсказка кнопки не осталась на экране
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f), timeMillis = 20.let { time += it; time }) }
        frames(20)
    }

    /** Кадр «клипа»: фон, «лицо» посередине и надписи у краёв, по которым видно обрезку. */
    private fun picture(background: Int, ink: Int): Image {
        val surface = Surface.makeRasterN32Premul(1280, 720)
        val c = surface.canvas
        c.clear(background)
        val paint = Paint().apply { color = ink }
        c.drawCircle(640f, 330f, 150f, paint)
        val font = Font(FontMgr.default.matchFamilyStyle("Arial", FontStyle.BOLD), 52f)
        c.drawString("ЛЕВЫЙ ВЕРХ", 16f, 60f, font, paint)
        c.drawString("ПРАВЫЙ ВЕРХ", 870f, 60f, font, paint)
        c.drawString("НАДПИСЬ В КЛИПЕ ПОД ГЕРОЕМ", 230f, 640f, font, paint)
        c.drawString("НИЗ", 16f, 704f, font, paint)
        return surface.makeImageSnapshot().also { surface.close() }
    }

    private class Stage(val container: AppContainer, val back: BackDispatcher) {
        val source = Any()
        val surface get() = container.clips.surface
    }

    /** Пёстрый кадр: яркие и тёмные клетки и белые пятна — худшее для букв. */
    private fun motley(): Image {
        val surface = Surface.makeRasterN32Premul(1280, 720)
        val colors = intArrayOf(0xFFFFE14D.toInt(), 0xFFE0457A.toInt(), 0xFF3D6BFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF2EC27E.toInt(), 0xFF101010.toInt())
        for (x in 0 until 16) for (y in 0 until 9) {
            surface.canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(x * 80f, y * 80f, 80f, 80f), Paint().apply { color = colors[(x * 5 + y * 3) % colors.size] })
        }
        surface.canvas.drawCircle(1000f, 360f, 180f, Paint().apply { color = 0xFFFFFFFF.toInt() })
        return surface.makeImageSnapshot().also { surface.close() }
    }

    private fun Stage.motleyClip() {
        surface.begin(source)
        surface.publish(source, motley(), 0.8f)
        frames(40)
    }

    private fun Stage.clip(light: Boolean = false) {
        surface.begin(source)
        surface.publish(
            source,
            if (light) picture(0xFFF4F1EA.toInt(), 0xFF26333F.toInt()) else picture(0xFF10141C.toInt(), 0xFF5B86B0.toInt()),
            if (light) 1f else 0.1f,
        )
        frames(40)
    }

    private fun pixel(x: Int, y: Int): Int {
        var color = 0
        ui {
            frame += 50_000_000L
            val image = scene!!.render(frame)
            val bitmap = Bitmap()
            check(bitmap.allocN32Pixels(image.width, image.height) && image.readPixels(bitmap))
            color = bitmap.getColor(x, y)
            bitmap.close()
        }
        return color
    }

    private fun stage(width: Int, height: Int, density: Float, theme: ThemeMode? = null, block: Stage.() -> Unit) {
        System.setProperty("lyra.demo", "guest")
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        // свой файл настроек: общий может быть ещё занят контейнером другого теста
        val prefs = File.createTempFile("clean", ".preferences_pb").apply { delete(); deleteOnExit() }
        container.registry.bind<DataStore<Preferences>> { PreferenceDataStoreFactory.create { prefs } }
        try {
            DemoMode.install(container)
            container.registry.bind<ClipResolver> {
                object : ClipResolver {
                    override suspend fun clip(track: Track): ClipStream? = null
                    override fun invalidate(trackId: String) {}
                }
            }
            // настоящий поиск клипа выключен: кадрами управляет проверка
            container.clips.setEnabled(false)
            val back = BackDispatcher()
            ui { scene = ImageComposeScene(width, height, Density(density)) { LyraRoot(container, back) } }
            frames(20)
            if (theme != null) runBlocking { container.registry.get<SettingsRepository>().update { it.copy(theme = theme) } }
            container.player.playQueue(DemoMusic().allTracks.take(8), 0, QueueSource.Other)
            var waited = 0
            while (!has("Открыть плеер") || container.player.state.value.current == null) { check(waited++ < 100); frames(5) }
            frames(40)
            click("Открыть плеер")
            Stage(container, back).block()
        } finally {
            ui { scene?.close(); scene = null }
            container.close()
        }
    }

    /** Содержимое обычного плеера на экране, а кнопок панели внизу нет. */
    private fun assertNormal(why: String) {
        for (label in listOf("Таймер сна", "Не нравится")) assertTrue("$why: нет «$label»", has(label))
        for (label in listOf("Очередь", "Текст")) assertTrue("$why: нет вкладки «$label»", labels().any { it.first == label && it.second.center.y < barTop })
        assertTrue("$why: нет «Текст» внизу", labels().any { it.first == "Текст" && it.second.center.y > barTop })
        assertFalse("$why: кнопка очереди в обычном виде", labels().any { it.first == "Очередь" && it.second.center.y > barTop })
        assertEquals("$why: нет «свернуть» в плеере", 2, labels().count { it.first == "Свернуть плеер" })
    }

    private fun assertClean(why: String) {
        assertEquals("$why: «свернуть» только в панели снизу", 1, labels().count { it.first == "Свернуть плеер" })
        for (label in listOf("Таймер сна", "Не нравится")) assertFalse("$why: осталось «$label»", has(label))
        assertTrue("$why: нет кнопок панели", has("Очередь") && has("Текст"))
        assertTrue("$why: нет меню", has("Моя волна"))
        assertTrue("$why: нет панели плеера", has("Свернуть плеер"))
    }

    @Test(timeout = 180_000) fun contentHidesAndPanelsWork() = stage(1600, 1000, 1.25f) {
        assertNormal("без клипа")
        shot("normal-without-clip")
        clip(light = true)
        assertClean("клип идёт")
        shot("clean-light")
        clip()
        shot("clean-dark")

        // щелчки по всей области над панелью и правее меню ничего не нажимают
        val before = container.player.state.value
        for (y in 20..860 step 40) for (x in 310..1580 step 70) {
            ui {
                val at = Offset(x.toFloat(), y.toFloat())
                for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                    time += 20
                    scene!!.sendPointerEvent(type, at, timeMillis = time, button = PointerButton.Primary)
                }
            }
        }
        frames(30)
        val after = container.player.state.value
        assertEquals(before.current, after.current)
        assertEquals(before.isPlaying, after.isPlaying)
        assertClean("после щелчков по клипу")

        click("Очередь")
        assertTrue(has("Закрыть панель"))
        assertPanelAtEdge()
        assertTrue("нет списка очереди", labels().any { it.first.startsWith("Очередь · ") })
        for (label in listOf("Таймер сна", "Не нравится")) assertTrue("нет «$label» в панели", has(label))
        shot("clean-queue")
        click("Текст")
        assertTrue(has("Закрыть панель"))
        assertFalse(labels().any { it.first.startsWith("Очередь · ") })
        frames(60)
        shot("clean-lyrics")
        click("Текст")
        assertFalse("повторное нажатие закрывает", has("Закрыть панель"))

        // панель помнится, пока плеер развёрнут: клип пропал и вернулся
        click("Очередь")
        ui { surface.hide() }
        frames(40)
        assertFalse(has("Закрыть панель"))
        assertNormal("клип пропал")
        clip()
        assertTrue("панель не вернулась", has("Закрыть панель"))

        // Esc: сначала панель, потом плеер
        ui { back.dispatch() }
        frames(30)
        assertFalse(has("Закрыть панель"))
        assertClean("первый Esc")
        ui { back.dispatch() }
        frames(30)
        assertTrue("второй Esc не свернул плеер", has("Открыть плеер"))

        // после сворачивания панель не помнится
        click("Открыть плеер")
        assertClean("развёрнут снова")
        assertFalse(has("Закрыть панель"))

        // без клипа Esc сразу сворачивает
        click("Очередь")
        ui { surface.hide() }
        frames(30)
        ui { back.dispatch() }
        frames(30)
        assertTrue(has("Открыть плеер"))
    }

    /** Панель стоит вплотную к правому краю окна и непрозрачна: на белом кадре там только её подложка. */
    private fun Stage.assertPanelAtEdge() {
        clip(light = true)
        for (y in listOf(120, 500, 800)) assertEquals("просвет у края, y=$y", 0xFF0B0C10.toInt(), pixel(1599, y))
        clip()
    }

    /** «Текст» поверх клипа: сплошной подложки нет, строки нажимаются, щелчок мимо и Esc — как раньше. */
    @Test(timeout = 180_000) fun lyricsLieOnTheClipWithoutBacking() = stage(1600, 1000, 1.25f) {
        clip(light = true)
        // точка кадра справа, между строками кнопок и краем окна: там белый фон кадра
        fun edge() = pixel(1596, 500) and 0xFF
        val bare = edge()
        click("Текст")
        frames(60)
        assertTrue("подложка закрыла клип: ${edge()}", edge() > 90)
        assertTrue("под строками клип слегка затемнён: $bare -> ${edge()}", edge() < bare - 30)
        assertTrue("слева кадр как был", pixel(400, 500) and 0xFF > 200)
        shot("../lyrics-over-clip/lyrics-white")

        // щелчки мимо строк — по клипу слева и между кнопками панели — ничего не нажимают
        val before = container.player.state.value
        click(Offset(700f, 400f))
        click(Offset(bounds("Не нравится").left - 25f, bounds("Не нравится").center.y)) // промежуток между кнопками
        frames(20)
        assertEquals(before.current, container.player.state.value.current)
        assertTrue(container.player.state.value.positionMs >= before.positionMs)
        assertTrue(has("Закрыть панель"))
        assertFalse("щелчок мимо открыл таймер сна", has("30 мин"))

        // нажатие на строку перематывает к её началу (пятая строка демо-текста — 44 с)
        container.player.seekTo(20_000)
        frames(60)
        click("Тише, тише, ветер, не буди тишину")
        frames(20)
        val position = container.player.state.value.positionMs
        assertTrue("нажатие на строку не перемотало: $position", position in 43_000..60_000)

        clip()
        shot("../lyrics-over-clip/lyrics-dark")
        motleyClip()
        shot("../lyrics-over-clip/lyrics-motley")

        click("Очередь")
        frames(20)
        assertEquals("очередь на плотной подложке", 0xFF0B0C10.toInt(), pixel(1596, 500))
        click("Текст")
        ui { back.dispatch() }
        frames(30)
        assertFalse(has("Закрыть панель"))
        assertClean("Esc закрыл только панель")

        // без клипа — обычный плеер с текстом, как раньше
        click("Текст")
        ui { surface.hide() }
        frames(40)
        assertNormal("клип пропал")
        assertTrue(has("Тише, тише, ветер, не буди тишину"))
    }

    @Test(timeout = 180_000) fun lyricsOnClipInSmallestWindow() = stage(960, 600, 1f) {
        clip(light = true)
        click("Текст")
        frames(60)
        shot("../lyrics-over-clip/lyrics-min-white")
        motleyClip()
        shot("../lyrics-over-clip/lyrics-min-motley")
    }

    @Test(timeout = 180_000) fun lyricsOnClipInLightTheme() = stage(1600, 1000, 1.25f, ThemeMode.LIGHT) {
        clip(light = true)
        click("Текст")
        frames(60)
        assertTrue(pixel(1596, 500) and 0xFF > 90)
        shot("../lyrics-over-clip/lyrics-light-theme")
    }

    @Test(timeout = 180_000) fun lightThemeHasCleanViewToo() = stage(1600, 1000, 1.25f, ThemeMode.LIGHT) {
        assertNormal("светлая тема без клипа")
        clip(light = true)
        assertClean("светлая тема, клип идёт")
        shot("clean-light-theme")
        click("Очередь")
        assertPanelAtEdge()
        clip(light = true)
        shot("clean-light-theme-queue")
        ui { surface.hide() }
        frames(30)
        assertNormal("светлая тема, клип пропал")
    }

    @Test(timeout = 180_000) fun nextTrackDoesNotFlashNormalPlayer() = stage(1600, 1000, 1.25f) {
        clip()
        ui { surface.hide(searching = true) }
        frames(12)
        assertClean("клип следующего трека ищется")
        clip()
        assertClean("клип следующего трека пошёл")

        // клипа так и нет: вид возвращается по отказу поиска
        ui { surface.hide(searching = true) }
        frames(30)
        ui { surface.giveUp() }
        frames(30)
        assertNormal("клипа нет")

        // и не позже чем через CLEAN_HOLD_MS, если поиск молчит
        clip()
        ui { surface.hide(searching = true) }
        val since = System.currentTimeMillis()
        frames(10)
        assertClean("поиск только начался")
        while (!has("Таймер сна")) { check(System.currentTimeMillis() - since < CLEAN_HOLD_MS + 3_000) { "чистый вид завис" }; frames(5) }
        assertTrue(System.currentTimeMillis() - since >= CLEAN_HOLD_MS - 200)

        // поиск без клипа перед этим чистый вид не включает
        ui { surface.hide(searching = true) }
        frames(30)
        assertNormal("поиск из обычного вида")
    }

    @Test(timeout = 180_000) fun smallestWindowFits() = stage(960, 600, 1f) {
        clip(light = true)
        assertClean("узкое окно")
        val row = listOf("Очередь", "Текст", "Громкость", "Свернуть плеер").map { bounds(it) }
        row.zipWithNext().forEach { (a, b) -> assertTrue("кнопки наезжают: $row", a.right <= b.left) }
        assertTrue("кнопка за краем: $row", row.last().right <= 960f && row.all { it.width >= 20f })
        shot("clean-min")
        click("Очередь")
        val close = bounds("Закрыть панель")
        assertTrue(close.right <= 960f && close.width >= 20f)
        assertTrue(bounds("Таймер сна").right <= bounds("Не нравится").left)
        shot("clean-min-queue")
    }

    /** Пауза в клипе и конец песни: вид держится, а если кадра так и нет — возвращается обычный плеер. */
    @Test(timeout = 180_000) fun gapInClipDoesNotFlash() = stage(1600, 1000, 1.25f) {
        clip()
        ui { surface.hide(source) }
        frames(12)
        assertClean("в этом месте клипа нет")
        // пока кадра нет — не чёрный экран, а градиент трека
        frames(12)
        val colors = listOf(400 to 150, 900 to 450, 1500 to 150, 1500 to 800).map { (x, y) -> pixel(x, y) and 0xFFFFFF }
        assertTrue("вместо градиента чёрный: $colors", colors.any { it != 0 })
        shot("clean-waiting")
        clip()
        assertClean("клип вернулся")

        ui { surface.hide(source) }
        val since = System.currentTimeMillis()
        while (!has("Таймер сна")) { check(System.currentTimeMillis() - since < CLEAN_HOLD_MS + 3_000) { "чистый вид завис" }; frames(5) }
        assertTrue(System.currentTimeMillis() - since >= CLEAN_HOLD_MS - 200)
    }

    /** Окно свернули или закрыли другим: после возврата обычный плеер не вспыхивает, пока клип открывается. */
    @Test(timeout = 180_000) fun cleanViewSurvivesHiddenWindow() = stage(1600, 1000, 1.25f) {
        clip()
        ui { surface.hide(away = true) }
        val since = System.currentTimeMillis()
        while (System.currentTimeMillis() - since < CLEAN_HOLD_MS + 500) frames(5)
        assertClean("окна не видно дольше срока ожидания")
        ui { surface.hide(searching = true) }
        frames(12)
        assertClean("окно вернулось, клип открывается")
        clip()
        assertClean("клип открылся")
        // настройка и меньшая нагрузка не держат
        ui { surface.hide() }
        frames(30)
        assertNormal("клип выключен")
    }

    /** Вкладка обычного плеера и панель чистого вида связаны. */
    @Test(timeout = 180_000) fun lyricsFollowBetweenViews() = stage(1600, 1000, 1.25f) {
        fun queueShown() = labels().any { it.first.startsWith("Очередь · ") }
        clip()
        assertFalse("очередь по умолчанию сама не открывается", has("Закрыть панель"))
        ui { surface.hide() }
        frames(30)
        click("Текст")
        assertFalse(queueShown())
        clip()
        assertTrue("читали текст — он и открыт", has("Закрыть панель"))
        assertFalse(queueShown())
        click("Очередь")
        assertTrue(queueShown())
        ui { surface.hide() }
        frames(30)
        assertNormal("клип пропал")
        assertTrue("в обычном плеере та же вкладка", queueShown())
        click("Текст")
        clip()
        assertTrue(has("Закрыть панель"))
        assertFalse(queueShown())
        // закрытая панель снова не открывается
        click("Закрыть панель")
        ui { surface.hide() }
        frames(30)
        assertFalse("вкладка «Текст» осталась", queueShown())
        clip()
        assertFalse(has("Закрыть панель"))
    }

    /** Какие кнопки нижней панели подсвечены. */
    private fun selected(): List<String> {
        val found = ArrayList<String>()
        fun name(n: SemanticsNode): String? =
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: n.children.firstNotNullOfOrNull(::name)
        fun walk(n: SemanticsNode) {
            if (n.config.getOrNull(SemanticsProperties.Selected) == true) name(n)?.let { if (it == "Очередь" || it == "Текст") found += it }
            n.children.forEach(::walk)
        }
        ui { scene!!.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) } }
        return found
    }

    private fun queueShown() = labels().any { it.first.startsWith("Очередь · ") }

    /** Кнопка нижней панели: самая нижняя из одноимённых (выше стоят вкладки плеера). */
    private fun bar(label: String): Rect = labels().filter { it.first == label }.maxByOrNull { it.second.center.y }!!.second
    private fun clickBar(label: String) {
        click(bar(label).center)
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f), timeMillis = 20.let { time += it; time }) }
        frames(20)
    }

    /** «Текст» внизу: свёрнутый плеер, развёрнутый без клипа, клип во весь плеер — всегда на одном месте. */
    @Test(timeout = 180_000) fun lyricsButtonInEveryState() = stage(1600, 1000, 1.25f) {
        val place = bar("Текст")
        assertNormal("развёрнут без клипа")
        assertEquals(emptyList<String>(), selected())
        clickBar("Текст")
        assertFalse(queueShown())
        assertEquals(listOf("Текст"), selected())
        shot("../lyrics-over-clip/expanded-without-clip")
        clickBar("Текст")
        assertTrue("повторное нажатие возвращает очередь", queueShown())
        assertEquals(emptyList<String>(), selected())
        click("Текст") // верхняя вкладка подсвечивает и нижнюю кнопку
        assertEquals(listOf("Текст"), selected())

        clip()
        assertEquals("кнопка не прыгает", place, bar("Текст"))
        assertEquals(listOf("Текст"), selected())
        assertTrue(has("Закрыть панель"))
        clickBar("Текст")
        assertFalse(has("Закрыть панель"))
        assertEquals(emptyList<String>(), selected())
        clickBar("Очередь")
        assertTrue(queueShown())
        assertEquals("кнопка не прыгает", place, bar("Текст"))

        click("Свернуть плеер")
        ui { surface.hide() }
        frames(30)
        assertEquals("кнопка не прыгает", place, bar("Текст"))
        assertEquals(emptyList<String>(), selected())
        assertFalse(has("Очередь"))
        shot("../lyrics-over-clip/collapsed")
        clickBar("Текст")
        assertTrue("из свёрнутого открылся плеер", has("Таймер сна"))
        assertEquals(listOf("Текст"), selected())
        assertFalse(queueShown())

        // из свёрнутого при идущем клипе — сразу с текстом поверх видео
        click("Свернуть плеер")
        clip()
        clickBar("Текст")
        assertTrue(has("Закрыть панель"))
        assertEquals(listOf("Текст"), selected())
    }

    @Test(timeout = 180_000) fun lyricsButtonInSmallestWindow() = stage(960, 600, 1f) {
        fun fits(vararg names: String) {
            val row = names.map { bar(it) }
            row.zipWithNext().forEach { (a, b) -> assertTrue("кнопки наезжают: $row", a.right <= b.left) }
            assertTrue("кнопка за краем: $row", row.last().right <= 960f && row.all { it.width >= 20f })
        }
        val place = bar("Текст")
        fits("Текст", "Громкость", "Свернуть плеер")
        shot("../lyrics-over-clip/expanded-without-clip-min")
        clip(light = true)
        fits("Очередь", "Текст", "Громкость", "Свернуть плеер")
        assertEquals("кнопка не прыгает", place, bar("Текст"))
        ui { surface.hide() }
        frames(30)
        click("Свернуть плеер")
        fits("Текст", "Громкость", "Открыть плеер")
        assertEquals("кнопка не прыгает", place, bar("Текст"))
        shot("../lyrics-over-clip/collapsed-min")
    }

    @Test fun frameIsCroppedOnlySlightly() {
        // почти те же пропорции: кадр заполняет область
        val fill = cleanPlace(1280, 720, 1600f, 850f)
        assertTrue(fill.width >= 1600f && fill.height >= 850f)
        // область заметно уже кадра: кадр целиком, по центру
        val fit = cleanPlace(1280, 720, 1000f, 800f)
        assertEquals(1000f, fit.width, 0.5f)
        assertEquals(562.5f, fit.height, 0.5f)
        assertEquals((800f - 562.5f) / 2, fit.top, 0.5f)
    }
}
