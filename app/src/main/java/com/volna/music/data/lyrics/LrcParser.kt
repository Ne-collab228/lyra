package com.volna.music.data.lyrics

import com.volna.music.domain.model.LyricLine

/** Разбор формата LRC: метки [mm:ss], [mm:ss.xx], [mm:ss.xxx] (можно несколько на строке), тег [offset:], прочие теги пропускаются. */
object LrcParser {
    private val TIME = Regex("""\[(\d{1,3}):([0-5]?\d)(?:[.:](\d{1,3}))?]""")
    private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)

    /** Пословные метки «расширенного» LRC (<mm:ss.xx>). */
    private val WORD_TIME = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    fun parse(lrc: String): List<LyricLine> {
        var offset = 0L
        val out = ArrayList<LyricLine>()
        for (raw in lrc.removePrefix("\uFEFF").lineSequence()) {
            var rest = raw.trim()
            OFFSET.find(rest)?.let { offset = it.groupValues[1].toLongOrNull() ?: 0L }
            val times = ArrayList<Long>(1)
            while (true) {
                val m = TIME.find(rest)?.takeIf { it.range.first == 0 } ?: break
                val (min, sec, frac) = m.destructured
                val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').toLong()
                times += min.toLong() * 60_000 + sec.toLong() * 1_000 + ms
                rest = rest.substring(m.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue // тег [ar:…], пустая строка или текст без времени
            val text = rest.replace(WORD_TIME, "").trim()
            times.forEach { out += LyricLine(it, text) }
        }
        // Положительный offset по стандарту LRC означает «показывать раньше».
        return out.map { LyricLine((it.startMs - offset).coerceAtLeast(0), it.text) }.sortedBy { it.startMs }
    }
}
