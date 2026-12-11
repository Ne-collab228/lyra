# Сборка «Волны»

## Требования
- Linux, JDK 17+ (проверено на OpenJDK 21; байткод — Java 17).
- Gradle ставить не нужно: используется wrapper (`./gradlew`, Gradle 9.9.4, скачивается автоматически).
- Android SDK в `/opt/android-sdk`.

## Установка Android SDK
```bash
./scripts/setup_android_sdk.sh
export ANDROID_HOME=/opt/android-sdk   # либо файл local.properties: sdk.dir=/opt/android-sdk
```
Скрипт идемпотентен: ставит cmdline-tools, принимает лицензии, ставит `platform-tools`,
`platforms;android-37.1`, `build-tools;37.0.0`. Версии переопределяются переменными
`ANDROID_PLATFORM`, `ANDROID_BUILD_TOOLS`, `CMDLINE_TOOLS_BUILD`, `ANDROID_SDK_ROOT`.
`local.properties` в git не попадает.

## Сборка и тесты
```bash
./gradlew assembleDebug assembleRelease   # оба APK
./gradlew testDebugUnitTest               # unit-тесты (JUnit)
```
Если репозиторий Maven Central отвечает `429 Too Many Requests`, повторите с
`./gradlew --no-parallel --max-workers=1 ...` (параллельные загрузки упираются в лимит прокси).

## Где APK
- debug: `app/build/outputs/apk/debug/app-debug.apk` (applicationId `com.volna.music.debug`, ~26 МБ)
- release: `app/build/outputs/apk/release/app-release.apk` (`com.volna.music`, подписан, R8 + shrinkResources, ~2 МБ в каркасе; вырастет вместе с кодом)

Проверка:
```bash
/opt/android-sdk/build-tools/37.0.0/aapt2 dump badging app/build/outputs/apk/release/app-release.apk
/opt/android-sdk/build-tools/37.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

## Подпись
- Keystore: `keystore/volna-release.jks` (PKCS12, алиас `volna`), параметры — `keystore/keystore.properties`
  (`storeFile` задан относительно корня репозитория). Каталог `keystore/` намеренно не в `.gitignore`.
- `app/build.gradle.kts` читает файл свойств; если его нет, release собирается неподписанным.
- Внимание: пароли лежат в репозитории — подходит только для личного неофициального приложения.
  Если репозиторий станет публичным, ключ нужно перевыпустить и убрать из истории.

## R8 / ProGuard
`app/proguard-rules.pro`: правила для kotlinx.serialization, Media3 (MediaSessionService), OkHttp.
Room и Hilt поставляют consumer-правила в своих AAR. Правила проверены только на каркасе —
после появления реального кода обязательно прогонять release-сборку на устройстве.

## Версии
| Компонент | Версия |
|---|---|
| Gradle (wrapper) | 9.9.4 |
| Android Gradle Plugin | 9.5.3 (встроенный Kotlin, `kotlin-android` не нужен) |
| Kotlin / Compose compiler plugin / serialization plugin | 2.4.21 |
| KSP | 2.3.15 |
| compileSdk / targetSdk / minSdk | 37.1 / 37 / 26 |
| Compose BOM | 2026.12.00 (Material 3 1.5.0, Compose UI 1.13.1) |
| Activity Compose | 1.13.0 |
| Navigation Compose | 2.10.2 |
| Lifecycle | 2.11.1 |
| Media3 (exoplayer, session, ui, datasource-okhttp) | 1.11.1 |
| Room (через KSP) | 2.8.5 |
| DataStore Preferences | 1.3.0 |
| AndroidX WebKit | 1.18.0 |
| OkHttp | 5.5.1 |
| kotlinx.serialization-json | 1.13.0 |
| kotlinx.coroutines | 1.11.0 |
| Coil 3 | 3.7.0 |
| Hilt / hilt-navigation-compose | 2.61 / 1.4.0 |
| JUnit | 4.13.2 |

Все версии — в `gradle/libs.versions.toml`.

### Почему так
- AGP 9.x и compileSdk 37.1: актуальные Compose/Coil/OkHttp/core-ktx требуют compileSdk 37.1 и AGP 9.1+.
  AGP 8.13 (последний для Gradle 8.14) их не пропускает, поэтому wrapper переведён на Gradle 9.9.4
  (AGP 9.5 требует Gradle 9.6+).
- Hilt, а не ручной DI: ViewModel + Compose, `MediaSessionService`, Room, DataStore и OkHttp
  удобно собираются графом; Hilt 2.59+ работает только с AGP 9, что у нас выполняется.

## Структура пакетов (`com.volna.music`)
`data/{innertube,auth,db}`, `player`, `wave`, `di`, `ui/theme`,
`ui/screens/{home,search,collection,player,settings,login}` — пока заглушки `Placeholder.kt`;
рабочий код: `MainActivity`, `VolnaApp` (Hilt), `ui/theme/Theme.kt`, `ui/screens/home/WaveHomeScreen.kt`.

## Проверка release APK (R8)
```bash
./gradlew assembleRelease
./scripts/check-release-apk.sh      # классы Hilt/Room/serialization/Media3/NewPipe/OkHttp не вырезаны и есть в dex
```
Скрипт сверяется с `app/build/outputs/mapping/release/mapping.txt` и `apkanalyzer dex packages`.
Без keystore (worktree) release получается неподписанным: `app-release-unsigned.apk`.
Тест запуска с настоящим графом Hilt: `./gradlew testDebugUnitTest --tests '*StartupHiltTest*'`.
