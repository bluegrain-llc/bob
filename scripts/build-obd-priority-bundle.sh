#!/usr/bin/env bash
set -euo pipefail
garageaid_root=$(cd -- "$(dirname -- "$0")/.." && pwd)
if [[ $# != 2 ]]; then
    echo "Usage: $0 PINNED_SOURCE_ROOT OUTPUT_TAR_GZ" >&2
    exit 2
fi
garageaid_source=$(realpath -- "$1")
garageaid_output=$(realpath -m -- "$2")
garageaid_python=${GARAGEAID_PYTHON:-python3}
if [[ -e "$garageaid_output" || -L "$garageaid_output" ]]; then
    echo "Output already exists; choose a new archive path" >&2
    exit 2
fi
mkdir -p -- "$garageaid_root/artifacts" "$(dirname -- "$garageaid_output")"
garageaid_stage=$(mktemp -d "$garageaid_root/artifacts/obd-priority-bundle.XXXXXXXX")
garageaid_archive=$(mktemp "$(dirname -- "$garageaid_output")/.obd-bundle.XXXXXXXX")
trap 'rm -rf -- "$garageaid_stage" "$garageaid_archive"' EXIT
cd -- "$garageaid_root"
"$garageaid_python" -m diagnostics.vehicle_pack build --source "$garageaid_source" --output "$garageaid_stage/catalog"
cargo build --release --locked --manifest-path backend/Cargo.toml \
    --target x86_64-unknown-linux-gnu --target-dir "$garageaid_root/backend/target"
cp -- backend/target/x86_64-unknown-linux-gnu/release/garageaid-backend "$garageaid_stage/garageaid-backend-linux-x86_64"
cat > "$garageaid_stage/start-backend.sh" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
garageaid_bundle=$(cd -- "$(dirname -- "$0")" && pwd)
export GARAGEAID_DIAGNOSTICS_ROOT="$garageaid_bundle/catalog"
exec "$garageaid_bundle/garageaid-backend-linux-x86_64" "$@"
SH
chmod +x "$garageaid_stage/start-backend.sh"
cat > "$garageaid_stage/README.txt" <<'TXT'
GarageAid Montero / Traverse backend bundle — Linux x86_64, compatible glibc required.

Configure the backend's usual account/provider/server environment, then run
./start-backend.sh. The launcher sets GARAGEAID_DIAGNOSTICS_ROOT to the included catalog.
It does not configure credentials, install a service or contact a vehicle.
Point the Android app at this backend under Settings → Server.

Ask GarageAid about Mitsubishi Montero 2000–2006 or Chevrolet Traverse 2009–2026.
Montero has standard formulas, EPA rows and historical PCM/ROM facts. Retained
MUT scalar definitions are source-only; Montero enhanced read bindings are absent.
Traverse has attributed enhanced definitions and source-year candidates, without
complete installed engine/ECU bindings. Both require actual ECU support at use.
The Android reader remains Wi-Fi/TCP with six standard scalar quantities.

Source licenses, original notices and provenance are inside catalog/.
See catalog/README.txt for source-pack verification and offline rebuild commands.
TXT
tar --sort=name --mtime='UTC 2026-12-07' --owner=0 --group=0 --numeric-owner \
    -C "$garageaid_stage" -cf - . | gzip -n > "$garageaid_archive"
chmod 644 "$garageaid_archive"
ln -- "$garageaid_archive" "$garageaid_output"
echo "$garageaid_output"
