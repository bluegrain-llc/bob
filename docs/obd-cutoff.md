# OBD test cutoff — 2026-12-07

This document preserves the historical preview introduced in
[PR #49](https://github.com/bluegrain-llc/bob/pull/49), including its old package,
credentials and fixed-reader instructions. For the current native app, supported
adapter profiles, selected-ECU reads and private problem reports, use
[the Android acquisition workflow and completion audit](obd-acquisition.md).

Feature work stops at the verified Toyota VIN candidate milestone. The cutoff
includes the earlier catalog, native AI/helper tools, owner phone capture and
analysis, Toyota P5 interpretation, vehicle/route discovery and VIN matching.
It incorporates main through `a4909b2`. No deployment or vehicle operation was
performed while preparing this handoff.

## Try the phone build

The shareable debug-signed preview is built with empty server/token defaults:

```sh
adb install -r artifacts/releases/bob-0.7.0-preview.apk
adb shell am start -n dev.bob.assistant/.MainActivity
```

Use **Конфигурация → Сервер** to select your backend and account. Existing app
preferences survive an update. Configure the backend process with
`BOB_DIAGNOSTICS_ROOT` pointing to the prepared catalog directory, then restart
it through your usual development/service procedure. In this workspace that
directory is `/extra/dkropachev/mechanic-helper-2/artifacts/obd-catalog`.

The APK can also be rebuilt with `scripts/build-distribution-apk.sh`. It checks
that the generated connection defaults are empty and that private configured
connection values are absent from the packaged code. This command builds a
preview; it does not install it or deploy the backend.

## Test without a dongle

With the prepared catalog configured, try these in a regular dialog:

1. Ask which diagnostic information is prepared for a **US Toyota Camry 2000**.
   Expect a coverage card and specific gaps, not a claim of complete support.
2. Ask for the source/reference evidence behind an available metric. Expect
   source and protocol distinctions, units and unresolved applicability.
3. Ask for Toyota source VIN candidates using the **synthetic** value
   `000BR00E030123456`, region `NA`, category `1`, route selector `33`.
   The source candidate is Corolla/type10103. It does not establish a real
   VIN/check digit, year, engine or installed ECU.
4. Ask about a missing or ambiguous vehicle/metric. Expect an explicit missing
   or unresolved result rather than a fabricated measurement or healthy verdict.

For API callers, the same tools use the authenticated selected-session
`/v1/tools` interface. See [the API guide](dialogs-and-media.md) and
[diagnostic tool usage](../diagnostics/README.md).

## Test a later live connection

Open **Устройства → OBD-II**, connect the phone to the adapter's Wi-Fi, and
enter its IPv4 address and TCP port. Select a vehicle label/year and explicitly
start the finite capture. The phone retains a local copy. Upload is a separate
action; if adapter Wi-Fi has no internet route, switch back to the backend's
network before uploading.

The snapshot acquires six standard scalar quantities: coolant temperature,
RPM, speed, intake temperature, airflow and throttle. It also retains standard
capability, fault, identity and selected frame00 replies. Native phone analysis
currently interprets reviewed Service01 quantities; raw capture presence does
not mean all those other services have native interpretation.

After upload, ask Bob to find and analyze your latest OBD capture. The backend
checks owner and raw/source hashes. Selected values require earlier support
from the same protocol and full ECU address. Partial/unsupported/no-data replies
remain evidence. The vehicle labels are user claims.

Bluetooth and USB OBD are follow-up issues. No dongle was available during
preparation, so generic-adapter compatibility remains unverified. Physical
validation will come from these live connections and problem reports.

## What this cutoff contains

- 71 registered source families; 62,293 core definitions and 86,138 separate
  reference records in the prepared local snapshot. These are not compatible
  vehicle counts.
- 54 US planning cards across ten must-have nameplates and six checkpoint years from
  2000 through 2025, containing 419 retained EPA configuration rows. Complete
  installed engine/ECU binding remains unestablished for all 54.
- Native catalog/reference lookup, Toyota P5 supplied-response arithmetic,
  regional source vehicle/install/category/route lookup and VIN11 candidates.
- Explicit Wi-Fi/TCP phone captures, owner-scoped upload/raw lookup and native
  Service01 analysis for 24 reviewed core quantities. Four source issues remain
  visible; the phone's fixed polling still acquires six quantities.
- Offline MCP interpreters and read-only firmware/calibration inspection.

There is no flash, coding, active-test or fault-clearing executor in this cutoff.
Full DiagZone parity, additional modules and exact engine/ECU coverage remain
backlog work. The 80% target is retired.

## Must-have Montero and Traverse

The must-have list includes Mitsubishi Montero and Chevrolet Traverse. Montero
has 2000/2005 checkpoint cards; the retained EPA snapshot lists US configurations
for 2000–2006. Montero Sport and foreign-market Pajero/Shogun definitions remain
separate. No Montero-specific OBDb snapshot or OEM request binding is established.

Traverse has 2010/2015/2020/2025 cards and a retained OBDb snapshot with 130
commands and 133 signals. Source-year examples remain distinct from engine/ECU
fitment. AI/helper catalog, read-plan and card queries can inspect available
evidence; the phone still acquires its six standard quantities.

Try asking for **Mitsubishi Montero 2000** and **Chevrolet Traverse 2015**, then
ask which engine/ECU bindings and OEM quantities are missing. Follow-up work is
tracked in [#50](https://github.com/bluegrain-llc/bob/issues/50) and
[#51](https://github.com/bluegrain-llc/bob/issues/51). Physical validation remains
deferred to live users. OBDb definitions retain CC-BY-SA-4.0 attribution and
share-alike terms; see each retained source provenance and LICENSE.

## Source packs and a fresh checkout

The source code and generated-fixture tests are committed. Large databases,
upstream source snapshots and owner captures remain ignored local artifacts.
This preserves source reuse boundaries; original Toyota/OEM databases are not
published with the code. A fresh checkout cannot reproduce the complete local
catalog merely by setting an environment variable. Optional source-dependent
tools can return unavailable until their evidence has been prepared.

Use [reproduction instructions](../diagnostics/README.md#reproduce-and-inspect)
and the source-specific setup sections for an independent preparation. A small
redistributable test/source pack and clean-checkout setup are tracked in [#41](https://github.com/bluegrain-llc/bob/issues/41).
The local prepared snapshot remains available for this handoff.

## Automated checks

```sh
python3 -m venv .venv-diagnostics
.venv-diagnostics/bin/pip install -r diagnostics/requirements-data.txt
.venv-diagnostics/bin/python -m unittest discover -s diagnostics -p 'test_*.py'
cargo fmt --manifest-path backend/Cargo.toml -- --check
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
cargo test --locked --manifest-path backend/Cargo.toml
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 android/gradlew -p android testDebugUnitTest lintDebug -PbobDistribution=true
```

Prepared-source checks are separate and require the reviewed local evidence:

```sh
cargo test --release --locked --manifest-path backend/Cargo.toml -- --ignored
```

The [cutoff validation summary](obd-cutoff-validation.json) records the current
results and artifact hashes. Earlier research proofs remain historical evidence;
the merge/formatting changes do not retain every earlier implementation hash.

## Remaining work and parked prototype

[The backlog](obd-backlog.md) links four GitHub epics and eighteen native
sub-issues. Start with source-pack reproducibility, selected-ECU acquisition,
live reports and the older-card recipe gaps. Later programming work remains
separate from ordinary diagnostic reads.

Today's P3/P4 prototype is excluded from runtime and saved locally under
`artifacts/obd-catalog/cutoff-wip-legacy-read-20261207/`. The manifest preserves
its files/hashes and `prototype.patch` reproduces the changes on the pre-merge
VIN cutoff. Follow-up [#35](https://github.com/bluegrain-llc/bob/issues/35) owns completion, including request/support/exception
gates, live-special versus freeze-basic rules, packed-time display, source
attribution and full parity/helper verification. It is not part of the preview.

## Subsequent Toyota P3/P4 work

The parked prototype described above is historical. See the
[current supplied-response and checkpoint preparation](toyota-legacy-preparation.md)
for its implemented runtime successor and the exact engine/ECU binding work
that remains open in issue #35.
