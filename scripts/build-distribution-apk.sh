#!/usr/bin/env bash
set -euo pipefail
garageaid_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
garageaid_build_args=()
garageaid_unconfigured=false
if [[ "${1:-}" == --unconfigured && $# == 1 ]]; then
    garageaid_build_args+=(-PgarageaidDistribution=true)
    garageaid_unconfigured=true
elif (( $# )); then
    echo 'Usage: build-distribution-apk.sh [--unconfigured]' >&2
    exit 2
fi
"$garageaid_root/scripts/fetch-model.sh"
if [[ -n "${GARAGEAID_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$GARAGEAID_JAVA_HOME"
elif [[ -d /usr/lib/jvm/java-17-openjdk-amd64 ]]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
fi
"$garageaid_root/android/gradlew" -p "$garageaid_root/android" assembleDebug "${garageaid_build_args[@]}" --console=plain
python3 - "$garageaid_root" "$garageaid_unconfigured" <<'PY'
import pathlib
import os
import re
import shutil
import sys
import zipfile

root = pathlib.Path(sys.argv[1])
sys.path.insert(0, str(root / 'scripts'))
from android_connection import verify_build

unconfigured = sys.argv[2] == 'true'
if unconfigured:
    config = (root / 'android/app/build/generated/source/buildConfig/debug/com/bluegrain/garageaid/BuildConfig.java').read_text()
    for field in ('DEFAULT_SERVER_URL', 'PREVIOUS_SERVER_URLS', 'DEFAULT_BEARER_TOKEN'):
        if not re.search(r'\b' + field + r'\s*=\s*"";', config):
            raise SystemExit('Refusing unconfigured preview: connection defaults are not empty')
else:
    verify_build(root, 'debug')
apk = root / 'android/app/build/outputs/apk/debug/app-debug.apk'
if unconfigured:
    with zipfile.ZipFile(apk) as archive:
        dex = b''.join(archive.read(name) for name in archive.namelist() if re.fullmatch(r'classes\d*\.dex', name))
    private_values = [os.environ[name] for name in ('GARAGEAID_APP_SERVER_URL', 'GARAGEAID_APP_BEARER_TOKEN', 'GARAGEAID_APP_PREVIOUS_SERVER_URLS')
                      if os.environ.get(name)]
    for private in (root / 'android/garageaid.properties', root / 'android/bob.properties'):
        if private.exists():
            for line in private.read_text().splitlines():
                key, _, value = line.partition('=')
                if key.strip() in ('serverUrl', 'bearerToken', 'previousServerUrls'):
                    private_values.append(value.strip())
    if any(item and item.encode() in dex for value in private_values for item in value.split(',')):
        raise SystemExit('Refusing unconfigured preview: a private connection value is present in the APK')
version = re.search(r'versionName\s*=\s*"([^"]+)"', (root / 'android/app/build.gradle.kts').read_text()).group(1)
suffix = '-unconfigured-preview.apk' if unconfigured else '-preview.apk'
destination = root / 'artifacts/releases' / ('garageaid-' + version + suffix)
destination.parent.mkdir(parents=True, exist_ok=True)
shutil.copyfile(apk, destination)
print(destination)
PY
