#!/usr/bin/env bash
set -euo pipefail
bob_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
"$bob_root/scripts/fetch-model.sh"
if [[ -n "${BOB_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$BOB_JAVA_HOME"
elif [[ -d /usr/lib/jvm/java-17-openjdk-amd64 ]]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
fi
"$bob_root/android/gradlew" -p "$bob_root/android" assembleDebug -PbobDistribution=true --console=plain
python3 - "$bob_root" <<'PY'
import pathlib
import re
import shutil
import sys
import zipfile

root = pathlib.Path(sys.argv[1])
config = (root / 'android/app/build/generated/source/buildConfig/debug/dev/bob/assistant/BuildConfig.java').read_text()
for field in ('DEFAULT_SERVER_URL', 'PREVIOUS_SERVER_URLS', 'DEFAULT_BEARER_TOKEN'):
    if not re.search(r'\b' + field + r'\s*=\s*"";', config):
        raise SystemExit('Refusing distribution: connection defaults are not empty')
apk = root / 'android/app/build/outputs/apk/debug/app-debug.apk'
with zipfile.ZipFile(apk) as archive:
    dex = b''.join(archive.read(name) for name in archive.namelist() if re.fullmatch(r'classes\d*\.dex', name))
private = root / 'android/bob.properties'
if private.exists():
    for line in private.read_text().splitlines():
        key, _, value = line.partition('=')
        if key.strip() in ('serverUrl', 'bearerToken', 'previousServerUrls'):
            for item in value.strip().split(','):
                if item and item.encode() in dex:
                    raise SystemExit('Refusing distribution: a private connection value is present in the APK')
version = re.search(r'versionName\s*=\s*"([^"]+)"', (root / 'android/app/build.gradle.kts').read_text()).group(1)
destination = root / 'artifacts/releases' / ('bob-' + version + '-preview.apk')
destination.parent.mkdir(parents=True, exist_ok=True)
shutil.copyfile(apk, destination)
print(destination)
PY
