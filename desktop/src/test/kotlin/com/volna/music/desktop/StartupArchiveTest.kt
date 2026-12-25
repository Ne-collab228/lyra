package com.volna.music.desktop

import com.volna.music.desktop.ui.SplashColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** Архив классов строится и подключается настоящей JVM: вместо Lyra.exe запускается java из JDK тестов. */
class StartupArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val javaExe = File(System.getProperty("java.home"), "bin/java").path

    private fun appDir(classList: Boolean = true): File {
        val dir = tmp.newFolder("Папка с пробелом")
        if (classList) File(dir, StartupArchive.CLASS_LIST).writeText("java/lang/Object\njava/lang/String\njava/util/HashMap\n")
        return dir
    }

    /** Запуск JVM с архивом так, как его подключает Lyra.cfg; возвращает код выхода. */
    private fun start(archive: File, vararg extra: String): Int {
        val p = ProcessBuilder(listOf(javaExe, "-XX:SharedArchiveFile=${archive.path}") + extra + "-version")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue()
    }

    @Test
    fun buildsArchiveThatJvmAccepts() {
        val dir = appDir()
        assertTrue(StartupArchive.build(dir, listOf(javaExe, "-version")))
        val archive = File(dir, StartupArchive.ARCHIVE)
        assertTrue(archive.length() > 0)
        assertTrue("архив должен удаляться деинсталлятором", archive.canWrite())
        assertFalse(File(dir, StartupArchive.ARCHIVE + ".tmp").exists())
        assertEquals(0, start(archive, "-Xshare:on")) // -Xshare:on падает, если архив не подошёл
        // повторное построение (обновление поверх) заменяет прежний
        assertTrue(StartupArchive.build(dir, listOf(javaExe, "-version")))
        assertEquals(0, start(archive, "-Xshare:on"))
    }

    @Test
    fun withoutClassListNothingIsBuilt() {
        val dir = appDir(classList = false)
        assertFalse(StartupArchive.build(dir, listOf(javaExe, "-version")))
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun failedBuildKeepsPreviousArchive() {
        val dir = appDir()
        val archive = File(dir, StartupArchive.ARCHIVE).apply { writeText("прежний") }
        assertFalse(StartupArchive.build(dir, listOf(javaExe, "-XX:+NoSuchFlagForLyraTest", "-version")))
        assertEquals("прежний", archive.readText())
        assertFalse(File(dir, StartupArchive.ARCHIVE + ".tmp").exists())
    }

    @Test
    fun missingBrokenOrForeignArchiveDoesNotStopStartup() {
        val dir = appDir()
        assertEquals(0, start(File(dir, "нет.jsa")))
        assertEquals(0, start(File(dir, "мусор.jsa").apply { writeBytes(ByteArray(65_536) { (it % 251).toByte() }) }))
        assertEquals(0, start(File(dir, "пустой.jsa").apply { createNewFile() }))
        assertTrue(StartupArchive.build(dir, listOf(javaExe, "-version")))
        val whole = File(dir, StartupArchive.ARCHIVE).readBytes()
        assertEquals(0, start(File(dir, "обрезан.jsa").apply { writeBytes(whole.copyOf(whole.size / 2)) }))
        // чужой: построен без jar на пути классов, а запуск идёт с ним
        val jar = File(dir, "a.jar").apply { java.util.jar.JarOutputStream(outputStream(), java.util.jar.Manifest()).close() }
        assertEquals(0, start(File(dir, StartupArchive.ARCHIVE), "-cp", jar.path))
    }

    @Test
    fun splashColorsSurviveRestart() {
        val file = File(tmp.newFolder(), "splash.txt")
        assertEquals(SplashColors.DEFAULT, SplashColors.load(file))
        val light = SplashColors(false, 0xFFF4F1FA.toInt())
        SplashColors.save(file, light)
        assertEquals(light, SplashColors.load(file))
        file.writeText("что-то не то")
        assertEquals(SplashColors.DEFAULT, SplashColors.load(file))
    }
}
