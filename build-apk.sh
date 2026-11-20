#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ -z "${JAVA_HOME:-}" ] && [ -d "/usr/lib/jvm/java-17-openjdk" ]; then
    export JAVA_HOME="/usr/lib/jvm/java-17-openjdk"
fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

echo "=== SilkSocialAI Build Pipeline ==="
echo "JAVA_HOME=${JAVA_HOME:-<default>}"
echo "ANDROID_HOME=$ANDROID_HOME"

cd "$ROOT/android"
./gradlew testDebugUnitTest assembleDebug --no-daemon

APK_SRC="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$APK_SRC" ]; then
    echo "ERROR: APK not found at $APK_SRC"
    exit 1
fi

mkdir -p "$ROOT/dist"
cp -f "$APK_SRC" "$ROOT/dist/silksocial-ai.apk"
cp -f "$APK_SRC" "$ROOT/silksocial-ai.apk"

echo "=== Packaging SilkSocial Hub server.zip ==="
"$ROOT/server/build-zip.sh"

if [ -n "${EXPORT_APK_DIR:-}" ] && [ -d "$EXPORT_APK_DIR" ]; then
    cp -f "$APK_SRC" "$EXPORT_APK_DIR/silksocial-ai.apk"
fi

if [ -n "${EXPORT_READY_DIR:-}" ]; then
    mkdir -p "$EXPORT_READY_DIR"
    cp -f "$APK_SRC" "$EXPORT_READY_DIR/silksocial-ai.apk"
    cp -f "$ROOT/dist/server.zip" "$EXPORT_READY_DIR/server.zip"
    if [ -f "$ROOT/docs/README.ready.txt" ]; then
        cp -f "$ROOT/docs/README.ready.txt" "$EXPORT_READY_DIR/README.txt"
    fi
    rm -rf "$EXPORT_READY_DIR/server"
    python3 - "$ROOT/dist/server.zip" "$EXPORT_READY_DIR" <<'PY'
import os, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as zf:
    zf.extractall(sys.argv[2])
    for info in zf.infolist():
        mode = info.external_attr >> 16
        if mode & 0o111:
            os.chmod(os.path.join(sys.argv[2], info.filename), 0o755)
PY
fi

echo "=== Done ==="
ls -lh "$ROOT/dist/silksocial-ai.apk" "$ROOT/dist/server.zip"
