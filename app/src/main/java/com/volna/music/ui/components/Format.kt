package com.volna.music.ui.components

import java.util.Locale

/** 83_000 -> "1:23", 3_725_000 -> "1:02:05". */
fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

/** Размер в МБ/ГБ с запятой как десятичным разделителем (по-русски). */
fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        bytes <= 0 -> "0 МБ"
        mb < 1 -> "<1 МБ"
        mb < 1024 -> String.format(Locale("ru"), "%.0f МБ", mb)
        else -> String.format(Locale("ru"), "%.1f ГБ", mb / 1024.0)
    }
}

fun pluralRu(n: Int, one: String, few: String, many: String): String {
    val m100 = n % 100
    val m10 = n % 10
    return when {
        m100 in 11..14 -> many
        m10 == 1 -> one
        m10 in 2..4 -> few
        else -> many
    }
}

fun tracksCountText(n: Int) = "$n ${pluralRu(n, "трек", "трека", "треков")}"
