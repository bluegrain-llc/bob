#!/usr/bin/env bash
set -euo pipefail
bob_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
if [[ $# != 2 ]]; then
    echo "Usage: $0 PINNED_SOURCE_ROOT OUTPUT_TAR_GZ" >&2
    exit 2
fi
bob_source=$(realpath -- "$1")
bob_output=$(realpath -m -- "$2")
bob_python=${BOB_PYTHON:-python3}
if [[ -e "$bob_output" || -L "$bob_output" ]]; then
    echo "Output already exists; choose a new archive path" >&2
    exit 2
fi
mkdir -p -- "$bob_root/artifacts" "$(dirname -- "$bob_output")"
bob_stage=$(mktemp -d "$bob_root/artifacts/obd-priority-bundle.XXXXXXXX")
bob_archive=$(mktemp "$(dirname -- "$bob_output")/.obd-bundle.XXXXXXXX")
trap 'rm -rf -- "$bob_stage" "$bob_archive"' EXIT
cd -- "$bob_root"
"$bob_python" -m diagnostics.vehicle_pack build --source "$bob_source" --output "$bob_stage/catalog"
cargo build --release --locked --manifest-path backend/Cargo.toml
cp -- backend/target/release/bob-backend "$bob_stage/bob-backend-linux-x86_64"
cat > "$bob_stage/start-backend.sh" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
bob_bundle=$(cd -- "$(dirname -- "$0")" && pwd)
export BOB_DIAGNOSTICS_ROOT="$bob_bundle/catalog"
exec "$bob_bundle/bob-backend-linux-x86_64" "$@"
SH
chmod +x "$bob_stage/start-backend.sh"
cat > "$bob_stage/README.txt" <<'TXT'
Bob Montero / Traverse backend bundle — Linux x86_64, compatible glibc required.

Configure the backend's usual account/provider/server environment, then run
./start-backend.sh. The launcher sets BOB_DIAGNOSTICS_ROOT to the included catalog.
It does not configure credentials, install a service or contact a vehicle.
Point the Android app at this backend under Конфигурация → Сервер.

Ask Bob about Mitsubishi Montero 2000–2006 or Chevrolet Traverse 2009–2026.
Montero has standard OBD formulas and EPA configurations, without OEM definitions.
Traverse has attributed enhanced definitions and source-year candidates, without
complete installed engine/ECU bindings. Both require actual ECU support at use.
The Android reader remains Wi-Fi/TCP with six standard scalar quantities.

Source licenses, original notices and provenance are inside catalog/.
See catalog/README.txt for source-pack verification and offline rebuild commands.
TXT
tar --sort=name --mtime='UTC 2026-12-07' --owner=0 --group=0 --numeric-owner \
    -C "$bob_stage" -cf - . | gzip -n > "$bob_archive"
chmod 644 "$bob_archive"
ln -- "$bob_archive" "$bob_output"
echo "$bob_output"
