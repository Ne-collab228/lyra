#!/usr/bin/env bash
# Идемпотентная установка Android SDK в /opt/android-sdk (cmdline-tools, platform-tools, platform, build-tools).
set -euo pipefail

ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
CMDLINE_TOOLS_BUILD="${CMDLINE_TOOLS_BUILD:-17093898}"   # commandlinetools-linux-<build>_latest.zip
PLATFORM="${ANDROID_PLATFORM:-android-37.1}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-37.0.0}"

SDKMANAGER="$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"

if [ ! -x "$SDKMANAGER" ]; then
  echo ">> Скачиваю cmdline-tools ($CMDLINE_TOOLS_BUILD)"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fL --retry 5 -o "$tmp/clt.zip" \
    "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_BUILD}_latest.zip"
  unzip -q "$tmp/clt.zip" -d "$tmp/x"
  mkdir -p "$ANDROID_SDK_ROOT/cmdline-tools"
  rm -rf "$ANDROID_SDK_ROOT/cmdline-tools/latest"
  mv "$tmp/x/cmdline-tools" "$ANDROID_SDK_ROOT/cmdline-tools/latest"
else
  echo ">> cmdline-tools уже установлены"
fi

echo ">> Принимаю лицензии"
yes | "$SDKMANAGER" --sdk_root="$ANDROID_SDK_ROOT" --licenses >/dev/null || true

echo ">> Ставлю platform-tools, platforms;$PLATFORM, build-tools;$BUILD_TOOLS"
"$SDKMANAGER" --sdk_root="$ANDROID_SDK_ROOT" \
  "platform-tools" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS"

echo ">> Готово. export ANDROID_HOME=$ANDROID_SDK_ROOT"
