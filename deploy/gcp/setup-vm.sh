#!/usr/bin/env bash
set -euo pipefail
umask 022

[[ $# == 2 && $1 =~ ^[a-z0-9][-a-z0-9.]*\.[a-z0-9]+$ &&
    $2 =~ ^[a-z0-9-]+:[a-z0-9-]+:[a-z0-9-]+$ ]]
release_files=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
mountpoint -q /var/lib/garageaid
test -x /usr/local/bin/cloud-sql-proxy

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends caddy curl python3 python3-yaml ca-certificates bubblewrap

for account in garageaid-main garageaid-admin; do
    if ! id "$account" >/dev/null 2>&1; then
        state_dir=/var/lib/garageaid/${account#garageaid-}
        useradd --system --user-group --home-dir "$state_dir" --shell /usr/sbin/nologin "$account"
    fi
    install -d -o "$account" -g "$account" -m 0700 "/var/lib/garageaid/${account#garageaid-}"
done

if ! id garageaid-voice >/dev/null 2>&1; then
    useradd --system --user-group --no-create-home --home-dir /nonexistent \
        --shell /usr/sbin/nologin garageaid-voice
fi

install -d /opt/garageaid /etc/garageaid /usr/local/lib/garageaid /etc/systemd/system/caddy.service.d
install -m 0755 "$release_files/install-release.sh" /usr/local/sbin/garageaid-install-release
install -m 0644 "$release_files/verify-release.py" /usr/local/lib/garageaid/verify-release.py
install -m 0644 "$release_files/"*.service /etc/systemd/system/
install -m 0644 "$release_files/Caddyfile" /etc/caddy/Caddyfile
printf 'GARAGEAID_HOST=%s\nSQL_INSTANCE=%s\nBACKOFFICE_ORIGIN=https://%s\n' "$1" "$2" "$1" > /etc/garageaid/hosts.env
printf '[Service]\nEnvironmentFile=/etc/garageaid/hosts.env\n' > /etc/systemd/system/caddy.service.d/garageaid.conf
GARAGEAID_HOST=$1 caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
systemctl daemon-reload
systemctl enable garageaid-sql-proxy caddy
systemctl restart garageaid-sql-proxy caddy
