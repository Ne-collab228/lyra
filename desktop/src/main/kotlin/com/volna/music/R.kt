// ПОДМЕНА com.volna.music.R: числовые идентификаторы ресурсов, которые используют общие файлы; значения расшифровывают подмены Font()/painterResource().
package com.volna.music

object R {
    object font {
        const val manrope_regular = 1001
        const val manrope_medium = 1002
        const val manrope_semibold = 1003
        const val manrope_bold = 1004
        const val manrope_extrabold = 1005
    }
    object drawable {
        const val ic_launcher_monochrome = 2001
    }

    /** id -> путь ресурса в classpath (файлы копируются из app/src/main/res задачей syncSharedResources). */
    val paths = mapOf(
        font.manrope_regular to "font/manrope_regular.ttf",
        font.manrope_medium to "font/manrope_medium.ttf",
        font.manrope_semibold to "font/manrope_semibold.ttf",
        font.manrope_bold to "font/manrope_bold.ttf",
        font.manrope_extrabold to "font/manrope_extrabold.ttf",
        drawable.ic_launcher_monochrome to "drawable/ic_launcher_monochrome.xml",
    )
}
