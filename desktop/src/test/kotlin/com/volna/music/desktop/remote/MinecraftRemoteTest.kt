package com.volna.music.desktop.remote

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/** Выключатель «Управление из Minecraft» без приложения: что бывает, когда включить нечего или уже выключено. */
class MinecraftRemoteTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun wait(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError(what); Thread.sleep(10) }
    }

    @Test fun switchedOffItRemovesAFileLeftByACrashedRun() {
        val file = tmp.root.toPath().resolve("remote.port")
        Files.writeString(file, "1\nold\n2\n")
        MinecraftRemote(tmp.root.toPath(), { error("при выключенной настройке ничего не создаётся") }, {}).use {
            it.setEnabled(false)
            wait("файл убран") { !Files.exists(file) }
        }
    }

    @Test fun failureToStartIsLoggedAndDoesNotEscape() {
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        MinecraftRemote(tmp.root.toPath(), { throw IllegalStateException("SECRET") }, { logs += it }).use {
            it.setEnabled(true)
            wait("запись в журнале") { logs.isNotEmpty() }
        }
        assertTrue(logs.toString(), logs.none { "SECRET" in it })
    }

    @Test fun closingWhatWasNeverStartedLeavesTheFileAlone() {
        // инструменты разработчика собирают AppContainer рядом с работающей Lyra и закрывают его
        val file = tmp.root.toPath().resolve("remote.port")
        Files.writeString(file, "1\nrunning\n2\n")
        MinecraftRemote(tmp.root.toPath(), { error("не включали") }, {}).close()
        assertTrue(Files.exists(file))
    }

}
