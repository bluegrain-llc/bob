# Montero and Traverse data release

GarageAid 0.8.0 distributes the data needed by the existing AI/helper diagnostic tools.
The Linux bundle contains the backend, a prepared catalog, the pinned source
evidence and a launcher. It does not require the private workspace catalog.

Download `garageaid-obd-montero-traverse-0.8.0-linux-x86_64.tar.gz` from the release,
verify it with `SHA256SUMS`, and extract it into a new directory. Configure the
backend's usual server/account/provider environment, then run:

```sh
./start-backend.sh
```

The launcher sets `GARAGEAID_DIAGNOSTICS_ROOT` to the included `catalog` directory.
It does not install a service or deploy over an existing server. Install the
0.8.0 Android preview and select this backend under **Settings → Server**.

Try asking GarageAid about **Mitsubishi Montero 2003** or **Chevrolet Traverse 2012**.
Ask for configuration variants, available source quantities and missing engine/
ECU bindings. All seven Montero years from 2000–2006 and all eighteen Traverse
years from 2009–2026 have cards. The wider plan has 73 cards; the focused bundle
contains only standard and Traverse definition snapshots. Other makes' cards
therefore retain source gaps and do not replace the full research catalog.

Montero has 12 retained EPA configuration rows and the shared standard-OBD
formulas. It has no imported Montero-specific OEM metric definitions. Montero
Sport and foreign-market Pajero/Shogun remain separate. New source builds add
[historical PCM/ROM facts and source-only MUT preparation](montero-preparation.md);
they do not add Montero-qualified enhanced reads or modify the 0.8.0 artifact. The generic formulas
do not establish that a particular ECU implements a PID; select supported
quantities using its actual replies.

Traverse has 40 retained EPA configuration rows, 130 source commands and 133
source signals. Replay produces 220 enhanced metric/year candidates. These
counts retain distinct routes and source years. They do not establish every
engine, controller or adjacent year. Module access, ECU identity and support
must still be established for the connected vehicle.

Native AI/helper `diagnostics.query` can inspect `coverage_card`, `metrics`,
`plans`, `evidence`, `context` and `readiness`. For Montero standard quantities,
query `metrics` with dataset `SAEJ1979` and an empty year; vehicle cards use the
claimed Montero year. Native phone analysis can open the included standard
source pins. The separate offline MCP `diagnostic_plan_metric` can interpret
supplied Traverse replies with exact source-year, route and formula checks.

For example, the source candidate for Traverse 2012 uses signal
`TRAVERSE_ATF_T`, command `7E2.7EA.221940`, protocol 6, transmit `7E2`, response
`7EA`. Supplied application bytes `62194064` decode to 60 °C. This synthetic
arithmetic check establishes no actual vehicle observation or healthy limit.
Wrong routes, service echoes and truncated payloads must be rejected.

The phone still acquires its six standard quantities over Wi-Fi/TCP. This data
release does not add Bluetooth/USB, OEM polling, clearing, actuator tests or
programming. Physical validation comes later through live connections and
problem reports. Exact Montero and Traverse support remains in [#50](https://github.com/bluegrain-llc/bob/issues/50)
and [#51](https://github.com/bluegrain-llc/bob/issues/51).

## Verify and rebuild the pack

From a matching GarageAid source checkout:

```sh
python3 -m diagnostics.vehicle_pack verify --root /path/to/catalog
python3 -m venv .venv-diagnostics
.venv-diagnostics/bin/pip install -r diagnostics/requirements-data.txt
.venv-diagnostics/bin/python -m diagnostics.vehicle_pack build \
  --source /path/to/catalog --output /path/to/new-catalog
GARAGEAID_PYTHON=.venv-diagnostics/bin/python scripts/build-obd-priority-bundle.sh \
  /path/to/catalog /path/to/new-bundle.tar.gz
```

The source lock lists 393 allowed public-evidence files and exact hashes. The
builder verifies those bytes, replays Traverse examples, compiles fresh indexes
and publishes the directory only after checking its manifest. Owner captures,
credentials and unrelated OEM research are excluded by the export allowlist.
Existing output directories are refused. Verification checks the listed data
and generated files; the release checksum authenticates the downloaded archive
against the publisher's recorded digest.

OBDb definitions and fixture evidence retain CC-BY-SA-4.0 licenses, provenance
and notices. OBDb requests contact at support@clutch.engineering before product
launch. Retained python-OBD reference source has its GPL-2.0-or-later LICENSE
and is inspected as evidence without execution. DOE/EPA configuration evidence
retains the public download URL, retrieval date and original snapshot hashes.
