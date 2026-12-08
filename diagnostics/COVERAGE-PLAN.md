Current delivery: 73 named cards, including every retained US Mitsubishi Montero year from 2000–2006 and Chevrolet Traverse year from 2009–2026. The [0.7.1 data bundle](../docs/obd-priority-release.md) distributes their available evidence. Earlier checkpoint milestone counts below remain historical.

The [current vehicle-preparation audit](../docs/obd-vehicle-preparation.md)
records merged progress and the exact engine/ECU/module requirements still
open across all ten nameplates. Cards and source recipes do not establish
installed vehicle support.

# Concrete US coverage plan

The user retired the 80% target on 2026-12-07. Work is accepted by named
vehicle/configuration cards and specific diagnostic functions. Existing
catalog percentages describe their source inventories only. Physical checks
will happen through live connections and user problem reports; they do not
block source preparation.

## Initial vehicles and batches

Start with Ford F-150, Chevrolet Silverado, Ford Explorer, Toyota Camry,
Toyota Corolla, Toyota RAV4, Honda Civic and Honda CR-V. This is a practical
initial cohort drawn from the existing popular-US research scope, not a
statistical ranking of the eight largest vehicle populations.

| Batch | Exact model-year checkpoints, for each of the eight vehicles | Cards |
| --- | --- | ---: |
| 1: older cars first | 2000, 2005 | 16 |
| 2: middle years | 2010, 2015 | 16 |
| 3: recent years | 2020, 2025 | 16 |

These 48 cards are research checkpoints. They do not imply coverage of every
intervening year. Enumerate engine, fuel, transmission and drivetrain variants
from the retained EPA inventory for each card; preserve original EPA IDs and
unknown values. Then split cards by exact sourced ECU/ROM where necessary.
EPA rows identify planning variants, not compatible PIDs or every production
configuration. Expand to adjacent years only where the retained source scope
supports it. Maintain the broader MY2000–2026 research inventory.

## First functional deliverable

Prepare a common emissions diagnostic workflow: adapter capability/protocol
discovery, supported-PID discovery per ECU, available VIN/ECU identification,
stored/pending/permanent faults, freeze-frame, MIL/readiness and 24 named core
engine quantities. The exact list and Service01 IDs are in
[coverage-plan.json](coverage-plan.json).

Each operation is conditional on source/protocol/ECU support. For example,
permanent faults and accelerator-pedal data cannot be promised for all older
cars. Return unsupported, unknown or not applicable explicitly. Keep raw
requests/replies, units, provenance and the selected ECU attached to results.
Do not substitute universal healthy ranges for operating-condition evidence.

Native owner-scoped phone analysis now interprets24 reviewed Service01
quantities from retained CAN or legacy replies. It checks raw/source integrity
and uses earlier same-address/protocol bitmap chains to gate selected values.
Android discovers ECU response headers and conditionally acquires the 24
quantities using one explicitly selected address support chain. Neither source
arithmetic nor advertisement binds a quantity to every engine on a year card.

The [source matrix](COVERAGE-MATRIX.md) now materializes all 48 checkpoint
cards, including the first 16 older-car cards. Each shows retained configuration
variants, shared formula preparation/review status, source-year candidates and
workflow implementation gaps. These are source matrices, not already completed
vehicle support. DTC-service interpretation and frame00 formula binding are
implemented with explicit gaps for legacy0A, manufacturer additional frames
and four shared source issues. Six older Ford/GM cards now attach conditional
OEM recipe references; exact engine/ECU/transmission binding remains unknown.
The ten older Toyota/Honda cards retain source-specific enhanced-data gaps.
The Toyota P5 supplied-response lane is separate: its exact source categories,
Service22 DID groups and reviewed numeric arithmetic have no established
engine/model-year binding. Its inventory and four selected descriptors do not
establish P3/P4 vehicle fitment or complete any vehicle card.
Its reviewed local source lookup and supplied-response arithmetic are now
available to both native AI/helper and MCP; this is an implementation milestone,
not a model-year compatibility claim.
Automatic same-ECU/frame/route joins and direct
native freeze-frame formula execution remain separate implementation tasks.

## OEM quantities and other modules

Toyota source vehicle/install/route discovery is now available to native
AI/helper and MCP. It preserves exact regional ownership, duplicates, missing
edges, nullable physical addresses and unrecovered transport semantics across
10,789 source vehicle records. The six older Toyota cards link selected source
examples; source vehicle IDs and generation values have no established year/
engine binding. Generic ELM access remains unestablished. VIN11 source-pattern
selection is now implemented for native AI/helper and MCP with explicit
placeholder, duplicate and missing-chain states.
Only 678 of 7,437 source rows have exact regional source chains; this does not
establish year/engine/installed-ECU binding. Probe-based identity selection remains
open. [P3/P4 supplied-response request/frame selection and conversion](../docs/toyota-legacy-preparation.md)
are now implemented in native AI/helper and Python MCP paths. Exact installed
identity/source-route joins, acquisition and held dynamic/support/state/exception
prerequisites remain separate requirements.

The older Arduino Honda research lead now has selected source framing and
arithmetic, including17 channel definitions and18 private emulator bit claims.
Four supplied read rows can be interpreted through MCP with explicit source
variants and preserved integer/overflow/rounding issues. Native AI/helper reads
47 compiled reference facts. The MY2000 Civic/CR-V cards link this research
without installed-ECU bindings; no pre2002 claim is carried into MY2005 or
transplanted into HondaDiagnosticSuite's HONDA/VKWP families.

