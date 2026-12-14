package com.volna.music.ui

import com.volna.music.data.stats.StatsExport
import com.volna.music.ui.screens.stats.currentDateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class StatsLowFixesTest {
    @Test fun `date flow emits again when the day changes`() = runTest {
        var today = LocalDate.of(2026, 1, 31)
        val seen = ArrayList<LocalDate>()
        val job = launch { currentDateFlow({ today }, 1_000).collect { seen += it } }
        runCurrent()
        advanceTimeBy(5_000)
        assertEquals(listOf(LocalDate.of(2026, 1, 31)), seen)
        today = LocalDate.of(2026, 2, 1)
        advanceTimeBy(1_001)
        assertEquals(listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1)), seen)
        job.cancel()
    }

    @Test fun `csv escapes leading tab and carriage return as well as formula chars`() {
        assertEquals("'\tabc", StatsExport.csvCell("\tabc"))
        assertEquals("\"'\rabc\"", StatsExport.csvCell("\rabc"))
        assertEquals("'=1+1", StatsExport.csvCell("=1+1"))
        assertEquals("plain", StatsExport.csvCell("plain"))
    }
}
