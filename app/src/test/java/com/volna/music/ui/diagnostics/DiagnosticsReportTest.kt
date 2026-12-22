package com.volna.music.ui.screens.diagnostics

import com.volna.music.domain.StreamAttempt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {
    private fun ok(c: String) = StreamAttempt(c, true, null, listOf(140, 251), true, 100)
    private fun bad(c: String) = StreamAttempt(c, false, "HTTP 403", emptyList(), null, 50)
    private fun range403(c: String) = StreamAttempt(c, false, "Range №2: HTTP 403", listOf(140), false, 80)
    private val t = DiagTrack("dQw4w9WgXcQ", "Rick")

    @Test fun parseVideoId() {
        val id = "dQw4w9WgXcQ"
        assertEquals(id, DiagnosticsReport.parseVideoId(id))
        assertEquals(id, DiagnosticsReport.parseVideoId(" https://music.youtube.com/watch?v=$id&list=RDAMVM$id "))
        assertEquals(id, DiagnosticsReport.parseVideoId("https://youtu.be/$id?si=x"))
        assertEquals(id, DiagnosticsReport.parseVideoId("https://www.youtube.com/shorts/$id"))
        assertNull(DiagnosticsReport.parseVideoId("hello"))
        assertNull(DiagnosticsReport.parseVideoId(""))
    }

    private val reports = listOf(
        TrackReport(t, listOf(ok("VISIONOS"), range403("ANDROID_VR"), bad("IOS")), "VISIONOS", 251),
        TrackReport(t, listOf(ok("VISIONOS"), ok("ANDROID_VR"), bad("IOS")), "VISIONOS", 251),
    )

    @Test fun cells() {
        assertEquals("✓", DiagnosticsReport.cell(ok("X")))
        assertEquals("~", DiagnosticsReport.cell(range403("X")))
        assertEquals("✗", DiagnosticsReport.cell(bad("X")))
        assertEquals("-", DiagnosticsReport.cell(null))
    }

    @Test fun summaryListsWorkingClients() {
        assertEquals("рабочий клиент: VISIONOS (2/2), ANDROID_VR (1/2)", DiagnosticsReport.summary(reports))
        assertTrue(DiagnosticsReport.summary(listOf(TrackReport(t, listOf(bad("A"))))).contains("НЕ НАЙДЕН"))
    }

    @Test fun tableAndFullReport() {
        val table = DiagnosticsReport.table(reports)
        assertTrue(table.lines()[1].startsWith("VISIONOS"))
        assertTrue(table.lines()[2].contains("~"))
        val env = ReportEnv("Google Pixel 8", "15 (API 35)", "0.1.0", true, "2026-12-11")
        val text = DiagnosticsReport.build(env, reports)
        assertTrue(text.contains("Устройство: Google Pixel 8"))
        assertTrue(text.contains("Вход в аккаунт: да"))
        assertTrue(text.contains("IOS: ОШИБКА"))
        assertTrue(text.contains("== 1. Rick (dQw4w9WgXcQ)"))
        val withAlt = DiagnosticsReport.build(
            env,
            listOf(TrackReport(t, listOf(ok("VISIONOS")), "VISIONOS", 251, altVideoId = "ALT12345678", resolveMs = 900, playback = PlaybackResult(true, "ok", 450))),
        )
        assertTrue(withAlt.contains("альтернатива: ALT12345678"))
        assertTrue(withAlt.contains("до первого звука 450 мс"))
        assertTrue(withAlt.contains("резолв 900 мс"))
    }

    @Test fun waveTracksAreInTheReportEvenWithoutPlaybackChecks() {
        val env = ReportEnv("Google Pixel 8", "15 (API 35)", "0.1.0", true, "2026-12-22")
        val wave = com.volna.music.wave.WaveDiagSnapshot(refillCount = 3, served = listOf(
            com.volna.music.wave.WaveServedTrack("a", "Первый", "A", "лайк: MONTAGEM", radios = 2, artistRadios = 5, outcome = com.volna.music.wave.WaveServedOutcome.SKIPPED),
            com.volna.music.wave.WaveServedTrack("b", "Второй", "B", "мои лайки", liked = true, outcome = com.volna.music.wave.WaveServedOutcome.COMPLETED),
        ))
        val text = DiagnosticsReport.build(env, emptyList(), wave.reportText())
        assertTrue(text, text.contains("Первый — A | лайк: MONTAGEM | в радио: 2, артист: 5 | пропущен"))
        assertTrue(text, text.contains("Второй — B | мои лайки | ваш лайк | дослушан"))
        assertTrue("новые сверху", text.indexOf("Второй") < text.indexOf("Первый"))
        assertTrue("проверку не запускали — таблицы и итога нет", "Итог:" !in text && "Таблица" !in text)
    }
}