After the common workflow, add named OEM quantities to each sourced
configuration: transmission temperature first, then useful engine quantities.
Existing Ford work includes engine-specific pressure/duty, oil temperature,
FICM voltage and synchronization; GM work includes VPW logger/monitor data.
Toyota hybrid work has a separate NHW20 Prius battery-layout lane. Those
definitions do not become compatible with the initial eight vehicles through
a family-name match. Honda and other gaps start with a source inventory.

The older Ford/GM inventory has 50 unique referenced recipes across six cards,
with 119 reference appearances. Counts include alternatives and held recipes;
they are not compatible sensor or completed-configuration counts. The source
profiles are Ford PWM/CAN and GM VPW/CAN. Detect the protocol and select the
specific source route, engine and transmission before using supplied bytes.
The specific Toyota 21D9 TFT page starts Camry 2007, Corolla 2008 and RAV4 2006;
generic Toyota 2005–2011 presets do not establish older-card coverage. Honda
CVT vendor control/address fields remain held as research references.

ELMScan's public older-Toyota feature scope is now linked from the six older
Toyota cards as a research lead, without adding compatible metric counts.
The vendor describes generic ELM-compatible interfaces and module-specific
initialization timing requirements. A new supplied-PPS interpreter preserves
stored timing and enable flags, but neither a full report nor a version string
proves implemented timing or module access. Owner observations retain these
reports for later live troubleshooting; no automatic parameter writes occur.

The cards now separately audit all 2,555 enhanced OBDb source-year candidates
at the 48 checkpoints: 2,526 pass preparation checks and 29 retain review
items. A selected transmission-temperature list has 24 metric/year candidates
using 15 signal IDs across 17 middle/recent cards. These are existing retained
definitions, not new sensors or exact EPA configuration bindings. The first
older-car batch still has no selected OBDb temperature candidate; its conditional
vendor references remain a separate inventory. The source-checked
`diagnostic_plan_metric` interprets supplied replies for an exact read-plan
selector and route; no automatic poll or adjacent-year expansion is implied.

Transmission, ABS/ESC, airbag/SRS and body/electrical are separate module
cards. Start each with sourced DTC/identity reading, then named live data.
Standard emissions support never counts as ABS or airbag coverage. Report
module-specific missing definitions and transport requirements directly.

## Adapter and live-feedback requirements

Use generic ELM-compatible adapters for supported standard OBD and sourced
simple OEM reads. Older cards must retain PWM/VPW/ISO/KWP requirements.
Multi-bus switching, raw SSM/CCD/SCI, CAN FD, DoIP and J2534 get explicit
interface lanes when required; an adapter's name/version string is not proof
of those capabilities.

A prepared definition needs retained reusable source evidence, exact
request/response/filter and bit layout, units/enums, tested conversions and
failure cases, scope/selector metadata, visible conflicts, and AI/helper
access. It does not need a physical test to enter the prepared catalog.

Later user connections retain consent/owner, claimed configuration, observed
ECU/protocol and adapter capabilities, original replies, symptom/conditions,
decoder revision and reported outcome. Reports improve exact configuration
evidence; they do not automatically validate an entire model year or healthy
range. Actuator tests, fault clearing, coding, keys and flashing remain
separate future projects outside this delivery plan.


The phone acquisition lane has bounded selected-ECU FTDI USB, TCP, Classic SPP and
OBDLink CX BLE standard reads,
private local retention, separate owner-authenticated upload and AI/helper raw
lookup. This supports later user feedback without claiming continuous polling,
OEM phone routes, arbitrary BLE profiles, other USB bridges or physical validation. Exact
scope and software checks are in [the phone workflow](README.md#android-wi-fitcp-standard-snapshot).


A further Honda research lane separates67 VCAN,58 VKWP,55 HONDA and2 VVAG
source systems. All12 planned Honda cards link the inventory without assigning
its18,461 source selectors to their year/engine. The older HONDA/DIAG-H engine
lane remains separate from KWP body-module reading. Selected local numeric
facts can now interpret supplied CAN/KWP replies through MCP; these are source
candidates, not new installed-ECU or year coverage. Dedicated Arduino Honda
DLC translators are registered as hardware leads, not generic ELM equivalence.

Six selected ToCOM US listings now add engine-labelled module research claims
for the older Toyota cards: Camry 2000 5S-FE / 2005 2AZ-FE, Corolla 2000 and
2005 1ZZ-FE, and RAV4 2000 3S-FE / 2005 2AZ-FE. These remain vendor claims;
engine production fitment, installed modules and their requests/formulas are
not independently established. Vendor feature maxima are not PID inventory.
The 2019 manual explains combined engine/AT ECUs and distinct KWP bus speeds,
without assigning a protocol to any planned car. Its dedicated USB interface
does not establish generic ELM substitution. Cards expose these through
`reader_source_vehicle_claims`, separately from executable quantity candidates.

A separate 2005 Corolla ISO9141 author report has unknown market/engine and
only displayed readiness data. Its supported-PID formatter, coolant formula
and conflicting reuse notices are flagged. It adds no enhanced definition or
physical validation. Generic AI/helper context and reference lookup retain
these qualifications; original source and vendor documents remain local.

The older Toyota cards now also link a local source-layout browser from the
separately registered Toyota diagnostics project. Its regional category
memberships and older physical fields are queryable without executing the
project or a vehicle interface. Four selected engine layout facts reach native
AI/helper references; broader local search uses MCP. A source ATF entry with
PIDB4 is not assigned to a service, byte order, route, formula execution or
planned engine. The source-family generation number is not a model year.
This research lane adds no prepared OEM measurement or configuration binding.
