// Аудиодвижок Lyra for Windows: декодирование (FFmpeg через JavaCPP), микшер, вывод. Чистый Kotlin/JVM.
plugins {
    id("org.jetbrains.kotlin.jvm") // плагин уже на classpath корневого проекта (версия Kotlin из каталога)
}

// JVM target 17 без привязки к тулчейну (собирается любым JDK 17+).
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

/*
 * Нативы FFmpeg/JavaCPP.
 *
 * Модуль тянет только Java-классы (javacpp, ffmpeg без -platform), а нативы подключаются отдельно и обрезаются
 * до нужного: остаются avcodec, avformat, avutil, swresample, swscale (кадры клипа на фоне) и их JNI-обёртки;
 * без avfilter, avdevice, postproc и ffmpeg/ffprobe. Приложению нужна ровно одна конфигурация (классификатор windows-x86_64):
 *
 *     // desktop/build.gradle.kts
 *     implementation(project(":desktop-audio"))
 *     runtimeOnly(project(path = ":desktop-audio", configuration = "windowsNatives"))
 *
 * Тесты на Linux используют такой же обрезанный набор с классификатором linux-x86_64.
 */
val windowsClassifier = "windows-x86_64"
val linuxClassifier = "linux-x86_64"

fun nativeCoords(classifier: String) = listOf(libs.desktop.javacpp, libs.desktop.ffmpeg).map {
    val d = it.get()
    "${d.module.group}:${d.module.name}:${d.versionConstraint.requiredVersion}:$classifier"
}

val rawWindowsNatives: Configuration by configurations.creating { isTransitive = false }
val rawLinuxNatives: Configuration by configurations.creating { isTransitive = false }

dependencies {
    api(libs.desktop.kotlinx.coroutines.core)
    implementation(libs.desktop.javacpp)
    implementation(libs.desktop.ffmpeg)

    nativeCoords(windowsClassifier).forEach { rawWindowsNatives(it) }
    nativeCoords(linuxClassifier).forEach { rawLinuxNatives(it) }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

/** Всё, что не нужно для декодирования звука и видео клипа. */
val unusedNativePatterns = listOf(
    "**/*avfilter*", "**/*avdevice*", "**/*postproc*",
    "**/ffmpeg.exe", "**/ffprobe.exe", "**/ffmpeg", "**/ffprobe",
)

fun slimNatives(name: String, classifier: String, raw: Configuration) = tasks.register<Jar>(name) {
    group = "build"
    description = "Нативы FFmpeg+JavaCPP для $classifier только с нужными библиотеками."
    archiveBaseName.set("desktop-audio-natives")
    archiveClassifier.set(classifier)
    destinationDirectory.set(layout.buildDirectory.dir("natives"))
    isPreserveFileTimestamps = false
    from({ raw.files.map { zipTree(it) } }) {
        exclude(unusedNativePatterns)
        exclude("META-INF/MANIFEST.MF", "META-INF/maven/**")
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

val slimWindowsNatives = slimNatives("slimWindowsNatives", windowsClassifier, rawWindowsNatives)
val slimLinuxNatives = slimNatives("slimLinuxNatives", linuxClassifier, rawLinuxNatives)

// Исходящая конфигурация для :desktop (см. комментарий выше).
val windowsNatives: Configuration by configurations.creating {
    isCanBeResolved = false
    isCanBeConsumed = true
}
artifacts.add(windowsNatives.name, slimWindowsNatives)

dependencies { testRuntimeOnly(files(slimLinuxNatives)) }

tasks.register("printNativeCoordinates") {
    group = "help"
    description = "Печатает координаты нативов Windows x64 и размеры после обрезки (см. также slimWindowsNatives)."
    val coords = nativeCoords(windowsClassifier)
    doLast { coords.forEach { println(it) } }
}

tasks.test {
    maxHeapSize = "512m"
}
