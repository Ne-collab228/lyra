#!/usr/bin/env bash
# Smoke-проверка release APK после R8: нужные классы не вырезаны и реально лежат в dex.
# Имена в release переименованы, поэтому ищем по mapping.txt (исходное имя -> новое), а затем
# проверяем новое имя в `apkanalyzer dex packages`.
# Использование: ./scripts/check-release-apk.sh [apk] [mapping.txt]
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-/opt/android-sdk}"
APK="${1:-app/build/outputs/apk/release/app-release-unsigned.apk}"
[ -f "$APK" ] || APK="app/build/outputs/apk/release/app-release.apk"
MAP="${2:-app/build/outputs/mapping/release/mapping.txt}"
[ -f "$APK" ] || { echo "release APK не найден: соберите ./gradlew assembleRelease"; exit 2; }
[ -f "$MAP" ] || { echo "mapping.txt не найден: $MAP"; exit 2; }
AZ="$(ls "$SDK"/cmdline-tools/*/bin/apkanalyzer | head -1)"

DEX="$(mktemp)"; trap 'rm -f "$DEX"' EXIT
"$AZ" dex packages --defined-only "$APK" 2>/dev/null | grep -E '^C ' > "$DEX"

fail=0
need() { # need <описание> <исходное имя класса>
  local target
  target="$(grep -F -m1 "$2 -> " "$MAP" | sed -E 's/^.* -> ([^:]+):.*$/\1/' || true)"
  if [ -z "$target" ] || [[ "$target" == R8\$\$REMOVED* ]]; then
    echo "FAIL  $1: $2 вырезан R8"; fail=1; return
  fi
  if grep -Fq "	$target" "$DEX"; then echo "ok    $1 ($2 -> $target)"; else echo "FAIL  $1: $target нет в dex"; fail=1; fi
}

need "Application"                      'com.volna.music.VolnaApp'
need "MainActivity"                     'com.volna.music.MainActivity'
need "PlaybackService (Media3 session)" 'com.volna.music.player.PlaybackService'
need "Hilt: компонент приложения"       'com.volna.music.DaggerVolnaApp_HiltComponents_SingletonC$ComponentImpl'
need "Hilt: ViewModel"                  'com.volna.music.ui.screens.player.PlayerViewModel'
need "Hilt: ApplicationComponentManager" 'dagger.hilt.android.internal.managers.ApplicationComponentManager'
need "Room: база загрузок"              'com.volna.music.data.download.DownloadsDatabase_Impl'
need "Room: база волны"                 'com.volna.music.wave.db.WaveDatabase_Impl'
need "WorkManager: DownloadWorker"      'com.volna.music.data.download.DownloadWorker'
need "kotlinx.serialization: Json"      'kotlinx.serialization.json.Json'
need "kotlinx.serialization: сериализатор DTO" 'com.volna.music.player.ArtistDto$$serializer'
need "Media3 ExoPlayer"                 'androidx.media3.exoplayer.ExoPlayer'
need "Media3 MediaSession"              'androidx.media3.session.MediaSession'
need "OkHttp"                           'okhttp3.OkHttpClient'
need "NewPipe: наш Downloader"            'com.volna.music.data.stream.NewPipeSource$OkDownloader'
need "NewPipe: YouTube-сервис"          'org.schabi.newpipe.extractor.services.youtube.YoutubeService'
need "Rhino (NewPipe, расшифровка n/sig)" 'org.mozilla.javascript.Context'
need "MusicRepository"                  'com.volna.music.data.innertube.InnertubeMusicRepository'
need "WaveEngine"                       'com.volna.music.wave.WaveEngineImpl'

n="$(grep -c '\$\$serializer ->' "$MAP" || true)"
if [ "$n" -ge 5 ]; then echo "ok    сериализаторы kotlinx.serialization в mapping: $n"; else echo "FAIL  мало сериализаторов: $n"; fail=1; fi
[ "$fail" = 0 ] && echo "release APK: все проверки пройдены" || { echo "release APK: есть проблемы"; exit 1; }
