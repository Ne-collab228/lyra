import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Lyra для Windows. Платформенно-независимый код Android-приложения подключается прямо из app/src/main/java
// (без копирования) по правилам из shared-sources.txt; Android-специфичные места закрывают подмены в
// src/main/kotlin/{android,androidx,dagger}. Подробности: desktop/README.md.
plugins {
    alias(libs.plugins.desktop.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.desktop.compose.multiplatform)
}

val desktopVersion = providers.gradleProperty("desktopVersion").get()
val androidMain = rootProject.file("app/src/main/java")

// Правила общих исходников: «+префикс» подключает, «-префикс» исключает (побеждает последнее совпадение).
val sharedRules = file("shared-sources.txt").readLines()
    .map { it.substringBefore('#').trim() }
    .filter { it.isNotEmpty() }
    .map { (it[0] == '+') to it.substring(1).trim() }

fun isShared(relativePath: String): Boolean {
    var included = false
    for ((plus, prefix) in sharedRules) if (relativePath.startsWith(prefix)) included = plus
    return included
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-jvm-default=no-compatibility", "-opt-in=kotlin.RequiresOptIn")
    }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val notShared: List<String> = androidMain.walkTopDown().filter { it.isFile }
    .map { it.relativeTo(androidMain).invariantSeparatorsPath }
    .filter { !isShared(it) }.toList()

// Временные заглушки контрактов desktop-audio / desktop-platform, пока настоящих модулей в сборке нет.
val audioModule = rootProject.findProject(":desktop-audio")?.also { evaluationDependsOn(it.path) }
val platformModule = rootProject.findProject(":desktop-platform")

sourceSets.main {
    kotlin.srcDir(androidMain)
    if (audioModule == null) kotlin.srcDir("src/tempcontracts-audio/kotlin")
    if (platformModule == null) kotlin.srcDir("src/tempcontracts-platform/kotlin")
    // фильтр действует только на дерево Android-приложения (пути исключений заведомо не совпадают со своими исходниками модуля)
    kotlin.exclude(notShared)
}

// Шрифты и силуэт логотипа берутся из ресурсов Android-приложения (не копируются в git), логотип окна — из docs/design/logo.
val syncSharedResources = tasks.register<Sync>("syncSharedResources") {
    into(layout.buildDirectory.dir("generated/shared-resources"))
    from(rootProject.file("app/src/main/res/font")) { into("font") }
    from(rootProject.file("app/src/main/res/drawable")) { include("ic_launcher_monochrome.xml"); into("drawable") }
    from(rootProject.file("docs/design/logo/lyra-logo-transparent-1024.png")) { rename { "lyra-logo.png" }; into("icons") }
}
sourceSets.main { resources.srcDir(syncSharedResources) }

dependencies {
    val cmp = libs.versions.desktop.composeMultiplatform.get()
    implementation("org.jetbrains.compose.ui:ui:$cmp")
    implementation("org.jetbrains.compose.foundation:foundation:$cmp")
    implementation("org.jetbrains.compose.material3:material3:$cmp")
    implementation("org.jetbrains.compose.desktop:desktop-jvm:$cmp")
    implementation(libs.desktop.compose.icons)
    implementation(libs.desktop.lifecycle.viewmodel.compose)
    implementation(libs.desktop.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences) // KMP-артефакт: на JVM берётся jvm-вариант
    implementation(libs.desktop.kotlinx.coroutines.core)
    implementation(libs.desktop.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.desktop.javax.inject)
    implementation(libs.newpipe.extractor)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    audioModule?.let { audio ->
        implementation(audio)
        // нативы FFmpeg: в установщик идёт только Windows x64; на Linux (проверки под Xvfb) — Linux-набор
        if (System.getProperty("os.name").lowercase().contains("win") || providers.gradleProperty("lyra.windowsNatives").isPresent)
            runtimeOnly(project(path = audio.path, configuration = "windowsNatives"))
        else runtimeOnly(files(audio.tasks.named("slimLinuxNatives")))
    }
    platformModule?.let { implementation(it) }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

compose.desktop {
    application {
        mainClass = "com.volna.music.desktop.MainKt"
        jvmArgs += listOf("-Dlyra.version=$desktopVersion", "-Dfile.encoding=UTF-8", "-Xmx768m", "-Xss16m") + (if (providers.gradleProperty("lyra.software").isPresent) listOf("-Dskiko.renderApi=SOFTWARE") else emptyList())
        nativeDistributions {
            targetFormats(TargetFormat.AppImage)
            packageName = "Lyra"
            packageVersion = desktopVersion
            windows { iconFile.set(project.file("installer/lyra.ico")); console = false }
            modules("java.net.http", "jdk.unsupported", "java.sql", "java.naming", "jdk.crypto.ec", "java.management")
        }
    }
}

tasks.test {
    maxHeapSize = "1g"
    // тесты, поднимающие приложение, никогда не видят настоящую папку данных
    systemProperty("lyra.dataDir", layout.buildDirectory.dir("test-data").get().asFile.absolutePath)
}

// Для проверок без Gradle-демона: путь к classpath приложения (java -cp "$(…)" com.volna.music.desktop.MainKt).
tasks.register("printRuntimeClasspath") {
    val cp = sourceSets.main.get().runtimeClasspath
    doLast { println("CP=" + cp.files.joinToString(File.pathSeparator)) }
}
