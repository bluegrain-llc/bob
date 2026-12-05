#!/usr/bin/env bash
set -euo pipefail
bob_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
bob_assets="$bob_root/android/app/src/main/assets"
bob_model=vosk-model-small-ru-0.22
bob_sha=961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4
if [[ -f "$bob_assets/$bob_model/am/final.mdl" && -f "$bob_assets/$bob_model/graph/Gr.fst" ]]; then exit 0; fi
bob_download=$(mktemp -d)
trap 'rm -rf -- "$bob_download"' EXIT
curl --fail --location --retry 3 --output "$bob_download/model.zip" "https://alphacephei.com/vosk/models/$bob_model.zip"
printf '%s  %s\n' "$bob_sha" "$bob_download/model.zip" | sha256sum --check --status
unzip -q "$bob_download/model.zip" -d "$bob_download"
mkdir -p "$bob_assets"
rm -rf -- "$bob_assets/$bob_model"
mv -- "$bob_download/$bob_model" "$bob_assets/$bob_model"
printf 'Russian Vosk model verified and ready.\n'
