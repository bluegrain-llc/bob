#!/usr/bin/env bash
set -euo pipefail
bob_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
"$bob_root/scripts/fetch-model.sh"
if [[ -n "${BOB_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$BOB_JAVA_HOME"
elif [[ -d /usr/lib/jvm/java-17-openjdk-amd64 ]]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
fi
"$bob_root/android/gradlew" -p "$bob_root/android" assembleDebug testDebugUnitTest lintDebug --console=plain
mkdir -p "$bob_root/artifacts"
cp -- "$bob_root/android/app/build/outputs/apk/debug/app-debug.apk" "$bob_root/artifacts/bob-debug.apk"
sha256sum "$bob_root/artifacts/bob-debug.apk"
