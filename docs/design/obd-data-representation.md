# OBD data: availability, user questions and representation

Research and interactive design draft, 2026-12-08. Audience: equal emphasis on
car owners and workshop mechanics. The browser draft in `design/obd-data/` uses
synthetic observations. It does not connect to a dongle, diagnose a vehicle,
execute commands, upload data or establish native feature delivery.

## Product recommendation

Organize data around the question the user is trying to answer. Keep one evidence
model, with an **Owner / Mechanic** detail switch, rather than separate products
or a wall of gauges. Offer seven related views: overview, fault evidence, signal
workbench, emissions readiness, repair comparison, running costs and coverage.
Keep all of them accessible from a conversation without losing the selected
session, ECU, sample or question. The expanded view returns to that conversation.

**A car is optional context for OBD work.** The owner's 2026-12-09 requirement
supersedes the preceding mandatory-car flow. Recommend selection before new work,
but allow adapter setup, finite reads and monitoring without a car. The separate
Cars screen owns selection and editing; its icon lives in the conversation's
bottom action strip. Profiles contain Make, Model, Year, VIN and Notes. Manual VIN
entry works; camera and photo VIN scanning are visibly unavailable placeholders.
Each session retains the car snapshot, or unassigned state, established at start.
Later selection or editing never relabels historical or active evidence.

