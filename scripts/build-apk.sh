#!/usr/bin/env bash
set -euo pipefail
garageaid_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
"$garageaid_root/scripts/fetch-model.sh"
if [[ -n "${GARAGEAID_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$GARAGEAID_JAVA_HOME"
elif [[ -d /usr/lib/jvm/java-17-openjdk-amd64 ]]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
fi
"$garageaid_root/android/gradlew" -p "$garageaid_root/android" assembleDebug testDebugUnitTest lintDebug --console=plain
mkdir -p "$garageaid_root/artifacts"
cp -- "$garageaid_root/android/app/build/outputs/apk/debug/app-debug.apk" "$garageaid_root/artifacts/garageaid-debug.apk"
sha256sum "$garageaid_root/artifacts/garageaid-debug.apk"
