#!/usr/bin/env bash
set -euo pipefail
umask 077
project=${1:?Usage: apply-monitoring.sh PROJECT}
files=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
config=$(mktemp)
trap 'rm -f -- "$config"' EXIT

dashboard=$(gcloud monitoring dashboards list --project="$project" \
    --filter='displayName="GarageAid Live voice"' --format='value(name)')
if [[ -z $dashboard ]]; then
    gcloud monitoring dashboards create --project="$project" \
        --config-from-file="$files/live-voice-dashboard.json"
else
    [[ $dashboard != *$'\n'* ]]
    etag=$(gcloud monitoring dashboards describe "$dashboard" --project="$project" --format='value(etag)')
    python3 - "$files/live-voice-dashboard.json" "$etag" > "$config" <<'PY'
import json
import sys
from pathlib import Path

config = json.loads(Path(sys.argv[1]).read_text())
config["etag"] = sys.argv[2]
print(json.dumps(config))
PY
    gcloud monitoring dashboards update "$dashboard" --project="$project" --config-from-file="$config"
fi

policy=$(gcloud monitoring policies list --project="$project" \
    --filter='displayName="GarageAid Live voice unavailable"' --format='value(name)')
if [[ -z $policy ]]; then
    gcloud monitoring policies create --project="$project" \
        --policy-from-file="$files/live-voice-availability.json"
else
    [[ $policy != *$'\n'* ]]
    gcloud monitoring policies update "$policy" --project="$project" --fields=conditions,combiner \
        --policy-from-file="$files/live-voice-availability.json"
fi
