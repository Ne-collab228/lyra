import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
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

// После createDistributable: один jar вместо ~90 и ссылка на архив классов (см. StartupArchive). Java ищет каждый класс
// по всем jar по очереди: с одним jar запуск короче, а архив на компьютере пользователя строится в несколько раз быстрее.
// Нативные библиотеки FFmpeg остаются отдельным jar: javacpp распаковывает их в папку с именем jar, и из общего jar
// они копировались бы заново после каждого обновления.
abstract class MergeAppJars : DefaultTask() {
    @get:Internal abstract val appDir: DirectoryProperty
    /** Список классов для архива; кладётся рядом с jar. */
    @get:Internal abstract val classList: RegularFileProperty

    @TaskAction
    fun merge() {
        val dir = appDir.get().asFile
        val cfg = dir.resolve("Lyra.cfg")
        classList.get().asFile.copyTo(dir.resolve("lyra.classlist"), overwrite = true)
        val lines = cfg.readLines()
        val prefix = "app.classpath=\$APPDIR\\"
        val (natives, code) = lines.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.partition { "natives" in it }
        if (code.size < 2) return // уже объединены
        val tmp = dir.resolve("lyra.tmp")
        val seen = HashSet<String>()
        val services = LinkedHashMap<String, LinkedHashSet<String>>()
        val multiRelease = code.any { name ->
            JarFile(dir.resolve(name)).use { it.manifest?.mainAttributes?.getValue("Multi-Release") == "true" }
        }
        // даты записей постоянные или из исходного jar: одинаковый состав даёт одинаковый файл
        val fixed = 315_619_200_000L
        ZipOutputStream(tmp.outputStream().buffered()).use { out ->
            fun put(name: String, time: Long, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name).also { it.time = time })
                out.write(bytes)
                out.closeEntry()
            }
            put("META-INF/MANIFEST.MF", fixed, ("Manifest-Version: 1.0\r\n" + (if (multiRelease) "Multi-Release: true\r\n" else "") + "\r\n").toByteArray())
            for (name in code) ZipFile(dir.resolve(name)).use { zip ->
                for (e in zip.entries()) {
                    val n = e.name
                    when {
                        n == "META-INF/MANIFEST.MF" || n.endsWith("module-info.class") -> {}
                        n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith(".DSA")) -> {}
                        n.startsWith("META-INF/services/") && !e.isDirectory ->
                            services.getOrPut(n) { LinkedHashSet() } += zip.getInputStream(e).reader().readLines().filter { it.isNotBlank() }
                        seen.add(n) -> put(n, e.time, zip.getInputStream(e).readBytes()) // первый по порядку classpath побеждает, как при запуске
                    }
                }
            }
            for ((name, providers) in services) put(name, fixed, providers.joinToString("\n", postfix = "\n").toByteArray())
        }
        // jnidispatch.dll рядом с программой: иначе JNA при каждом запуске распаковывает её из jar в %TEMP%
        val unpackedJna = ZipFile(tmp).use { zip ->
            val dll = zip.getEntry("com/sun/jna/win32-x86-64/jnidispatch.dll") ?: return@use false
            dir.resolve("jnidispatch.dll").writeBytes(zip.getInputStream(dll).readBytes())
            true
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).take(8).joinToString("") { "%02x".format(it) }
        val merged = "lyra-$hash.jar"
        code.forEach { check(dir.resolve(it).delete()) { "не удалён $it" } }
        check(tmp.renameTo(dir.resolve(merged))) { "не переименован $tmp" }
        val result = ArrayList<String>()
        var classpathWritten = false
        for (line in lines) {
            if (line.startsWith(prefix)) {
                if (!classpathWritten) (listOf(merged) + natives).forEach { result += prefix + it }
                classpathWritten = true
                continue
            }
            result += line
            if (line == "[JavaOptions]") {
                result += "java-options=-XX:SharedArchiveFile=\$APPDIR\\lyra.jsa"
                if (unpackedJna) result += "java-options=-Djna.boot.library.path=\$APPDIR"
            }
        }
        cfg.writeText(result.joinToString(System.lineSeparator(), postfix = System.lineSeparator()))
        logger.lifecycle("Объединено jar: ${code.size} в $merged")
    }
}

val mergeAppJars = tasks.register<MergeAppJars>("mergeAppJars") {
    appDir.set(layout.buildDirectory.dir("compose/binaries/main/app/Lyra/app"))
    classList.set(layout.projectDirectory.file("cds/lyra.classlist"))
    onlyIf { appDir.get().asFile.resolve("Lyra.cfg").isFile } // на Linux у app-image другая раскладка
}
tasks.matching { it.name == "createDistributable" }.configureEach { finalizedBy(mergeAppJars) }

compose.desktop {
    application {
        mainClass = "com.volna.music.desktop.MainKt"
        // Java2D рисует только заставку и значок в трее (интерфейс рисует Skia): без Direct3D у него меньше поводов
        // показать чёрное окно на капризном видеодрайвере
        // только C1: компиляция C2 занимала во время запуска несколько ядер и добавляла около секунды до первого кадра.
        // Прокрутка и отрисовка без C2 не медленнее, звуку хватает долей процента ядра; кэшу кода задан запас (по умолчанию 48 МБ)
        jvmArgs += listOf("-Dlyra.version=$desktopVersion", "-Dfile.encoding=UTF-8", "-Xmx768m", "-Xss16m", "-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=128m", "-Dsun.java2d.d3d=false") + (if (providers.gradleProperty("lyra.software").isPresent) listOf("-Dskiko.renderApi=SOFTWARE") else emptyList())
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
    dependsOn(cp)
    doLast { println("CP=" + cp.files.joinToString(File.pathSeparator)) }
}
