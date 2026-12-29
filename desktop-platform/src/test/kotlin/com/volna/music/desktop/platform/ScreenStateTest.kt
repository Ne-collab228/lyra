package com.volna.music.desktop.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ScreenStateTest {
    @Test fun frontWindowCoversOnlyWhenItContainsTheWholeWindow() {
        val own = Area(100, 100, 900, 700)
        assertTrue(covers(Area(0, 0, 1920, 1080), own))
        assertTrue(covers(own, own))
        assertFalse("окно рядом", covers(Area(900, 0, 1920, 1080), own))
        assertFalse("наезжает частично", covers(Area(0, 0, 899, 1080), own))
        assertFalse("меньше и внутри", covers(Area(200, 200, 800, 600), own))
    }

    @Test fun desktopAndTaskbarDoNotCover() {
        assertTrue(isShellWindow("Progman"))
        assertTrue(isShellWindow("WorkerW"))
        assertFalse(isShellWindow("UnrealWindow"))
    }

    /** Настоящие вызовы Windows: сигнатуры и смещения структур. Значения зависят от машины, важно, что ответ получен. */
    @Test fun windowsAnswersAllQuestions() {
        assumeTrue(isWindows())
        val state = WindowsScreenState { println(it) }
        try {
            val flags = state.sessionFlags()
            assertTrue("флаги сеанса: $flags", flags == 0 || flags == 1)
            val until = System.currentTimeMillis() + 3_000
            while (state.display == null && System.currentTimeMillis() < until) Thread.sleep(20)
            assertTrue("состояние монитора: ${state.display}", state.display in 0..2)
            val cost = state.connectionCost()
            assertNotNull("стоимость подключения", cost)
            println("сеанс $flags, монитор ${state.display}, стоимость подключения $cost")
            assertFalse(state.covered(0))
            // окна с таким дескриптором нет
            assertFalse(state.covered(1))
        } finally {
            state.close()
        }
    }
}
