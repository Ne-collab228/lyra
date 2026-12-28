#!/usr/bin/env bash
# Демонстрационная Lyra (выдуманный каталог, без аккаунта и сети) с управлением из Minecraft.
# Использование: scripts/demo-remote.sh <папка данных>   — в ней появятся remote.port и logs/.
# Мод направляется сюда ключом -Dhvoya.lyra.dir=<папка данных>. Остановить: Ctrl+C.
# Звук идёт в никуда (-Dlyra.audio=null), позиция движется как при настоящем выводе.
# Нужен JDK 17+ (JAVA_HOME); без графического экрана — xvfb-run.
set -euo pipefail
[ $# -eq 1 ] || { echo "Использование: $0 <папка данных>" >&2; exit 2; }
repo="$(cd "$(dirname "$0")/.." && pwd)"
export LC_ALL="${LC_ALL:-C.UTF-8}"   # иначе JVM не читает не-латинские пути
mkdir -p "$1"
data="$(cd "$1" && pwd)"
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
cp="$(cd "$repo" && ./gradlew -q --max-workers=2 :desktop:printRuntimeClasspath | sed -n 's/^CP=//p')"
[ -n "$cp" ] || { echo "Не удалось получить classpath" >&2; exit 1; }
run=()
if [ -z "${DISPLAY:-}" ] && [ -z "${WAYLAND_DISPLAY:-}" ]; then run=(xvfb-run -a -s "-screen 0 1280x800x24"); fi
exec "${run[@]}" "$java" -Dlyra.demo=1 -Dlyra.audio=null "-Dlyra.version=$(sed -n 's/^desktopVersion=//p' "$repo/gradle.properties")" "-Dlyra.dataDir=$data" -Dfile.encoding=UTF-8 -Dlyra.effects=off -cp "$cp" com.volna.music.desktop.MainKt
