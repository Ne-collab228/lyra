#!/usr/bin/env bash
# Smoke-проверка release APK после R8: нужные классы не вырезаны и не переименованы.
# Использование: ./scripts/check-release-apk.sh [путь к apk]
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-/opt/android-sdk}"
APK="${1:-app/build/outputs/apk/release/app-release-unsigned.apk}"
[ -f "$APK" ] || APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "release APK не найден: соберите ./gradlew assembleRelease"; exit 2; }
AZ="$SDK/cmdline-tools/latest/bin/apkanalyzer"
[ -x "$AZ" ] || AZ="$(ls "$SDK"/cmdline-tools/*/bin/apkanalyzer | head -1)"

OUT="$(mktemp)"; trap 'rm -f "$OUT"' EXIT
"$AZ" dex packages --defined-only "$APK" > "$OUT"

fail=0
need() { # need <описание> <regex по строкам вывода dex packages>
  if grep -Eq "$2" "$OUT"; then echo "ok    $1"; else echo "FAIL  $1  (нет: $2)"; fail=1; fi
}
# Имена классов в выводе — с точками; имена приложения не обфусцируются (-keep ниже), библиотечные — по правилам библиотек.
need "Application и MainActivity"           'com\.volna\.music\.(VolnaApp|MainActivity)\b'
need "Hilt: сгенерированный компонент"     'Hilt_VolnaApp|DaggerVolnaApp_HiltComponents'
need "Hilt: ViewModel-фабрики"             'com\.volna\.music\.ui\.screens\.player\.PlayerViewModel'
need "PlaybackService (Media3 session)"    'com\.volna\.music\.player\.PlaybackService'
need "Media3 ExoPlayer"                    'androidx\.media3\.exoplayer\.ExoPlayer\b'
need "Media3 MediaSession"                 'androidx\.media3\.session\.MediaSession\b'
need "Room: сгенерированные базы"          'WaveDatabase_Impl'
need "Room: база загрузок"                 'DownloadsDatabase_Impl'
need "kotlinx.serialization: сериализаторы" '\$\$serializer'
need "kotlinx.serialization: runtime"      'kotlinx\.serialization\.json\.Json\b'
need "NewPipeExtractor"                    'org\.schabi\.newpipe\.extractor\.NewPipe\b'
need "NewPipe: YouTube-сервис"             'org\.schabi\.newpipe\.extractor\.services\.youtube\.YoutubeService'
need "OkHttp"                              'okhttp3\.OkHttpClient\b'
need "WorkManager (загрузки)"              'DownloadWorker'
need "Реализации WaveEngine/MusicRepository" 'WaveEngineImpl|InnertubeMusicRepository'
[ "$fail" = 0 ] && echo "release APK: все проверки пройдены" || { echo "release APK: есть проблемы"; exit 1; }
