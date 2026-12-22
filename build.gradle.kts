// Корневой скрипт: только объявление плагинов (применяются в модулях).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.desktop.kotlin.jvm) apply false // модуль desktop
    alias(libs.plugins.desktop.compose.multiplatform) apply false // модуль desktop
}
