#!/usr/bin/env bash
# Apply the host-side files from the same production workflow as the binaries.
set -euo pipefail
umask 022
files=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

if ! id garageaid-voice >/dev/null 2>&1; then
    useradd --system --user-group --no-create-home --home-dir /nonexistent \
        --shell /usr/sbin/nologin garageaid-voice
fi
install -d /usr/local/lib/garageaid
install -m 0755 "$files/install-release.sh" /usr/local/sbin/garageaid-install-release
install -m 0644 "$files/verify-release.py" /usr/local/lib/garageaid/verify-release.py
install -m 0644 "$files/"{garageaid-main,garageaid-live-voice}.service /etc/systemd/system/
systemctl daemon-reload

if ! dpkg-query -W -f='${db:Status-Status}' google-cloud-ops-agent 2>/dev/null | grep -qx installed; then
    agent_install=$(mktemp)
    trap 'rm -f -- "$agent_install"' EXIT
    curl --fail --silent --show-error --location --retry 3 \
        https://dl.google.com/cloudagents/add-google-cloud-ops-agent-repo.sh -o "$agent_install"
    NEEDRESTART_MODE=l bash "$agent_install" --also-install --version=2.'*.*'
fi

config=/etc/google-cloud-ops-agent/config.yaml
merged=$(mktemp)
previous=$(mktemp)
trap 'rm -f -- "$merged" "$previous" "${agent_install:-}"' EXIT
python3 - "$config" "$files/ops-agent-live-voice.yaml" > "$merged" <<'PY'
from pathlib import Path
import sys
import yaml

current = Path(sys.argv[1])
config = yaml.safe_load(current.read_text()) if current.exists() else {}
config = config or {}
voice = yaml.safe_load(Path(sys.argv[2]).read_text())["metrics"]
metrics = config.setdefault("metrics", {})
metrics.setdefault("receivers", {}).update(voice["receivers"])
metrics.setdefault("service", {}).setdefault("pipelines", {}).update(voice["service"]["pipelines"])
yaml.safe_dump(config, sys.stdout)
PY

if ! cmp -s "$config" "$merged"; then
    had_config=false
    if [[ -f $config ]]; then
        cp -- "$config" "$previous"
        had_config=true
    fi
    install -m 0644 "$merged" "$config"
    if ! systemctl restart google-cloud-ops-agent; then
        if "$had_config"; then
            install -m 0644 "$previous" "$config"
        else
            rm -f -- "$config"
        fi
        systemctl restart google-cloud-ops-agent || true
        exit 1
    fi
fi
systemctl enable --now google-cloud-ops-agent
