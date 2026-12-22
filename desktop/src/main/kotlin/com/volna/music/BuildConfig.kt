// ПОДМЕНА com.volna.music.BuildConfig: версию задаёт Gradle-свойство desktopVersion (передаётся в JVM как lyra.version).
package com.volna.music

object BuildConfig {
    val VERSION_NAME: String get() = System.getProperty("lyra.version") ?: "dev"
    const val DEBUG = false
}
