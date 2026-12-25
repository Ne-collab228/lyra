pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // зеркало Maven Central при 429 (стоит перед mavenCentral: Gradle не переходит к следующему репозиторию после ответа 429).
        // Без фильтра по группам: если артефакта в зеркале нет (404), Gradle идёт дальше в mavenCentral.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // модуль auth/stream: NewPipeExtractor (запасной экстрактор потоков) лежит только на JitPack
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.teamnewpipe")
                includeGroup("com.github.TeamNewPipe")
            }
        }
    }
}

rootProject.name = "volna-music"
include(":app")
include(":desktop")
include(":desktop-platform")
include(":desktop-audio")
