// Платформенный слой Lyra for Windows: вход через браузер, DPAPI, медиа-клавиши, единственный экземпляр.
plugins {
    alias(libs.plugins.desktop.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    api(libs.desktop.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.desktop.jna)
    implementation(libs.desktop.jna.platform)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
    // браузер для теста входа: по умолчанию Chromium из окружения, на CI задаётся явно
    systemProperty("lyra.test.browser", System.getProperty("lyra.test.browser") ?: System.getenv("LYRA_TEST_BROWSER") ?: "")
    testLogging { events("passed", "skipped", "failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
