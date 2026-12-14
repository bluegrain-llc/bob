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
    python3 - "$policy" "$files/live-voice-availability.json" <<'PY'
import json
import subprocess
import sys
from pathlib import Path
from urllib.request import Request, urlopen

name, config = sys.argv[1:]
policy = json.loads(Path(config).read_text())
token = subprocess.check_output(["gcloud", "auth", "print-access-token"], text=True).strip()
url = f"https://monitoring.googleapis.com/v3/{name}"
headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
with urlopen(Request(url, headers=headers), timeout=30) as response:
    current = json.load(response)
existing_names = {condition["displayName"]: condition["name"] for condition in current["conditions"]}
for condition in policy["conditions"]:
    if condition["displayName"] in existing_names:
        condition["name"] = existing_names[condition["displayName"]]
policy["name"] = name
request = Request(
    url + "?updateMask=conditions,combiner",
    data=json.dumps(policy).encode(),
    headers=headers,
    method="PATCH",
)
with urlopen(request, timeout=30) as response:
    print(f'Updated alerting policy {json.load(response)["name"]}')
PY
fi
