#!/usr/bin/env bash
# 静音者 SoundKiller - macOS/Linux 一键构建
set -euo pipefail
cd "$(dirname "$0")"

if ! java -version 2>&1 | grep -q '"17'; then
  for c in "${JAVA_HOME:-}" /usr/lib/jvm/java-17-openjdk-amd64 /Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home; do
    if [ -n "$c" ] && [ -x "$c/bin/java" ]; then export JAVA_HOME="$c"; break; fi
  done
fi
echo "[*] JAVA_HOME=${JAVA_HOME:-<system>}"

if [ ! -f local.properties ]; then
  echo "[!] 缺少 local.properties，请写入 sdk.dir=<Android SDK 路径>" >&2
  exit 1
fi

./gradlew assembleDebug assembleRelease --console=plain
echo
echo "[OK] APK: $(pwd)/app/build/outputs/apk/release/app-release.apk"
echo "[i] 安装: adb install -r app/build/outputs/apk/release/app-release.apk"