The dongle is a communications bridge; the controllers supply most diagnostic
data. Adapter support, reachable network, ECU support, a reviewed decoder and
vehicle applicability are separate requirements. Bluetooth, BLE, Wi-Fi and USB
are transports, not different classes of engine data. ELM-compatible does not
mean every protocol, OEM network or manufacturer command is usable. See the
[ELM327 datasheet](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327DS.pdf)
and [OBDLink's coverage explanation](https://support.obdlink.com/support/solutions/articles/43000705533-are-enhanced-diagnostics-available-for-my-vehicle).

## What data can be available?

“Standard” describes the request/encoding, not universal support. Discover
support per complete ECU address and protocol. A value's existence does not
establish that its magnitude is healthy for this engine or operating condition.

| Data family | Examples and access | Owner question | Mechanic question | Suitable representation |
| --- | --- | --- | --- | --- |
| Adapter and connection | Transport, adapter identity/version claims, selected protocol, connection failures, latency; adapter supply voltage where supported | Why won't it connect? Is this old data? | Which interface/network failed? | Connection strip, last-success time, recovery steps and a separate diagnostic log |
| Standard current powertrain data | Service 01 supported PIDs: RPM, road speed, coolant/intake/ambient temperature, load, throttle, airflow, pressure, fuel trims, voltage | What is the engine doing? | Which signals change together under this symptom? | Quiet numeric rows; 2–4 time-aligned small plots with separate units; exact-value table |
| Emissions faults | Services 03/07/0A: stored, pending and permanent DTCs; MIL request and reported count | What does the warning refer to? What should I tell the workshop? | Which ECU reported which status, and on which read? | Code list grouped by ECU/status; plain-language definition plus original code and coverage |
| Freeze frame | Service 02 snapshot of supported parameters around a recorded emissions event; association/availability must be retained | What was happening when the code was recorded? | At what load, temperature and speed did it occur? | Explicitly historical event panel and key-value table; compare to current data only with separate timestamps |
| Readiness | Service 01 monitor support/completion, MIL state; other counters/PIDs where supported | Have the car's emissions self-tests completed? | Which monitor has not run? Was its support actually established? | Checklist: complete, incomplete, unsupported, unknown; never an invented overall health percentage |
| On-board test results | Services 05/06, relevant MID/TID/CID and values/limits with their source-specific interpretation | Is there evidence worth discussing? | Did this particular monitor pass its applicable limit? | Advanced test table with value, unit, limit, ECU, test ID and decoder source; hold unreviewed meanings |
| Standard identity | Service 09 VIN, calibration IDs, CVNs and supported information types | Which car/session is this saved under? | Which controller/software identifier replied? | Identity sheet showing observed, user-entered and unresolved fields separately |
| OEM engine/transmission | Conditional oil/transmission temperatures, boost targets, requested/actual values, gear, richer fault/status information | Is this extra information available for my car? | Is an exact supported signal useful for this test? | Coverage-first module page, then focused numeric plots after applicability/access are established |
| OEM chassis/body | Conditional ABS wheel speeds, SRS/ABS faults, TPMS, body/electrical states | Why is another warning light on? | Is a particular module/side/sensor reporting? | Module list; position diagram only with verified wheel/sensor mapping; per-module evidence table |
| Diesel aftertreatment | Conditional DPF differential pressure/soot estimates, regeneration status, exhaust/NOx/SCR information | Is the aftertreatment system doing something unusual? | What do the applicable pressures, temperatures and ECU estimates show? | Diesel-specific signal group; label ECU estimates and hold absent or unreviewed fields |
| Hybrid / EV | Conditional traction-battery SOC, BMS-reported SOH, pack/cell voltage, temperature, charging power and state | What affects charging/range? | What is the pack doing under a defined load/charge condition? | Charge session plot, temperature/cell distributions; retain BMS semantics and exact profile prerequisites |
| Derived journeys/costs | Integrated supported fuel-flow data, or an explicit airflow-based model, plus time/speed/distance and user fuel price; GPS from the phone | What did this trip cost? | Is the change supported by comparable measurements? | Trip ledger with method, input coverage and missing intervals; incomplete totals withheld |
| Saved diagnostic evidence | App-created sessions, notes, symptom markers, before/after captures, source versions and reviewed exports | What changed? Can I show the workshop? | Can I reproduce and compare this evidence? | Session timeline, matched-condition comparison and redacted report preview |

The classic service overview is documented by
[Snap-on](https://www.snapon.com/DiagnosticsManuals/Help/OBDII/Content/Common/Help%20Topics/OBD/OBDII%20Service%20Modes.htm).
Its standard powertrain view is distinct from enhanced diagnostics; freeze frame
is historical, and Mode 06 interpretation can depend on OEM information.
[OBDLink](https://support.obdlink.com/support/solutions/articles/43000724694-get-started-with-your-obdlink-adapter-ios-and-android-)
documents separate enhanced modules and OEM live parameters. Its coverage matrix
is evidence about that vendor's hardware/software, not a GarageAid entitlement.
[OVMS's Nissan Leaf documentation](https://docs.openvehicles.com/en/latest/components/vehicle_nissanleaf/docs/index.html)
provides a concrete EV example with SOC, BMS voltage/temperature and charging
metrics, alongside model-year and hardware/network restrictions. This establishes
the type of data that can exist, not access through a generic GarageAid dongle.

## Standard versus car-specific data within the known car

| Layer | Role within the known car | What remains conditional? |
| --- | --- | --- |
| Connection | Connect in this car's context | Actual adapter capabilities, OS permission, endpoint, reachable bus and protocol |
| Standard encoding | Shared definitions, this car's observations | Per-ECU PID support, valid reply, unit, source-null policies, decoder integrity |
| Generic description | Explain a reported code for this car | Exact DTC definition/version; manufacturer-specific code definitions must stay unresolved without a source |
| Operating interpretation | Apply the known powertrain and recorded conditions | Temperature, RPM, load, ambient conditions and sourced references; no universal green/red bands |
| OEM signal decoding | Select candidate definitions for this car | Exact ECU/software, route, session, security and decoder version; known make/model/year is not complete applicability evidence |
| History comparison | Use visits already associated with this car | Same metric semantics, compatible ECU/source, comparable conditions and sufficient data |
| Inspection eligibility | No universal verdict | Jurisdiction, applicable vehicle rules, exceptions, date and other inspection requirements |

A VIN reply is observed identity evidence. It is not proof of the installed
engine, matching ECU/software or every supported metric. A user-entered model is
a claim, not confirmation. Candidate source configurations stay candidates.
An OEM signal cannot become “available” just because the user selected its brand.

Pure EVs must not receive placeholder RPM, fuel trim or catalyst rows. Hybrids
can have both combustion and traction systems; neither their EV coverage nor
their standard PID coverage should be inferred from the other. Modern standards
also evolve: “EV data is always proprietary” would be too broad. Discover actual
standard support and require reviewed implementations for whatever is displayed.

## User angles and the seven drafts

| Draft | Owner emphasis | Mechanic emphasis | Interaction and limits |
| --- | --- | --- | --- |
| Overview | What was found, what remains unknown, what to discuss | Acquisition scope, selected ECU and evidence to open | A short evidence summary links into the same session; no health score or roadworthiness verdict |
| Fault evidence | Meaning of the warning and useful event context | Raw code/status, ECU, retained frame, exact read provenance | Stored/pending/permanent tabs; frame details; “Ask about this evidence” retains selection; no automatic parts replacement or code clearing |
| Signal workbench | A small useful group with explanations | Thermal, fuel/air and electrical presets with graph/table parity | Select a sample, retain the time/ECU, show discontinuities, stop demo monitoring independently of navigation |
| Emissions readiness | Which self-tests have completed | Full supported/incomplete/unknown matrix and MIL state | Explicit state labels; no jurisdiction-free “will pass” badge or universal drive-cycle advice |
| Repair comparison | What measurements changed since this car's last visit | Matched operating conditions, same vehicle and source, deltas with units | Use this car's visits directly; comparable / mismatched-condition examples; a difference is not proof of repair |
| Running costs | Trip distance, consumption and money when inputs permit | Data coverage and calculation method | User-entered fuel price; an input-complete example versus a gap; no extrapolated bill, GPS claim or precise range from missing inputs |
| Coverage & systems | What this car/dongle can and cannot show | Acquisition, source and fitment evidence per module | Standard support separate from prepared OEM sources; pure EV empty state; no locked-feature upsell based on nonexistent support |

Secondary angles: intermittent-fault timelines; cold-start/warm-up sessions;
used-car evidence review; battery/charging investigations; workshop handover;
learning what a signal means. These reuse the seven views rather than create
more top-level destinations. A pre-purchase summary cannot certify crash history,
odometer authenticity, future reliability or absence of faults.

## Evidence and state contract

Every observation should retain session and sequence, origin, complete ECU
address/protocol, request/metric ID, observed time, receipt time, unit, decoder
version, source/verification state, raw-capture reference and connection segment.
Vehicle association and user labels remain separate from observed ECU identity.
Derived values additionally record method/version, assumptions, inputs, interval
coverage and any user-entered price. No silent joining across vehicles or units.

Distinguish **not requested**, **support unknown**, **not supported**, **no reply**,
**response pending**, **negative/restricted**, **malformed**, **source null**,
**decoder disagreement**, **stale** and **connection lost**. None means zero.
On disconnect retain the last value as historical evidence, show last-success
time and break the chart. Show no connecting line across missing acquisition.
Phone/server arithmetic agreement is not physical validation or a health verdict.

Read, monitor, save, ask AI, upload and share are distinct actions. A selected
sample can be included in conversation context; raw upload and customer sharing
retain explicit review/consent. A session is bound to the known car before reads
start. Changing cars creates a separate acquisition context and never relabels
the previous car's evidence. Redact VIN and private notes in export previews.
Voice fallback preserves selections and accepted actions, and never replays
reads, reports or uploads. Viewing a screen starts no device operation.

## Current repository support, checked against code

At `b81a189`, native `ObdPlan.kt` lists **24** reviewed standard Service 01
quantities. These include RPM/speed; coolant/intake/ambient temperatures; calculated
and absolute load; throttle/relative throttle/pedal D; MAP/MAF/barometric pressure;
short/long trims for banks 1/2; ignition advance; fuel rail gauge pressure;
control-module voltage; fuel level; runtime; warm-ups since clearing; and distance
with MIL on. Each is conditional on the selected ECU's support chain.

`ObdDataView.kt`, `ObdTelemetry.kt` and `ObdMonitoringService.kt` implement shared
summary/table/graph views, local sessions, segmented monitoring, Stop, timestamps
and decoder discrepancy notices. See [shared OBD views](obd-shared-views.md).
The older finite-read acquisition document's “not continuous polling” boundary
describes that original path; it does not erase the newer monitoring service.

Backend retained-capture interpretation supports bounded emissions faults,
readiness, standard identity and other reviewed workflows. These are not the
same as native presentation or always-present fresh captures. Fault interpretation
has external source prerequisites not distributed in the public priority pack;
the draft must not imply installation makes all code definitions usable.
See [fault/readiness](../obd-fault-readiness.md),
[identity](../obd-standard-identity.md) and [diagnostic history](../obd-diagnostic-history.md).

[Named modules](../obd-named-modules.md) prepare four categories: transmission
temperature, ABS/ESC, SRS and body/electrical. They interpret supplied replies;
they do **not** add native enhanced acquisition or establish installed fitment.
For example, the selected Explorer 2015 source has a transmission-temperature
definition; its presence cannot become a live reading in the UI. EV traction
telemetry, DPF workspaces, trip accounting and matched repair comparison remain
design proposals here. Broad catalog counts are not available-signal counts.

## Delivery sequence

1. Extend existing conversation views with consistent evidence headers, a
   support browser, approachable explanations and fault/readiness entry points
   that reflect the actual source prerequisites. Preserve current graph/table
   semantics and shared AI focus.
2. Preserve the known car's association through every view, symptom marker and
   matched-condition comparison. Keep reports local until reviewed.
3. Validate exact OEM acquisitions on actual hardware/vehicles, then unlock
   individual applicable modules. Add diesel/EV views only with those inputs.
4. Add journeys and costs after acquisition completeness, fuel/energy semantics,
   storage and privacy behavior can support defensible calculations.

These are product recommendations, not an implementation commitment.

## Preview and verification

Serve only the public draft directory:

```sh
python3 -m http.server 19086 --bind 0.0.0.0 --directory design/obd-data
```

Open `http://localhost:19086/`. The review controls switch audience and evidence
state. This older prototype supplies a car before OBD opens and shows it read-only;
it does not model the current native optional-car flow. Developer
fixture URLs (`?vehicle=petrol`, `diesel` or `ev`) exercise different known cars;
there is no car selector on the OBD screen. All profiles and observations are
illustrative and do not establish live compatibility. Screens use the
existing cobalt/slate roles and system type. The browser is a responsive design
reference; native Android dp/sp, system Back, TalkBack, hardware access and actual
vehicle behavior require native implementation and verification.

Browser verification of the known-car revision covered 1,008 combinations of
view, audience, known car, evidence state and viewport width (320, 390, 840 and
1440 pixels), with no document overflow or runtime errors. Its 3,102 assertions
checked retained car identity, absence of anonymous flows, direct same-car
comparison, distinct car/session context and applicable source controls.
Earlier interaction checks also exercised shared graph/table selection, missing
samples, conversation return, monitoring/Stop, fault statuses, matched/mismatched
conditions, editable fuel price and missing-input totals. Syntax and whitespace
checks passed. These results validate the browser proposal only.

Impeccable first-viewport checks passed at 1440×1000, 390×844 and 320×800 after
one compact-header correction. Captures cover all seven views on desktop and
phone, plus a dark signal workbench. The review artifacts live under
`.impeccable/review/obd-data/`. Existing DESIGN.md roles, system type, quiet rows
and graph/table evidence semantics were checked against the native source and
committed device screenshot. Browser pixels are illustrative, not Android dp/sp.
The existing system files were preserved; pre-existing Russian-first copy in
DESIGN.md was not rewritten. Raster assets are not used by this draft.

The independent finish review requested readable phone chart axes and a corrected
inherited-direction citation in the surface brief. The correction uses the actual
plot width as its SVG coordinate width, preserving 12-pixel annotations, shared
time positions and missing intervals across viewport changes. The review had no
QUALITY BAR catalog card for independent ceiling calibration; no approved image
comp was required for this extension of the existing evidence surface.

The reviewer scored both requested corrections **resolved**, with disposition
**ship** for that correction list. Six updated light/dark plot captures were
reviewed at desktop, 390px and 320px; this verdict is scoped to the fixes, not a
new whole-surface approval. Browser measurements also confirmed 12px rendered
axes at 320, 390, 840 and 1440px, preserved graph/table gap selection after resize
and a working persistent Stop action from the overview.

The subsequent known-car review requested clearing and gating an opened source
detail when switching cars. The draft now clears that detail on every car change
and independently guards the Explorer-specific panel by its applicable fixture.
Focused transition checks cover Explorer → Golf and Explorer → Leaf, including
returning to Explorer without restoring the previous open panel.
The reviewer scored this car-context correction **resolved**, with disposition
**ship** scoped to that fix after checking all seven recaptures.


## Native implementation

Cars manages account-scoped profiles independently of OBD. Adapter setup always
opens directly. Reading entry recommends a car through a link to the separate
Cars screen; reads and monitoring also work without one. Selection and profile
edits affect future sessions; existing monitoring keeps its original snapshot and
remains stoppable. SQLite and owner-scoped server retention preserve each stream's
immutable vehicle snapshot; migrated legacy streams remain unbound. A car's
identity never establishes adapter or ECU compatibility.

Telemetry synchronization follows the server's `next_before_seq` cursor and
retains progress across interrupted history downloads. Session discovery still
returns the newest 50 sessions; complete sample paging applies within those
discovered sessions. Attempts alternate which direction runs first and retain
their next session, so slow history refreshes cannot repeatedly consume the
upload budget. Partial sessions keep their page
cursor while later sessions get a turn. Transfers retain full raw
adapter evidence: samples are limited to 512 KiB, with at most 1 MiB of sample
documents per page or Android upload batch. The existing 2 MiB request limit
also covers presentation metadata. Imported sessions refresh their server state;
their presentation uploads use `update_state=false` to preserve changes made by
the recording phone. Existing clients that omit this flag retain their previous
state-update behavior. These transfer changes require matching Android and backend
updates; they do not deploy either component. Migration leaves legacy sessions
without state ownership; new local acquisition establishes it explicitly.

Native evidence offers all seven lenses and Owner/Mechanic detail. Signals reuse
the existing graph/table samples, selection and gap rules. Fault/readiness views
interpret only an explicitly uploaded saved snapshot via the existing source-checked
review endpoint; opening a lens uploads nothing. Comparison joins only the same
car, full ECU, protocol, decoder and unit, labels unmatched conditions, and makes
no improvement claim. Running costs remain unavailable until a supported complete
input path exists. Manufacturer-specific coverage is not inferred from a car name.

The browser’s synthetic values remain a design proposal, separate from native
implementation and physical dongle validation.

Verification for this implementation:

- Android debug build and lint: successful, zero lint errors. Existing lint
  warnings remain; no claim is made that the repository is warning-free.
- 136 JVM tests passed, including comparison rejection for mismatched ECU,
  protocol, source, units and missing measurements.
- Native emulator checks passed for account isolation, immutable imports,
  migration without assigning a car to old evidence, background reconnection and
  Stop, and graph/table selection across expansion, recreation and a moving
  600-sample window. Decoder mismatches retain original evidence.
- All seven views and the preceding Vehicles flow passed at 1080×2400/420dpi,
  dark theme with font scale 1.3, and 1600×2560/240dpi tablet size. The native
  View menu keeps every lens directly reachable with enlarged text.
- Backend stream identity/idempotence tests and clippy passed. Legacy unbound
  streams cannot acquire the current car through a retry or synchronization.
- The corrected browser preview passed 1,008 combinations without a car
  selector, identity loss, page overflow or runtime errors.

These are emulator and retained-evidence checks; physical adapter/vehicle
compatibility and availability of deployment-specific source files are separate.
The incumbent Material 3 tokens, typography and light/dark roles were preserved.

The finite-read emulator scenario also passed with a pre-established working
vehicle: explicit connection test, ECU choice, reviewed read plan and local
capture; recreation sent no duplicate commands or upload. An uncertain upload
used its existing status request rather than resending the capture.

The independent Impeccable full finish review returned **ship** for the browser
proposal and native implementation at this emulator/source-inspection scope.
It validated all 20 required captures and identified no material findings.

PR integration: rebased onto the snapshot-recovery fix in main (#97), preserving
explicit retry target checks, saved local failure help and upload-ID reconciliation.
The integrated debug/instrumentation builds, 141 JVM tests and lint passed.
