# Downloadable OBD scripts

Status: implementation design, 2026-12-08. Owner decision: use **Mozilla Rhino**.
The runtime, Android bridge, updater, signing service and workflows described here
are proposed. These documents do not enable downloads or publish a release.

## Decisions

1. Following the owner's repository-creation request, keep all script families,
   contract/SDK sources, fixtures and release tooling in
   [garageaid-obd-bridges](https://github.com/bluegrain-llc/garageaid-obd-bridges).
   Native Android code stays here. Pin SDK/host artifacts across repositories;
   scripts have independent versions, CI and release pipelines.
2. Ship Rhino and the Android bridge through the app release. Download signed
   JavaScript source packages independently of app upgrades.
3. A package contains identification settings and communication logic. There is
   no separately downloaded profile product. Prefer one package per command
   language/family, with shared helpers, rather than one copy per retail dongle.
4. Run Rhino in an isolated Android service. The permission-owning app brokers
   selected-dongle access through bounded messages, without Android/Java objects.
5. Pin one package digest for a connection's lifetime. Stage updates without
   interrupting reads or replaying accepted operations.
6. Build and qualify an immutable candidate once; promote those same bytes.
   Signatures authenticate content; qualification establishes release eligibility.

## Parts

| Document | Responsibility |
| --- | --- |
| [Architecture](architecture.md) | Components, app interface, repository layout and ownership |
| [Runtime](runtime.md) | Rhino, modules, process isolation and resource handling |
| [Android bridge](bridge.md) | Transport capabilities, asynchronous operations, consent and evidence |
| [Script contracts](contracts.md) | Entry points, message shapes, completion and error semantics |
| [Detection and basic reads](detection.md) | Package selection, identification and automatic vehicle discovery |
| [Packages](packages.md) | Format, compatibility, signatures and key lifecycle |
| [Distribution](distribution.md) | Hosting, download, activation, rollback and app upgrades |
| [Testing](testing.md) | Simulator, replay, Android/ARM and hardware qualification |
| [CI/CD](ci-cd.md) | Required checks, immutable artifacts, signing and promotion |
| [Operations](operations.md) | Implementation order, release runbooks and launch gates |

## Existing implementation versus design

The script repository has source checks, a fail-closed authoring template and an
unsigned draft builder/workflow. It has no production bridge or signer. Its
[design collection](https://github.com/bluegrain-llc/garageaid-obd-bridges/tree/main/docs/design)
is the current script-side design; app-side requirements below remain applicable.

`ObdDrivers` currently selects Classic Bluetooth, fixed-layout BLE, Wi-Fi/TCP and
FTDI USB engines from bundled `obd/drivers.json`. The catalog has a signature
verification primitive, but no remote activation. `ObdReader` still owns Kotlin
initialization/framing. Native live values and basic faults retain per-ECU
evidence. See [the investigation](../../obd-driver-investigation.md).

That JSON catalog is a migration input, not the proposed script system. No Rhino
dependency or script runner has been added to the production app yet. Proposed
module paths, commands and workflow names in these documents are implementation
contracts, not existing tools.

The earlier standalone ARM64 ART comparison measured Rhino 1.9.2 with a small RPM
parser: about 625 KiB additional unshrunk APK, 1.67 MiB added PSS after GC and
18.6 microseconds median parser-thread CPU per reply. It excluded a dedicated
Android service, transport operations, peak allocation and GC/JIT worker CPU.
These are feasibility observations, not proven budgets for this architecture.
Qualification must retain reproducible reports in CI.

## Product and policy constraints

The [binding onboarding rules](../onboarding.md#binding-product-rules) apply.
Gemini/Vosk fallback cannot repeat dongle, permission or upload actions. Updates
do not introduce first-run provider/driver questionnaires. Basic OBD discovers
protocol/ECU support without make/model/year; ambiguous physical candidates still
require deliberate selection.

Google's [Device and Network Abuse policy](https://support.google.com/googleplay/android-developer/answer/16559646)
provides an interpreted-code exception with indirect Android API access;
downloaded scripts must still comply with Play policies. This design intends to
fit that boundary. JSON naming, signatures and tests do not guarantee approval.
Native engine/bridge changes use Play app updates; downloads contain source and
metadata, never DEX, JAR or `.so`.

## Completion

Completion requires a bundled package and a separately signed downloaded revision
running through the same host, passing the host/device matrix, preserving native
evidence semantics, surviving interrupted activation and supporting rehearsed
withdrawal without app upgrades. Report each component as proposed, implemented
or blocked until that evidence exists.
