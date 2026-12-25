package com.volna.music.desktop

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Удаление программы здесь не запускается: проверяется порядок в тексте сценария установщика. */
class InstallerScriptTest {
    @Test(timeout = 60_000) fun browserProfilesAreRemovedBeforeTheQuestionAboutData() {
        val uninstall = File("installer/Lyra.iss").readText().substringAfter("procedure CurUninstallStepChanged")
        val step = uninstall.indexOf("usPostUninstall")
        val profile = uninstall.indexOf("DelTree(UserDataDir + '\\browser'")
        val question = uninstall.indexOf("MsgBox(CustomMessage('RemoveUserData')")
        assertTrue(step >= 0 && profile > step && question > profile)
    }
}
