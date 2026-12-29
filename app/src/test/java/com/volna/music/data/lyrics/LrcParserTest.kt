package com.volna.music.data.lyrics

import com.volna.music.domain.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {
    @Test fun all_time_formats() {
        val lines = LrcParser.parse("[00:01] a\n[00:02.5]b\r\n[00:03.25] c\n[01:04.125] d")
        assertEquals(
            listOf(LyricLine(1_000, "a"), LyricLine(2_500, "b"), LyricLine(3_250, "c"), LyricLine(64_125, "d")),
            lines,
        )
    }

    @Test fun several_stamps_per_line_are_expanded_and_sorted() {
        val lines = LrcParser.parse("[00:30.00][00:10.00] припев\n[00:20.00] куплет")
        assertEquals(listOf(10_000L, 20_000L, 30_000L), lines.map { it.startMs })
        assertEquals(listOf("припев", "куплет", "припев"), lines.map { it.text })
    }

    @Test fun tags_blank_and_untimed_lines_are_skipped_empty_timed_lines_kept() {
        val lines = LrcParser.parse("\uFEFF[ar: X]\n[ti: Y]\n[length: 03:00]\n\nбез времени\n[00:05.00]\n[00:06.00] <00:06.10> слово")
        assertEquals(listOf(LyricLine(5_000, ""), LyricLine(6_000, "слово")), lines)
    }

    @Test fun offset_positive_shows_earlier_negative_later_never_below_zero() {
        assertEquals(listOf(0L, 9_500L), LrcParser.parse("[offset:+500]\n[00:00.10] a\n[00:10.00] b").map { it.startMs })
        assertEquals(listOf(10_500L), LrcParser.parse("[offset:-500]\n[00:10.00] b").map { it.startMs })
    }

    @Test fun garbage_gives_nothing() {
        assertTrue(LrcParser.parse("просто текст\n[xx:yy] ещё").isEmpty())
    }
}
