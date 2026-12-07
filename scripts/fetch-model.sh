#!/usr/bin/env bash
set -euo pipefail
garageaid_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
garageaid_assets="$garageaid_root/android/app/src/main/assets"
garageaid_model=vosk-model-small-en-us-0.15
garageaid_sha=30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498
if [[ -f "$garageaid_assets/$garageaid_model/am/final.mdl" && -f "$garageaid_assets/$garageaid_model/graph/Gr.fst" ]]; then exit 0; fi
garageaid_download=$(mktemp -d)
trap 'rm -rf -- "$garageaid_download"' EXIT
curl --fail --location --retry 3 --output "$garageaid_download/model.zip" "https://alphacephei.com/vosk/models/$garageaid_model.zip"
printf '%s  %s\n' "$garageaid_sha" "$garageaid_download/model.zip" | sha256sum --check --status
unzip -q "$garageaid_download/model.zip" -d "$garageaid_download"
mkdir -p "$garageaid_assets"
rm -rf -- "$garageaid_assets/$garageaid_model"
mv -- "$garageaid_download/$garageaid_model" "$garageaid_assets/$garageaid_model"
printf 'English Vosk model verified and ready.\n'
