# OBD knowledge extraction and helper integration

Research snapshot: 2026-12-07. Scope: common US vehicles from model year 2000
onward, including discontinued models. The working priority list contains 126
nameplates; it is not a fleet-weighted popularity census.

Latest policy: prepare source data without waiting for physical testing. See
[the data-preparation audit](#data-preparation-with-deferred-live-validation)
for measured progress and its denominator.

## What DiagZone supplied

The inspected Android build was `com.diagzone.pro.v2` version `2.00.033`, APK
SHA-256 `22f03b072b4a3cb67d1202cdd0e3698a7e10522ff2dcbb6ec6ba6b93252209fb`.
It was inspected statically, never executed; its signature origin was not
verified. See the [initial inspection](../artifacts/diagzone-research/initial-apk-inspection.json)
and [interface findings](../artifacts/diagzone-research/findings.json).

The base app exposes diagnostic data models and native interfaces. Its live-data
model includes names, values, units and optional help, status and reference-value
fields. DTC models retain descriptions, status, module and related data. Native
recording interfaces describe vehicle/ECU metadata and diagnostic observations.
Those interfaces suggest useful export/import boundaries, but they are not a
documented integration SDK or a recovered manufacturer definition database.

The inspected code loads separate manufacturer/native packages from `VEHICLES`
and a newer `LUDC` interface. Those activated packages were unavailable. **No
vehicle-specific proprietary PID definitions were recovered from the base APK.**
The open catalog described below comes from separately attributed sources.
The inspected scanner envelope uses a binary `55AA` protocol; an ELM ASCII
adapter cannot be substituted into that interface directly.

The [2026-12-08 capability/export review](../docs/reader-capabilities.md)
separately pins the current Android offering and Apple reader identities.
The official DiagZone portal explicitly excludes iOS; related Apple search
results do not establish equivalent software or coverage. Activated packages
and owner exports remain conditional unavailable evidence, not preparation gates.

Earlier `artifacts/diagzone-research` scripts/counts are research prototypes.
The maintained implementation is `diagnostics/`, with its current generated
indexes under `artifacts/obd-catalog/`.

## Reusable knowledge and actual readiness

[sources.json](sources.json) registers each source's scope, information types,
method, reuse terms and limitations. Imported data, reference-only sources,
subscription sources and unresolved-license leads remain distinct. There are
71 registered source families; this count includes protocol references and
excluded leads, rather than implying 71 imported metric databases.

Current generated evidence contains:

| Evidence | Count | What it establishes |
| --- | ---: | --- |
| OBDb source definition records | 62,293 | Requests, formulas, units, addressing and source filters |
| Upstream response cases that replayed successfully | 283,891 | Agreement with those supplied examples |
| Metric/year/request candidates | 132,749 | Source examples for recorded model years/configurations |
| Separate reference records | 86,126 | CAN, legacy protocols, ECU software/layouts/fingerprints, GM OS/property references, Ford monitors/system facts and app module routes, CAN monitor units/labels, historical Subaru packages and Toyota calibration configurations, Toyota hybrid layouts/captures, fault descriptions, EPA configurations, generation claims/reviews and Toyota source vehicle/VIN inventories |
| Generation source claims | 596 from 125 files | Attributed dates/prose, including historical generations; US model-year and ECU applicability remain unverified |
| Source-present target nameplates | 120/126 | Nonempty licensed snapshots |
| Prepared imported read candidates | 131,743/132,749 (99.2%) | Pass the source-data preparation policy; actual acquisition/vehicle evidence remains separate |
| EPA-listed target model-years with prepared data | 1,156/2,279 (50.7%) | At least one definition; 1,061/2,279 (46.6%) have an enhanced definition |
| Audited model-wide catalog-ready targets | Not established | Broad applicability audit remains incomplete; the readiness numerator/fraction are explicitly unknown |
| Vehicles/dongles tested here | 0 | Separate live evidence, not a data-preparation prerequisite |

These counts overlap in meaning and must not be added into a coverage score.
The user retired the 80% target in favor of the 48 named US coverage cards.
Complete installed-engine/ECU binding remains unestablished for all 48. Missing source
year filters do not mean all years or engines. A passing example cannot establish
all trims or ECU software. Source encoding ranges are not healthy operating
limits.

Physical validation is deferred to live connections and user problem reports,
as requested. It does not block catalog preparation. The remaining complete
coverage gap is the documented metric/module/year/ECU scope, not a requirement
to test cars before preparing definitions. Prepared-data percentages describe
the imported OBDb inventory and do not include supplemental SSM/VPW references.

Older vehicles are the largest gap. Among 511 EPA-listed priority-nameplate
years in 2000–2007, 49 have replay candidates. This is a source-year evidence
measure, not an engine-level compatibility percentage. The EPA table is not an
exhaustive production census.

Additional older-car knowledge includes exact-ID Subaru SSM profiles, GM VPW
PID layouts/conversions and historical Chrysler CCD/SCI references. These are
kept separate from OBDb model-year candidates. The Chrysler import includes
122 message references, 233 module-specific one-byte fault descriptions and
24 reviewed CCD measurement scales. Its V1.44 manual claims 1983–2004 coverage
where those buses are fitted; this does not identify compatible individual cars.

## When a generic adapter can work

| Task | Relevant requirements |
| --- | --- |
| Standard engine/emissions OBD | A working adapter with the vehicle's protocol/transceivers; inspect actual supported-PID replies |
| Enhanced classic-CAN reads | Correct ECU addresses, PID/DID definitions, response decoder and any session/timing requirements; many reads can use ELM header/filter/flow-control commands |
| Toyota/BMW extended address examples | Explicit extra address bytes and flow control; implemented in the offline decoder and bounded TCP reader, tested with simulated streams |
| Older GM VPW controller properties | Protocol-2 VPW transceiver plus physical headers, receive/IFR configuration and correct CRC; bounded TCP reader and capture decoder are simulator-tested, with no physical validation |
| Older Subaru SSM2 K-line | Raw 4800-baud SSM framing and a suitable interface; generic ELM compatibility remains unestablished here |
| Chrysler CCD/SCI | Suitable legacy-bus interface; standard OBD/J1850 support does not establish CCD/SCI capability |
| CAN FD or DoIP | Matching physical controller/transceiver or Ethernet transport; classic ELM support is insufficient evidence |
| Coding, active tests or firmware updates | Exact ECU/software procedures, write-capable interface and recovery/validation; current integration implements none of these writes |

The [ELM327 manufacturer datasheet](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327DS.pdf)
documents custom headers, extended bytes and flow control. These capabilities
explain why enhanced metrics are not automatically tied to DiagZone hardware.
They do not establish feature completeness in the unknown dongle the user will
bring later. Its hardware, firmware, connection type and real responses still
need examination.

## What the AI/helper can use now

The offline MCP server exposes 40 default tools, plus five owner-scoped capture/decoding
tools enabled by an explicit server option, for catalog/reference lookup, ECU identity evidence, vehicle context, year
evidence, read candidates, supplied-payload decoding and analysis. Bob's native
`diagnostics.query` exposes read-only catalog lookup through its existing tool
executor when `BOB_DIAGNOSTICS_ROOT` is configured. It is implemented and fixture
tested; it has not been enabled on a running backend. Android adapter pairing
and live acquisition remain unimplemented.

Vehicle context now joins source generation dates, US engine/transmission/fuel
configurations and replay counts for inspection, preserving their missing
configuration-to-metric binding. The audit contains 3,402 priority nameplate/year
slots. Of 2,279 EPA-listed nameplate-years, 39 lack a generation date candidate
and 174 have multiple date candidates. These are source gaps/ambiguities, not
proof of absent vehicles or incompatible engines. OBDb's open eighth-generation
Camry claim conflicts with Toyota's US 2025 ninth-generation release; the exact
year/hash-bound review is returned to the AI. Ford's 2004 VIN guide establishes
parallel F150 and Heritage series, retaining the need for variant identification.
Both primary sources are registered with selected factual extracts and reuse
limits. Bob's native `context` query reads the materialized context index.
Validation of that context/identity stage: 75 Python tests, three focused Rust tests,
the authenticated backend pipeline test, 22 stdio tools, all 3,402 context rows checked, and four dynamic
versus materialized context comparisons. No physical vehicle test was added.

The opendbc import now contains 5,544 exact ECU firmware responses, 249 platform
references and 12 symbolic query references. Firmware rows cover 230 platforms
in 11 source brand namespaces; GM's inspected firmware table is empty. These
are response identifiers, not flash images. An independent literal-decoder
cross-check covered every imported firmware row. A source-derived test confirmed
that one Toyota/Lexus radar response matches 14 platforms; the matcher preserves
that ambiguity and ECU/address/subaddress separation. Firmware matches remain
separate from OBDb metric compatibility. Explicit model/year document references
appear in 367 priority nameplate/year context slots, with market and variant
scope unresolved. No actual vehicle identity was verified.

Older-GM identity evidence now adds 2,706 explicit OS cases and four VPW
property references from the pinned GPL application source. Of those cases,
212 retain unresolved control flow and 154 explicitly select `Undefined`.
The supplied-response decoder checks header, block and 24/32-bit length,
separates hardware/calibration values from OS IDs, and gates the source's `3C0B`
fallback on a primary `3C0A=FFFFFFFF` reply. Exact OS filters connect source
12593358 to eight logger references and 12587603 to 22. A service-number conflict
for the latter remains visible. All 2,706 case IDs were checked against source
lines; nested case labels were excluded. Those source-mapping tests use synthetic
responses and do not establish physical hardware or vehicle-engine fitment.
Restricted kernels remain excluded.
The project's supported-vehicles webpage says much of its content was copied
from Google's AI; it is retained as a lead, not imported as verified fitment.

The next acquisition stage adds an explicit TCP ELM reader for four VPW `3C`
properties. It requires detected protocol 2, configures `6C10F0` and destination
filter `F0`, uses automatic header-based IFR, and validates reply CRC/header/
property/length. The ELM manufacturer's datasheet documents headers and checksum
display; AUTOSAR's registered CRC reference supplies parameters and seven test
codewords. A normal OBD read after a property request restores adapter defaults,
framing and the detected VPW protocol. TCP CLI tests verify that `3C0B` requires
both explicit opt-in and primary `3C0A=FFFFFFFF`; negative or missing replies do
not trigger it. The offline AI tool `diagnostic_decode_gm_elm` accepts CRC-bearing
captures without a connection. Simulator evidence does not establish real
dongle capability, physical acquisition, metric compatibility or flash readiness.
Validation of that VPW stage passed 84 Python tests, three focused Rust tests and one
authenticated backend pipeline test. Stdio verification confirmed 23 offline
tools, a CRC-bearing reply through exact-OS lookup, CRC rejection and duplicate
reply ambiguity. All 3,402 rebuilt context rows retain current input hashes;
four dynamic/materialized comparisons agree. Physical and flash tests remain
zero. Local evidence is in
[gm-vpw-acquisition-verification.json](../artifacts/obd-catalog/gm-vpw-acquisition-verification.json).

Ford's manufacturer operation summaries add 33 selected MY 2000/MY 2004
gasoline monitor references and three MY 2004 Focus/Ranger 2.3L system facts.
Sixteen numeric conversions are implemented through `diagnostic_ford_monitor_values`.
The source's signed old EGR test and offset-binary replacement remain distinct;
the engine/calibration still has to identify the applicable test. CAN MID/TID
references do not inherit J1850 TID/CID scales. Ambiguous percent scaling and
a table/footnote TID mismatch remain blocked. Exact-year engine/system facts
appear in two model-year context slots, preserving PZEV and example-only limits.
These are monitor references, not additional model-wide ready targets.

The new Ford source is registered with scope and reuse limits. Review used
publisher PDF text returned through web retrieval; direct PDF download returned
403, so the evidence hash binds extracted text, not PDF bytes. The MY 2000
document's later header date and the MY 2004 truncated header year are retained.
No monitor wire parser, completion inference, pass/fail or live read is supplied.
Validation of that Ford stage passed 90 Python tests and the four focused backend checks;
its proof is
[ford-monitor-verification.json](../artifacts/obd-catalog/ford-monitor-verification.json).

CAN Mode 06 now adds 92 unit/scaling references, 87 source monitor labels and
10 source test labels. The new Scapy source is pinned and registered; python-OBD's
unit table is extracted without executing its code and cross-checked against
Scapy coefficients. Ninety numeric rules are enabled. A ratio precision conflict
remains blocked; Boolean values beyond the agreed 0/1 encodings remain raw.
Source labels do not establish the current SAE revision or actual engine meaning.
AUTOSAR DCM confirms the eight availability MIDs and separate request layouts;
PEAK's API manual is registered as an independent result-field reference.

`diagnostic_decode_can_monitor` accepts a complete `46` application response or
ELM text, retaining each ECU and duplicate MID/TID result. Availability bitmaps,
negative replies, unknown units, inverted limits and incomplete streams are
handled explicitly. Partial records fail; no bytes are silently discarded.
Reported numeric limits are compared without inferring test completion, vehicle
health or repair success. The bounded TCP ELM reader accepts single-MID `06xx`
requests on CAN and rejects legacy protocols before sending them.

Validation of that CAN monitor stage passed 103 Python tests and the four focused backend checks.
An independent source-row check covers all 91 numeric table entries, including
450 boundary conversions for the 90 enabled rules and five preserved conflict
cases. The AI roundtrip exposes 25 offline tools. All 3,402 context rows retain
current input hashes, with five dynamic/materialized comparisons agreeing.
Physical and flash tests remained zero. Stage proof:
[can-monitor-verification.json](../artifacts/obd-catalog/can-monitor-verification.json).

The fixture applicability audit now checks all 75,046 retained files and their
hashes: 305,727 cases across 125 manifests. Their metadata contains model years,
support reports, command IDs, responses and expected values. No extra engine,
ECU, VIN or session fields and no Mode 09 files occur in this snapshot. This
does not exclude proprietary identity commands or future source metadata.
Different cases in a year folder cannot be assigned to one vehicle without
additional evidence. The reproducible `fixtures metadata-audit` command records
this gap in `fixture-metadata-audit.json`.

The older-GM path now supports explicit single-PID TCP reads after OS acquisition.
It requires one literal P01/P59 source controller mapping, agreement with the
parameter's source OS filter, a chosen conversion and unchanged reviewed source
XML/protocol hashes. Unknown or unusable OS responses prevent the metric request.
The optional source `3C0B` fallback remains explicit and requires primary
`3C0A=FFFFFFFF`. CRC, reply header, PID echo and length are checked before
conversion; negative, duplicate and missing replies remain visible. A source
reciprocal formula is undefined at raw zero; the valid frame/raw number is
retained with an issue instead of losing the observation. A new offline MCP
capture decoder exposes this evidence to AI clients, bringing the tool count to
26. TCP acquisition is a Python/CLI feature; it is not deployed phone acquisition.

Validation of that GM PID stage passed 112 Python tests, three focused Rust checks and the
authenticated backend pipeline test. All 195 source PID definitions and 200
usable conversion choices pass source preflight. The CRC capture wrapper was
checked at 1,000 raw boundary points; this checks framing/raw extraction and
agreement with the existing arithmetic codec, not an independent arithmetic
oracle. Six actual CLI processes passed against a TCP simulator, covering RPM,
temperature, explicit fallback, unavailable identity and unknown OS. All 3,402
materialized contexts retain current input hashes, with five dynamic/materialized
comparisons agreeing. Physical/flash tests and newly ready targets remain zero.
Proof: [gm-pid-verification.json](../artifacts/obd-catalog/gm-pid-verification.json).

The historical Subaru reprogramming chart adds 346 configuration/package
references from its 31-page April 2016 version, archived by NHTSA. It spans
2003–2016 and eight module labels: ECM, TCM, BIU, CAMERA, DMCM, EPB, DCM and VDC.
The importer uses the PDF's actual vector grid to associate text with cells,
retaining year, engine, aspiration, transmission, specification, package and
connector fields. It compiles only factual fields and historical DTC/campaign
identifiers; problem-history prose is excluded. The PDF remains a linked
manufacturer research source, without a blanket document/firmware reuse grant.

`diagnostic_calibration_candidates` exposes exact configuration filters. For
example, the source lists `UD-S222C` for a 2004 Forester 2.5L Turbo/MT/FED ECM.
This historical package is not an installed SSM ROM ID or OBD calibration ID,
and the query establishes neither present update eligibility nor metric support.
Multiple revisions stay separate; the tool does not select the newest one.
Two explicit CANADA-only rows are excluded by default, five older Impreza rows
retain `E/G-2` connector requirements, and one camera package remains blank.
Six campaign-only rows have no model year. `None` in the extra-connector column
does not mean a generic ELM can perform programming or that no interface is needed.

Matching rows are available in Bob's vehicle context for 59 priority
nameplate/year slots. Other source models remain separate reference scopes;
WRX and XV Hybrid are not silently transferred into Impreza or Crosstrek.
This adds useful configuration/software references, with no newly ready
model-wide targets and no physical/programming test.

Validation of the Subaru stage passed 118 Python tests and the four focused backend
checks. Independent layout and raw-content text exports agree with all 346
rows; the raw export also confirms exact year fields and DTC/campaign identifiers.
At that stage, all 3,402 materialized contexts retained the input hashes, with eight
dynamic/materialized comparisons agreeing. The 27-tool stdio session verifies
configuration filtering, context and historical-DTC reference lookup. Proof:
[subaru-calibration-verification.json](../artifacts/obd-catalog/subaru-calibration-verification.json).

The subsequent Toyota stage registers
[T-SB-0247-12 Rev1](https://static.nhtsa.gov/odi/tsbs/2013/MC-10131979-9999.pdf),
a USA 2GR-FE ECM/PCM bulletin covering selected 2013 Avalon/Sienna and
2012–2013 Camry/Venza configurations. Eight factual transitions contain 17
distinct previous/new calibration IDs. Page 3's merged cells were visually
reviewed, then the ID columns and drivetrain rows were checked against a
separate bounding-box text export. PDF/review hashes and page/row locators are
retained. Copyrighted prose, PDF and firmware are not bundled in tracked code.

`diagnostic_match_toyota_calibration` compares supplied IDs exactly, preserving
unknowns, duplicates and previous/new-in-that-revision roles. It evaluates the
historical DTC rule only when supplied: P219A/P219B are the target codes and
other DTCs disqualify this bulletin. A match does not establish ECU identity,
current update eligibility, metric compatibility or a repair. The bulletin's
Techstream/approved-J2534 requirement supplies no generic-ELM flash support.

`diagnostic_decode_can_calibration` adds an independent CAN Mode 09 CALID/CVN
codec from pinned Scapy count/fixed-width declarations, without running Scapy.
It checks count and lengths, keeps raw bytes and separate ECUs, and excludes
only trailing NUL bytes from CALID display. CVNs remain opaque; no software
authenticity verdict or pairing across replies is inferred. Legacy sequencing
and physical hardware validation remain incomplete.

Toyota-stage verification passed **130 Python tests, three focused Rust tests and
one authenticated pipeline test**. It checks all 512 count/PID boundary
combinations, five full CLI/TCP simulator cases, and five calls in the 29-tool
offline MCP session. All 3,402 contexts retain current input hashes; 12
dynamic/materialized comparisons agree. Four Toyota year contexts bring
combined manufacturer-calibration enrichment to 63. This adds no model-wide
catalog-ready target. Proof:
[toyota-calibration-verification.json](../artifacts/obd-catalog/toyota-calibration-verification.json).

The older Toyota gap remains. The registered primary NHTSA-hosted investigation attachment
[INRD-PE09054-39623P](https://static.nhtsa.gov/odi/inv/2009/INRD-PE09054-39623P.pdf)
contains manufacturer ECM bulletins for 2005–2007 Corolla/Matrix 1ZZ-FE.
Review of EG042-07 on PDF pages 9–11 confirms hardware part-number patterns
and supersession of earlier enclosed bulletins. Its production boundaries have
obscured VIN suffixes, and its part-number wildcards are not exact installed
calibration IDs. The 19-page PDF is hash-pinned as a reference, with no metric,
wildcard expansion, update-eligibility rule or hardware matcher imported.
T-SB-0015-08 for 2006–2008 RAV4 currently remains a mirrored
document lead awaiting primary-host review; its IDs are not imported here.

The subsequent capture stage adds immutable, bounded observation bundles and
an owner-filtered summary index. Supplied vehicle/engine labels, raw ATH1 text,
request, protocol, timestamp and separate ECU replies remain linked by one
content hash. Re-import is idempotent, index-write failure leaves recoverable
raw evidence, corruption is detected by offline lookup, and clock reversals
are retained without rewriting event order. Simulator and unverified-reader
origins do not become physical validation. CAN CALID/CVN observations are
decoded per response; standard measurement bytes remain available for later
source-specific interpretation without an invented engine/metric binding.

The ELM CLI can retain a selected read and, by explicit option, acquire CAN
calibration IDs and CVNs before that measurement in one bundle. The optional
MCP tools inspect one configured owner only. Bob's native `observations` query
binds the authenticated owner internally, keeping local/other-owner captures
out of the result. Bounded previews expose source payloads/calibration values
with explicit truncation flags; MCP detail pages preserve access to every
reply and incomplete stream. Native lookup reads compiled summaries without
rechecking raw hashes; offline inspection checks the immutable evidence. Android Bluetooth/USB and an
app import UI/API remain incomplete; this code is not deployed.

Capture-retention validation passed 142 Python tests, four focused diagnostic Rust
tests, two authenticated pipeline tests and one native tool-registry test. Six CLI/TCP cases cover CAN,
incomplete replies, legacy retention, grouped calibration/measurement capture,
duplicate-request avoidance and rejection of grouped legacy acquisition.
The pipeline imports with the real Python importer and verifies AI/app owner
isolation, including rejected owner overrides. No physical or flash test has
been performed, and catalog-ready targets remain 0/126. Proof:
[capture-retention-verification.json](../artifacts/obd-catalog/capture-retention-verification.json).

The next stage links one explicitly selected retained ECU reply to one pinned
OBDb dataset/pointer/hash. Source JSON/license bytes and the cached formula
must agree with the original source location. Request echo, supported address
layout and simple source-year constraints were checked at that stage.
Complex source conditions then remained unreviewed; the later year-filter
stage resolves their grammar. Missing session evidence and unretained outgoing
extensions remain blocked. Standard Service 01 arithmetic is separated from the source template's
CAN addresses, enabling selected legacy bytes without inventing ECU fitment.
Debug flags, source-null/encoding-range statuses, duplicate replies and origin
remain visible. A decoded candidate does not bind an engine/ECU to the metric.

Operators can save attributed derivations as immutable records; owner-scoped
MCP lookup rechecks derived/raw/source evidence and index agreement. Read-only
MCP decoding computes without saving. Bob's native `measurements` operation
uses the authenticated owner and returns saved numeric or blocked results.
Its compiled-data lookup does not recheck evidence files; stored integrity
fields describe derivation-time checks. Decoder/binding hashes preserve the
version used without silently applying a newer decoder to historical values.

The added [OpenXC VI firmware reference](https://github.com/openxc/vi-firmware)
is pinned at `006ab45007918a98d1b2462b745bbf1d12e222e2`. Its Ford-authored,
BSD-licensed generic configuration/diagnostic examples explain passive CAN
translation and recurring request/response acquisition on an interface MCU.
They supply no verified US model/year/engine coverage, and add no vehicle
metric records here. Programming the interface MCU is distinct from programming
a vehicle ECU. No firmware, custom handlers, raw-write examples or compiler
have been executed.

The source-binding stage passed 152 Python tests, five diagnostic Rust tests, two
authenticated AI/app pipeline tests and one native tool-registry test. Simulated
owners receive their own 1,726/1,000 rpm results; owner overrides are rejected.
Wrong request/year/address/source hashes and cached-formula changes are covered.
All 62,293 cached definition rows were also compared with their original pinned
source locations, including license/hash checks; the refactored compiler preserves
all existing source records. This checks cache/source integrity, not independent
correctness of every formula. The per-dataset report is
[formula-integrity-audit.json](../artifacts/obd-catalog/formula-integrity-audit.json).
Physical and flash tests remain zero. The broad readiness count remains
unestablished. At that stage the builder retained a conservative zero, not an
evidence-driven positive-readiness audit. Source integrity and decoding gates are audited
separately and cannot substitute for engine/ECU applicability. Proof:
[capture-metric-verification.json](../artifacts/obd-catalog/capture-metric-verification.json).


The following standard-capability stage adds two vendor sources (OBD Auto Doctor
and OBDLink), four separately indexed app/hardware fact reviews, and per-ECU
standard capability/readiness handling. OBD Auto Doctor supplies feature and
transport research, not its proprietary DTC database. OBDLink distinguishes
software coverage from network reachability: its LX cannot reach Ford MS-CAN
PIDs even with a Ford add-on. Its currently linked enhanced-coverage PDF is
revision 2021-10-21 and includes mixed markets; no table is promoted to a US
engine/ECU fitment database. Vendor pages/PDFs remain local research evidence;
indexed facts are independently summarized and attributed.

`diagnostics.standard_obd` decodes Service 01 bitmaps and PID 01, with separate
ECU replies, explicit missing/duplicate/incomplete/negative evidence and
spark/compression monitor layouts. Unavailable monitors have null completion;
unnamed/reserved positions stay visible. The retained-profile audit separates
declared routes and stops rather than selecting ambiguous bitmap observations.
The explicit TCP reader follows advertised continuation bits (at most eight
ranges), reads PID 01 only if advertised and retains those observations with
optional CAN calibration reads and a selected measurement. Saved summaries expose
readiness through the existing authenticated AI/app observations query. At that stage, default
MCP inventory was 30 tools, or 35 with owner-scoped capture tools.

The pinned Scapy PID 01 layout disagrees with python-OBD in ignition-bit treatment
and noncontinuous monitor ordering; it is not used for readiness. The decoder
uses attributed python-OBD status/label facts, while Scapy's PID 00 bitmap order
is a separate comparison reference. PID 41 and OBDonUDS remain outside the
reviewed scope. This is capability evidence from supplied responses, not positive
model-wide readiness, authenticated ECU identity, an inspection-pass decision or
a health/recent-clear verdict. No physical or flash test was performed.

The standard-capability stage passes 171 Python tests and eight focused backend
checks (five diagnostic, two authenticated pipeline and one native registry).
Eight actual CLI/TCP simulator scenarios cover CAN/legacy acquisition, combined
calibration/profile/measurement ordering, selected-request reuse, negative,
malformed, absent and incomplete replies, and all eight support ranges.
All 3,402 rebuilt contexts retain current input hashes and false readiness.
Proof: [standard-profile-verification.json](../artifacts/obd-catalog/standard-profile-verification.json).


The Nissan applicability stage adds six source families, including two excluded
or unresolved-license leads. Nissan DataScan's literal US 2000 Altima entry
requires Consult I through an OBDII-shaped plug; its exact entry does not name
an engine. Two additional literal engine-qualified examples (2002 Sentra SE-R
QR25DE and 2004 Altima QR25DE) have unspecified market in the vendor list.
Windows raw K-line adapter requirements and Android ELM support are distinct.
Only those explicit years are indexed; no generation/year or generic-clone
coverage is inferred. Five app reviews are added, three visible in exact-year
vehicle context.

Nissan's original NTB06-051 dated 2006-08-18 supplies ten US 2003 Altima/Sentra
QR25DE configurations with 54 distinct CONSULT-II reported ECM part numbers.
Every identifier and merged row scope on Chart A (PDF page 6) was visually
reviewed. These records are `manufacturer_reported_ecm_part_reference`, not
metric definitions, hardware identities, OBD CALIDs or updated firmware targets.
An exact matcher preserves duplicates, unknown strings, qualifier conflicts and
unspecified ASCD/immobilizer fields. It does not treat unknown IDs as already
updated. The 2007-05-31 manufacturer update corrects the original paid-DTC-repair
prerequisite and remains linked to every record. Two manufacturer exact-2004
engine/campaign scope reviews are retained separately; the 2003 ECM table is
not extrapolated to 2004. Current Service Comm/VIN status and update eligibility
remain unestablished.

Nisprog and its pinned Nissutils dependency are retained as selected GPL source
architecture/metadata references, with zero vehicle metric imports. Synthetic
CSV test rows are not a production ECU database. NissECU's custom noncommercial
license excludes it from this implementation; the Ford EDP note source has no
located reuse license and centers on a 1995 example. No third-party scanner,
security routine, kernel or programming operation was executed.

The Nissan stage verification passed 182 Python tests and nine focused backend checks
(five diagnostic, three authenticated AI/app pipeline and one native registry).
The new pipeline uses the real configuration importer/context builder with
generated evidence files and confirms that AI/app results preserve the later
policy, null equipment flags and false update/metric/programming verdicts.
The actual source audit rechecks both primary PDF hashes, all 54 exact numbers,
source-registry/license statuses and rebuilt context input hashes. There are now
65 contexts with manufacturer calibration/ECM references, three with literal app
vehicle claims, and four primary vehicle reviews. Broad readiness is still
unestablished; no physical/flash validation or new OEM metric binding is claimed.
Proof: [nissan-ecm-verification.json](../artifacts/obd-catalog/nissan-ecm-verification.json).

Implemented analyses include simultaneous battery cell/module spread, recorded
energy integration, DTC-list comparison, supplied Subaru/GM/Chrysler decoding
and optional NHTSA lookups. None infers battery SOH or repair success from these
inputs alone. Firmware inspection includes generic file identity, Subaru ROM
identification and selected Simos binary layouts/checksums. The Simos inspector
checks primary/secondary block CRCs and ECM3 monitoring sums where address
information is established. It imports 435 separate software/part references
with unknown market/year fitment. These checks use generated nonflashable
fixtures; no factory image, physical ECU or programming operation was tested.

[features.json](features.json) records further uses: used-car inspections,
maintenance history, charging diagnostics, configuration backups, service
routines and family-specific ECU programming. Each retains its actual
implementation status and prerequisites.

## Candidate-evidence audit stage

The next stage registers SubieScope and a primary Subaru US chronology source,
bringing the registry to 50 families and references to 65,537. Three app reviews
cover interface selection, external-data rights and offline logging/ROM-analysis
ideas. External logger/ECU definitions and generated car metadata with unclear
terms were excluded; no vehicle metric rows were added from the app.

The source-pinned readiness audit checks all 132,749 OBDb read-plan candidates
and materializes 3,402 priority nameplate/year slots, including 1,266 with
candidates. It checks current formula/license bytes and qualified requests,
then reports distinct decoder, year, support, response-route and acquisition
gates. Results include 3,070 year filters requiring review, 119 candidates with
negative support reports, and 6,024 acquisition gaps. Groups overlap. All 3,070
year-filter cases use unapproved filter semantics; they are not established
outside-year incompatibilities. The audit retains compiled replay counts and
does not independently replay their fixtures again.

The prior coverage builder's hardcoded zero has been removed. Unestablished
nameplate readiness is now `null` with a status, while passed source gates are
counted explicitly. This remains a partial audit: the current plan schema has
no reviewed engine/ECU-to-metric bindings or actual vehicle bus/adapter proof.
Reference-only SSM/VPW families remain outside this candidate denominator; no
80% readiness claim or positive model-wide audit is established.

Subaru's primary US chronology identifies the 2002 WRX debut in calendar 2001.
The retained page shell alone lacks the historical text; the public milestones
JSON supplies the SRT USA entry supporting the model-year fact. Six bundled US
WRX ROM-ID profiles with MY01/MY01-02 labels now expose the year
conflict without rewriting source identifiers or inferring a replacement year.
Their metric frames remain exact-ID/capability candidates, not US 2001 fitment.

The new `diagnostic_readiness` MCP tool and native `diagnostics.query` readiness
operation expose the same compiled gaps to AI and the helper app. Source and
capture integrity are not rechecked by native lookup. That stage passed 190
Python tests and eleven focused backend checks (six diagnostics, four
authenticated pipelines, one native registry). No physical or flash test was
performed. Proof: [readiness-verification.json](../artifacts/obd-catalog/readiness-verification.json).

## Reviewed year-filter stage

Two registered primary sources resolve the prior 3,070 year-filter review cases:
OBDb/vscode-obdb's Apache-2.0 predicate/optimizer and OBDb/.schemas' CC-BY-SA-4.0
field definitions. Inverted bounds select both sides of a gap; explicit year
lists add years to the range. Equal bounds select one year. The source optimizer
can include uncertain years, so this does not turn source membership into
verified support or engine/ECU fitment.

An independent local interpreter is now shared by the candidate audit, read-plan
annotations and retained measurement derivations. All 3,070 previously unreviewed
candidates match their recorded years. The corpus has 25,219 explicit matching
year predicates and 107,530 unspecified source-year constraints. The 119 negative
support reports, 6,024 acquisition/evidence gaps and missing configuration
bindings remain. No new year slots or metric formulas were manufactured.

The bounded interpreter matched 49,100 cases against the actual pinned pure
upstream predicate, with zero mismatches. Corpus inputs span 164 snapshots and
17,265 filter/debug occurrences; tested shapes include additional boundary
cases. One out-of-domain Lexus RX field, `from:20232`, is kept as an attributed
validation issue, with no guessed correction. It is excluded from semantic
agreement and has no current read-plan candidate. Source metadata, command IDs
and immutable historical results are preserved.

At the year-filter stage the registry had 52 source families and 65,539 separate references; core
metric definitions remain 62,293. Existing AI/helper lookups expose the grammar
reference, validation issue, candidate assessments and versioned saved results.
The authenticated pipeline exercises a real production-built inverted/list
filter while preserving unknown vehicle fitment. A separate replay-only artifact
retains and decodes a pinned 2016 Chrysler 300 fixture, matching its expected
value without claiming a physical vehicle reading. Verification passes 203 Python
tests and eleven focused backend checks. Physical and flash tests remain zero,
and the 80% configuration readiness target remains unestablished. Proof:
[year-filter-verification.json](../artifacts/obd-catalog/year-filter-verification.json).

## Reader-profile extraction stage

[OBD2 Logger](https://github.com/NathanNam/obd2-logger/tree/f93d7a0afb1cfb8aff9681a7db33db46d55804a2)
adds one registered Apache-2.0 source family. Its two built-in empirical profiles
contain 69 metric definitions: eight for a source-tested 2020 Lexus RX450hL,
and 61 for a source-tested 2026 Kia Niro LX Hybrid rental. The Niro is useful
protocol research outside the fixed 126-nameplate priority inventory; it does
not change that coverage denominator. Market and exact ECU software identities
are unspecified. Wider declared year ranges are retained without extending the
author's single-vehicle tests to other vehicles.

The importer adds two profile references and 69 separate metric references,
bringing the reference index to 65,610; the 62,293 core OBDb definitions and
132,749 OBDb read-plan candidates are unchanged. Fifty entries support bounded
offline byte arithmetic on supplied application responses. Nineteen are blocked:
16 unidentified raw DID placeholders, Lexus pack voltage (conflicting source
notes), Kia pack current (explicit signed-current hypothesis), and Kia inverter
coolant temperature (inconsistent unavailable-value boundary). The original
source definitions and notes remain available for inspection. A Kia note mislabels
standard PID 015C as HV voltage; the pinned python-OBD command table instead
identifies engine oil temperature. This note is flagged and no 015C voltage
metric is imported. Display min/max
are not healthy limits; no source transport or formula code is executed.

`diagnostic_reader_profile_decode` checks the explicit reply ECU and positive
service/PID echo before interpreting arithmetic. It retains negative responses,
source review blocks, raw bytes and implementation hashes. The default MCP
inventory is now 33 tools, or 38 with owner-scoped capture tools enabled. Bob's
existing `diagnostics.query` reference lookup exposes all new fields; the 2020
Lexus RX context includes the author's tested-vehicle reference, with no
inferred attachment to 2021/2022 or other RX powertrains. The native helper
lookup does not execute this Python decoder or recheck source bytes at lookup.

Community Camry/Rogue profiles inspected in the same repository are scaffolds,
and the generic Toyota profile lacks an empirical validation entry. They were
not imported as additional ready metric coverage. The Kia profile reports an
extended UDS session requirement; this helper does not enter that session.
The source's referenced raw validation captures were not supplied. Current
validation is 212 Python tests and twelve focused backend checks. No physical
or flash test was added, and 80% actual configuration readiness remains
unestablished. See [reader-profile-verification.json](../artifacts/obd-catalog/reader-profile-verification.json).

## Current older-VAG KW1281 stage

[kw1281test](https://github.com/gmenounos/kw1281test/tree/ca284f0771e087ee6453637be4009a9e0336ed70)
is a new MIT-licensed source for modules speaking KW1281 over K-line. The
README names MKIV Golf/Jetta/Beetle/Passat cluster and comfort-module workflows.
These are protocol/module scope claims, without reviewed US model-year or
engine/ECU coverage. The source is registered with extraction, reuse and
hardware limits; no application, transport or write executor is integrated.

The importer retains 167 value-format switch arms: 156 numeric conversions and
11 categorical/bit/character/date/display formats. Each reply triple carries a
format selector plus bytes A/B. These are formats and units, not 167 named
sensors or ready vehicle metrics. The separate reference index adds these 167
formats, one interface reference and one partial module/group claim, reaching
65,779 records across 54 registered source families. Core OBDb definitions,
read-plan counts and the priority denominator are unchanged.

The partial claim comes from the source's named regression test and comment:
ESP part `1C0907379M`, group 5, format ID 83, brake pressure in bar. It supplies
no cell index, controller address, US vehicle year or engine. It is searchable
as `kw1281_group_signal_claim`, with `metric_cell_binding_established:false`;
the decoder does not label arbitrary format-83 cells from that claim.

`diagnostic_decode_kw1281` interprets a supplied separated ECU block, validating
length, terminator, optional counter and complete E7 triples. It retains unknown
formats, duplicate cells, nonnumeric displays, NAK/ACK and unparsed block titles.
The reply does not echo group/controller, so those inputs remain unverified
claims. Group zero uses another layout. Literal integer division and the
source's asymmetric type-32 threshold are preserved, not silently repaired.
Unknown sensor names and health remain null, even when a numeric unit is known.

The source needs timed 5-baud initialization and per-byte complement exchange
on a raw K-line interface, using KKL/legacy Ross-Tech VCP. Current helper ELM
ASCII acquisition does not implement that exchange; generic dongle support is
unestablished. This is a concrete protocol/interface difference, separate from
availability of manufacturer definitions. No new physical or flash test was
performed. AI/helper reference lookup preserves these limits; numerical decoding
is the Python/MCP/CLI function, not a native backend operation.

Validation passes 221 Python tests and thirteen focused backend checks. All
39,936 boundary combinations for the 156 numeric formats match a constrained
C++ harness built from the pinned arithmetic expressions. This numerical oracle
does not execute the C# scanner, compare its display formatting or establish
real-car validity. At the KW1281 stage the MCP inventory was 34 default tools or 39 with owner
capture tools. See [kw1281-verification.json](../artifacts/obd-catalog/kw1281-verification.json).
The requested 80% actual configuration readiness remains unestablished.

## Remaining work toward the requested outcome

1. Establish generation, engine and ECU/software applicability for the priority
   models, especially 2000–2007. Keep source claims and uncertain matches visible.
2. Resolve unsupported protocols/sessions, missing receive IDs and source
   decoding disagreements. More rows alone do not resolve these gaps.
3. Integrate and validate phone acquisition with the actual dongle and vehicles.
4. Inspect owner-provided activated DiagZone packages and exported sessions if
   later available; determine what data can be read and reused without claiming
   that UI interfaces already contain those packages.
5. Implement and validate identified service/programming families against exact
   ECU hardware, firmware/layouts and recovery procedures. A generic flash
   operation would not establish the requested functionality.


## Historical GM Class2 monitor caveats

GM's [J1850/Class2 rev3 Mode06 reference](https://gsi.ext.gm.com/gmspo/mode6/pdf/GM%20Class2%20mode%20%2406%20data%20final_dm.pdf)
adds nine reviewed caveats from pages 12–16, retained with the PDF hash in
[gm-class2-monitor-reviews.json](gm-class2-monitor-reviews.json). The new source
is registered with its scope, extraction method and copyright limits. Only
independently expressed facts are bundled; the PDF remains local evidence.
Publication date and current service applicability are unestablished.

These facts cover signed-encoding uncertainty, invalid values, possibly
interchanged limits, parallel-hybrid-truck limit direction, a conditional P0446
validity warning, and replacements for zero limits on selected 2005–2006
models/engines. They add nine `gm_class2_monitor_caveat` references and eight
priority nameplate/year context entries: Chevrolet Colorado, Trailblazer,
Malibu and **Cobalt SS**, for 2005 and 2006. Each entry retains its engine,
VIN-engine-code and variant conditions. Other source models remain searchable
in the caveats without expanding the fixed priority denominator. Manufacturer
clauses are scope claims, not independent proof that each combination existed.

`diagnostic_gm_class2_monitor` matches explicitly supplied qualifiers and can
compare already-extracted unsigned numeric fields to source thresholds. It
requires the `j1850_class2_table` namespace and literal TID/CID labels, retaining
CID bit 7. Missing engine, VIN-code, SS/Redline or equipment qualifiers block
scope-dependent interpretation. P0446 set-status and P0450 current-active
status are separate explicit booleans; omission stays unknown. Printed decimal
and raw hexadecimal threshold pairs are preserved without inferring scaling.
No old Mode06 wire parser, monitor completion, ECU binding or health verdict
is implemented by this matcher. Bob's native tool exposes the reference facts
and vehicle context; the numerical matcher runs through Python/MCP.

At the GM caveat stage the index had 65,796 references across 55 source families, with 35
default MCP tools or 40 when owner capture tools are enabled. Core metric and
read-plan counts remain unchanged. Validation passes 232 Python tests and
fourteen focused backend checks, including source-rule propagation through
AI and authenticated app requests. The local verification report is
[gm-class2-verification.json](../artifacts/obd-catalog/gm-class2-verification.json).
Physical tests and flash tests remain zero; the 80% readiness target remains
unestablished.


## Older Service06 wire observations and selected reads

The standards-body-authored [SAE J1979 APR2002](https://law.resource.org/pub/us/cfr/ibr/005/sae.j1979.2002.pdf)
adds four fact references from section 5.6 (PDF pages 24–26), with the title
verified on page 3. The 97-page scanned PDF is pinned by SHA-256; the mirror's
public availability is not treated as a license to redistribute the standard.
The registered extraction scope excludes CAN section 6 and all other services.

`diagnostics.legacy_mode06` and `diagnostic_decode_legacy_monitor` interpret one
seven-byte legacy reply. They retain TID, full combined TLT/CID byte, low-seven
component ID, reported minimum/maximum direction and two raw words. They
handle the optional FF-filler availability layout separately. Manufacturer
sensor names, table-ID mapping, signed/scaling exceptions, completion/freshness
and numerical fault comparisons remain unresolved. Source examples illustrate
different components, not a min/max pair from one actual vehicle.

The bounded TCP ELM client now accepts selected functional legacy Mode06 reads
on detected protocols 1–5. Existing `--save-capture` and optional
`--capture-standard-profile` work with those replies. Owner-scoped observation
summaries retain decoded raw fields and unchecked checksum state for AI/app
lookup. Full raw hashes, duplicates, negative/unmatched/malformed replies and
ECU headers remain available. This does not create a live Android transport or
establish the unknown physical dongle's transceiver/firmware capabilities.

At that stage, the reference index contained 65,800 records across 56 registered source
families; core OBDb definitions and read-plan counts remain unchanged. The MCP
inventory was 36 default tools or 41 with owner capture tools enabled. Validation
passed 247 Python tests and fifteen focused backend checks, including an
actual loopback TCP CLI handshake/read/retention path and authenticated AI/app
observation/reference lookup. All 256 combined-byte encodings and 256 one-hot
availability positions are exercised, plus raw-word sign boundaries and
separate ECU/error cases. These are software/source checks, with zero physical
vehicle or flash tests. See
[legacy-mode06-verification.json](../artifacts/obd-catalog/legacy-mode06-verification.json).
The requested 80% readiness target remains unestablished.


## GM engine/transmission diagnostic document library

The official [GM library](https://gsi.ext.gm.com/gmspo/mode6/index.html) supplies
45 year/category indexes from 2000–2025. The new source registry entry describes
its scope, extraction, reuse and gaps. SHA-pinned local evidence includes all
45 indexes and 256 unique linked PDFs from 2000–2007. Structured output adds
1,128 literal link/application references, 256 document references, 18,401
unique document/DTC page locators, two reviewed criteria and two unresolved
source issues. A lexical mention may be a fault row, enabling dependency or
another reference; it is not an extracted diagnostic rule or verified fitment.
The 2008–2025 bodies have not been imported, and 2026 is not inferred.

The [2006 engine document](https://gsi.ext.gm.com/gmspo/mode6/pdf/2006/2006file6.pdf)
was visually reviewed on pages 1, 2, 3 and 5. Page 3 provides explicit MAF
frequency criteria and enable/window requirements for selected RPOs. The two
rules preserve the LM7 nonhybrid and LQ4 non-CNG scope exclusions. Offline MCP
lookup and supplied-sample comparison retain missing conditions as unknown;
standard MAF g/s cannot substitute for Hz. Printed impossible voltage bounds
and conflicting ECT/IAT labels are indexed as unexecutable source issues.

At that stage, the index had 85,589 separate references across 57 registered source
families, with 38 default MCP tools or 43 including owner capture tools. Core
OBDb definitions and read-plan counts remain unchanged. Validation passes 255 Python tests and 16 focused backend checks, including
new authenticated AI/app criteria and source-issue lookup. Evidence is recorded in
[gm-parameter-verification.json](../artifacts/obd-catalog/gm-parameter-verification.json).
The added diagnostic knowledge is available to AI/helper reference lookup; it
does not establish engine/ECU metric bindings, real-car readiness or the 80%
target. Physical vehicle and flash test counts remain zero.


## GM GMLAN exceptions and retained CAN monitor observations

GM's primary [GMLAN Mode06 table and footnotes](https://gsi.ext.gm.com/gmspo/mode6/pdf/GM%20CAN%20mode%20%2406%20data%20final_dm.pdf)
adds a registered source with twelve reviewed caveats, nine scope notes, one
unresolved identifier conflict and seven priority vehicle/year references.
Thirteen retained page images were visually reviewed against the pinned PDF.
The source's rev4 tables/rev3 footers and unverified configuration labels remain
explicit. No broad vehicle support or J1979-2 executor is inferred.

The offline MCP matcher interprets exact source qualifiers and UAS IDs before
separately calculating candidate corrections: selected 2005 misfire test counts,
2005 signed-time values, 2006 signed pressure values with clamping and 2007
cylinder assignments. Equality-can-fail warnings and invalid/unavailable test
facts remain distinct. Footnote 5's 6C/C6 conflict is preserved without repair.
Literal hybrid/era scope notes remain references, not automatic modern fitment.

Selected CAN monitor reads and capture ingestion now retain raw per-ECU monitor
records for owner-scoped AI/helper lookup. Conversion and comparisons stay off
during capture, with unknown freshness/completion/health. Existing unit-table
conversion remains an explicitly selected offline tool. Software validation
passes 271 Python tests and 17 focused backend checks, including authenticated
owner-isolated AI/app observation and caveat lookup. The full CLI read/save path
is checked against a loopback TCP simulator; no physical bus is emulated.
See [gm-can-verification.json](../artifacts/obd-catalog/gm-can-verification.json).

Current totals are 58 registered source families, 85,618 separate references
and 39 default MCP tools (44 with owner capture tools). Core definitions and
read-plan counts remain unchanged; 80% catalog readiness remains unestablished.

## Data preparation with deferred live validation

Per the user's instruction, physical validation is deferred to live connections
and reported problems. It is not a prerequisite for source-data readiness.
`catalog-readiness-policy.json` defines the separate preparation gates and keeps
runtime acquisition, installed-ECU binding and hardware evidence visible.
Both MCP and authenticated native AI/helper queries expose prepared counts
and the explicit deferred-validation policy.

The audit now evaluates debug year filters with the previously reviewed OBDb
predicates instead of withholding every year on a command carrying `dbgfilter`.
Explicit debug flags and ambiguous/malformed filters still require review.
131,743/132,749 candidates pass preparation (99.2%); 1,006 do not. This is a
percentage of imported candidates, not a coverage percentage. At least one
prepared definition exists for 1,156/2,279 EPA-listed target nameplate/years
(50.7%); enhanced definitions exist for 1,061 (46.6%). Among 2000–2007 entries,
49/511 (9.6%) have prepared definitions. The complete 80% target remains
unmeasured because the metric/module/configuration scope audit is incomplete.

[BETSY](https://github.com/alrighdee/BETSY/tree/8175c6807a05cb45b03eee94f7237fe504925ece)
is registered as source family 59. Static inspection retained 83 MIT-licensed
project/protocol/decoder/test/public-capture files. Its documented 14-block
Prius battery layout and stock-US-2009 source claim are promising for older
coverage. Wider year/layout claims and Gen3 capture labels remain qualified;
Gen3-labeled device captures conflict with the project's untested-Gen3 prose.
This source is pending metric ingestion and contributes no prepared-candidate
or reference count in this stage. Its display thresholds are not adopted as
healthy ranges.

Verification passes 275 Python tests, 11 focused backend checks and five
offline MCP stdio queries. All 3,402 materialized audit slots and pinned input
hashes agree with the report. No deployment or Android acquisition work is
included. Proof: [data-readiness-verification.json](../artifacts/obd-catalog/data-readiness-verification.json).
Physical vehicle and flash test counts remain zero.

## BETSY Toyota hybrid ingestion and supplied-capture interpretation

The previously pending BETSY source is now ingested as 77 additional references:
38 measurement/count definitions, five compact INF fields, 30 capture-file
locators, one 2009 source-tested-vehicle profile, one wider 2004–2009 scope
claim and two source issues. There are now 85,695 reference records and 59
registered source families; the 62,293 core OBDb definitions and 132,749
read-plan candidates are unchanged.

The MIT-attributed decoder handles the documented NHW20 14-block battery
layout through exact CE/D0/CF and combined reads. It preserves offset-binary
current/voltage, integer temperature conversion, source delta-SOC scale, raw
words, derived voltage sum/spread and unknown health. Compact INF pages retain
their unsigned value without assigning a DTC owner or inferred meaning.
The source's Gen3 provenance conflict and 54 short declared responses in one
device-labeled file remain searchable issues. No missing bytes are repaired.

An explicit profile selection enables standalone TCP acquisition/capture
annotation. Authenticated AI/helper observations expose all 38 values in a
compact form; full source offsets, formulas and raw fields remain available
through references and owner-scoped event inspection. Plain matching response
bytes do not automatically select this profile. The AI MCP server now exposes
40 default tools or 45 with owner-scoped tools enabled. No phone acquisition
driver or deployment was added.

Verification passes 290 Python tests, 18 focused backend checks, six MCP stdio
calls and a 14-command actual CLI loopback TCP session. Source replay covers
188 provided cases through single/combined paths, 227 complete log responses,
136 synthetic temperature vectors, all 65,536 temperature words and 1,024
scalar cases. All 3,402 context input hashes and eight selected year contexts
agree with live source joins. Proof:
[toyota-hybrid-verification.json](../artifacts/obd-catalog/toyota-hybrid-verification.json).

Physical validation is still deferred to live user connections and problem
reports. These supplemental Toyota records are outside the OBDb audit's
denominator; the 50.7% at-least-one-definition year-inventory measure is
unchanged, and complete 80% catalog coverage remains unestablished.

## Supplemental scope audit and additional reader sources

Readiness queries now expose a separate supplemental inventory for SSM,
GM VPW, OBD2 Logger and BETSY definitions. Global families and 19 explicit
priority nameplate/year scope claims retain source-profile counts, distinct
parameter labels, decode/quantity issues and exact runtime selectors.
Subaru's 9,944 records describe 158 labels across 63 US ROM profiles;
they are not 9,944 unique sensor types. All 195 GM PID records remain without
a priority year binding: `OS=all` and a broad controller list cannot establish
one. The original OBDb preparation fractions remain unchanged.

Three source families were registered. MIT-licensed Mearman OBD provides six
pinned files, two application capability reviews and 29 source-qualified Ford
unit-route references (nine Focus, twenty Ranger). Their model years, engine
bindings and observed bus/session/response behavior remain unknown. The
source's per-unit origin notes and separate protocol/session metadata are
useful patterns for later live acquisition. No scan, session entry or upstream
program is executed.

The PCM Hammer vehicle-doc page is retained as a provenance lead: it openly
identifies Google-AI origins for much of its application list. Those table
claims are excluded from positive fitment evidence. The independently pinned
source-code OS and logger records remain separate. The third source is a
Subaru-authored MY2004 US Forester brochure via XR793; PDF page2 was visually
reviewed. Its 2.5 XT turbo facts support a year-review flag for 474 definitions
in three US-labeled MY2003 XT ROM profiles. The finding requires review and
does not assert a definitive negative production census or silently move ROMs
to 2004. Native contexts preserve the primary review and its warning.

The corpus now contains 62 source families and 85,728 references: 33 new
references in this stage (29 routes, three app/provenance reviews and one
manufacturer fact review). The supplemental inventory reaches both AI and
authenticated helper readiness queries, with the existing owner isolation
and deferred-physical-validation policy intact. Verification passes 299
Python tests, 18 focused backend checks and 13 MCP stdio calls; all 3,402
materialized supplemental rows and context input hashes agree. Proof:
[supplemental-inventory-verification.json](../artifacts/obd-catalog/supplemental-inventory-verification.json).

The 80% target remains open. These are source-scope and definition checks;
complete module/engine coverage and the remaining source applicability audit
are still incomplete. No physical test, mobile acquisition driver, deployment
or programming executor is added by this stage.

## ScanGauge engineering recipes and concrete coverage planning

Registered a 63rd source family: public Linear Logic ScanGauge references.
Retained numeric engineering facts for 47 Ford recipes (14 PWM, 10 7.3L
diesel, 23 6.0L diesel) plus three source-format/quality issues. Reviewed
category rows and 46 individual usage pages against pinned local evidence.
Original copyrighted prose, artwork and the complete vendor compilation are
not redistributed. The corpus now contains 85,778 separate references.

The independent offline interpreter preserves decimal flags, signed additive
terms, MSB bit offsets, source response filtering, negative replies, year
qualifiers and engine-specific conversions. Explicit boost calibration uses
the vendor table; missing calibration returns no value. PWM fuel-level scale
and VREF unit remain held for review. Rational arithmetic does not emulate
device integer division/rounding/wraparound or undocumented special flags.
All 47 recipes remain without invented exact US model/year bindings in the
fifth supplemental inventory family. MCP supplies interpretation, while the
native authenticated AI/helper exposes searchable attributed definitions.

Verification passes 311 Python tests, 12 focused backend checks, 141 synthetic
recipe cases and 14 real MCP stdio calls. It checks 371 readiness input hashes
and the named-plan strategy in all 3,402 materialized audit rows. Proof:
[xgauge-verification.json](../artifacts/obd-catalog/xgauge-verification.json).
No empirical Ford response, vehicle connection, deployment or write occurred.

The user retired the 80% target during this stage. The working
[concrete coverage plan](COVERAGE-PLAN.md) now defines eight named initial US
vehicles, three 16-card year-checkpoint batches and 24 conditional core
engine quantities alongside explicit diagnostic and module deliverables.
The first batch is MY2000/MY2005 and contains 130 retained EPA configuration
rows. All 48 planned cards and their existing source-candidate counts are
materialized in
[coverage-cohort-inventory.json](../artifacts/obd-catalog/coverage-cohort-inventory.json).
The detailed workflow/quantity preparation matrices are the next task, not
already completed support. Physical validation stays deferred to live users.

## Named coverage cards and standard-core source audit

All 48 named checkpoint source matrices are now materialized in
`coverage-cards.sqlite3`: 407 retained EPA configuration rows, including 130
on the 16 older-first cards. Each card reports the shared 24-quantity formula
audit, exact request-level source-year candidate counts, implementation gaps,
adapter requirements and separate transmission/ABS/SRS/body tasks. The card
is not proof of every variant, intervening year or installed engine/ECU.
See [COVERAGE-MATRIX.md](COVERAGE-MATRIX.md).

The pinned OBDb SAEJ1979 definitions were independently cross-reviewed against
the existing python-OBD reader's command/decoder/UAS references without
executing upstream code. Twenty formulas pass preparation checks; four retain
review flags. RPM/speed/fuel-zero source null policies differ, while timing
arithmetic agrees but direction prose remains unresolved. The source value
is unchanged and arithmetic alternatives are explicitly unselected. These
are 24 subset audits and four issue records, not new unique sensor types.
There are now 85,806 references and 63 registered source families.

`diagnostic_core_metric` checks original source/license/reference bytes and
compiled definition equality before interpreting a selected application
response. It preserves extra unselected bank data and negative/truncated/
mismatched replies. `diagnostic_coverage_card` and native authenticated
`diagnostics.query` operation `coverage_card` expose the planning matrices;
the native OpenAI operation schema and conversion tests include the new
operation. Native lookup reads compiled data without rechecking inputs.
No acquisition or vehicle write is added.

The audit explicitly identifies six partial workflows: adapter/phone
capabilities, VIN/identity, three DTC service-list wrappers and frame-aware
freeze-frame binding. Support-bitmap discovery and PID01 readiness already
have read-only implementations. The next functional work is the DTC service
wrapper and freeze-frame binding, followed by exact sourced OEM/module items.
Physical vehicle access remains a later runtime validation step.

Verification passes 321 Python tests, 13 focused backend checks, 165 shared
synthetic arithmetic vectors and 84 real MCP stdio calls. Every planned card
and selected formula is queried; 21 matrix input hashes, 371 readiness inputs
and all 3,402 context input records are checked. Proof:
[coverage-card-verification.json](../artifacts/obd-catalog/coverage-card-verification.json).


## DTC and frame-aware source interpretation, 2026-12-07

The concrete plan now has implemented read-only stored/pending fault
interpretation. CAN03/07/0A count records and legacy03/07 three-slot fragments
are distinct. Legacy0A is explicitly unreviewed. Original python-OBD protocol
files and Scapy PID bindings were retained byte-for-byte, including upstream
Git blob checks before pinning SHA256s. Static evidence shows why the upstream
artificial legacy count and silent CAN43 trimming are not universal wire grammar.
The existing SAE APR2002 source family was expanded with visually reviewed
selected DTC/freeze-frame facts; no new source-family count was manufactured.
No standard PDF, scans, tables or prose are distributed with the app.

Service02 now requires an exact42/PID/frame echo. Frame00 cause, bitmaps and
24 shared core formulas are interpreted without fabricating a Service01 reply.
Original null policies and four source issues remain. Additional manufacturer
frames are held raw; no automated cross-event cause/support/quantity join or
stored-frame validity is inferred. Owner previews reach native AI/helper;
direct native formula execution remains open. Malformed per-ECU application
replies preserve other ECUs. NO DATA and NRC78 never become a zero-fault report.

Current source/software proof: 333 Python tests, 14 focused backend checks,
59 actual MCP calls, 24 source frame bindings, 7 fault-source hashes, 23 card
inputs, 371 readiness inputs and 3,402 context records. Corpus: 63 source families,
62,293 core definitions and 85,811 separate references, including 5 new layout
facts. MCP: 44 default/49 owner tools. See the retained
[proof](../artifacts/obd-catalog/emission-fault-verification.json). All 48 named
cards/407 EPA rows remain planning matrices. No physical validation, external
publication, live vehicle operation or write procedure occurred.

## Older Ford/GM OEM references and UltraGauge scope review

The concrete plan now attaches conditional OEM references to six MY2000/2005
Ford F-150, Explorer and Chevrolet Silverado cards. This is a research
relationship, not an installed-ECU or EPA configuration binding: 50 unique
recipes appear 119 times across those cards, including alternatives and held
source issues. No diesel profile is assigned to F-150 through family matching.
The ten older Toyota/Honda cards retain specific source gaps. All 48 cards,
407 EPA rows and the shared 24 standard formulas remain separately identified.

ScanGauge now supplies 83 selected recipes: the prior 47 plus 18 Ford CAN,
9 GM VPW and 9 GM CAN. The retained source/category and individual usage
pages agree with each selected TXD/RXF/RXD/MTH row. GM optional suffix `01`
stays an unselected request alternative. The individual Allison usage page
specifies Allison; a speed/year constraint is not inferred from its URL slug.
GM V6/V8 barometric alternatives retain engine qualifiers.

The generic ScanGauge coding PDF and PCM Hammer physical reader disagree
on VPW response-header guidance. For reviewed physical GM reads the offline
decoder requires explicit tester/target reversal: 6C10F1 to 6CF110 or 6C18F1
to 6CF118. Both references and the conflict remain visible. The byte-minus40
Celsius GM1940 formula independently agrees with the selected Fahrenheit
formula across all 256 raw bytes. Ford CAN1E1C unsigned math and pinned OBDb
signed16/div16 Celsius math agree for positive words; high-bit values are
held without selecting a signed interpretation. OBDb's later source-year
filter is not promoted to older-car fitment. CAN fuel-level scale remains held.

Registered source family64: the
[UltraGauge MX1.4 supplement](https://ultra-gauge.com/ultragauge/support/UG-MX1.4-Supplement.pdf),
dated 2023-06-29. Four visually inspected pages support eight selected numeric
or scope references; three ScanGauge scope references bring the new family
of scope records to11. Extracted facts include Toyota preset speed/temperature
corrections, alternate GM/Ford routes, vendor control fields and a held Honda
CVT request string. TCTRL/RCTRL are device fields, not generic ELM commands.
UltraGauge product interface restrictions are not restrictions on every other
adapter. Original PDFs, images and pages stay local ignored evidence; reuse
qualifications are retained in [NOTICE-Vendor-Reader-Facts.txt](NOTICE-Vendor-Reader-Facts.txt).

The [specific ScanGauge Toyota TFT page](https://www.scangauge.com/xgauge/toyota-lexus-scion-cansf-transmission-temperature/)
starts Camry2007, Corolla2008 and RAV4 2006 for its CANSF21D9 recipe. The
generic2005..2011 UltraGauge preset cannot establish the older-card scope.
Early Tundra/Tacoma hypotheses are different nameplates. The Toyota index's
TPMS year table does not establish TFT protocol start dates. Honda guidance
retains older ISO and later CANLF; a CVT vendor address string is not emitted
as a generic ELM poll. These are gaps in selected source review, not proof
that older vehicles cannot expose transmission data.

Current proof passes 340 Python tests, 14 focused backend checks and 148
actual MCP calls using original retained sources. It checks 97 ScanGauge and
comparison documents, four scope documents, all 48 cards, 26 card inputs,
371 readiness inputs and 3,402 context records. Corpus:64 source families,
62,293 core definitions and 85,861 references. MCP remains44 default/49 owner
tools. Native AI/helper tests retain conditional routes and transmission
qualifiers. [Proof](../artifacts/obd-catalog/oem-cohort-verification.json).
Physical validation remains deferred to live users; automatic phone acquisition,
configuration binding and separate module coverage remain open work.

## ELMScan older-Toyota leads and adapter parameter evidence

Registered source family 65: ELMScan JDM Diagnostics public vendor pages and
official APK download. The vendor's built-1998–2010 Toyota/Lexus/Scion scope
includes American and other markets; it is not an exact US model-year or
engine binding. Three independently summarized app references distinguish
module/read functions, adapter initialization requirements and active-function
claims. The six older Toyota cards link the first two as research leads;
no portable metric counts or exact configuration claims were added.

Static ZIP and exported-symbol inspection of the 25,384,657-byte official APK
found 4,037 entries and an arm64 diagnostic library with 13 named Toyota ECU
classes and 94 ECU JNI exports. These are architecture facts only. No portable
request/bit-layout/formula definitions were recovered by this inspection.
The app/library was not executed or activated. No license or keys were changed,
and no internal database reuse or redistribution permission was inferred.
See the retained [archive inventory](../artifacts/obd-catalog/reader-app-references/elmscan-toyota/apk-inspection.json).

The vendor FAQ identifies configurable initialization timing as one reason
some generic adapters cannot reach certain modules. Its adapter article also
warns against relying on claimed version strings. The new independent supplied
PPS interpreter uses the manufacturer ELM327DSL v2.3 reference from the
vendor mirror, visually reviewed pages 71/72/75; the original publisher URL
was unavailable. PP1A/1B use 2.5 ms steps and a factory value10, but stored
enabled type-D values do not prove active timing until defaults are restored.
PPS enumerates unsupported slots too. Thus no command or network capability
is promoted from a version string, full PPS list or stored value.

Added `diagnostic_elm_parameters` with pinned-source checks. Optional owner
capture snapshots retain original text/time/version claims and compact
derived timing observations for AI/helper queries. Invalid adapter reports
preserve other vehicle observations. Capture derivation explicitly does not
verify reference bytes; MCP source verification and physical authenticity
remain different. No parameter change, reset or automatic probe is emitted.

Two source-review records retain OBDLink's transmission article inconsistencies:
Toyota2182 arithmetic versus the Celsius label, and Ford221E1C Fahrenheit-like
arithmetic with a Celsius label and an additional English conversion. These
source recipes are not imported as executable metrics. No existing value or
source policy is silently changed. UI limits do not become healthy ranges.

Additional Honda lead: the public ArduinoHondaOBD README claims pre-2002 ECUs
with a three-pin DLC interface. That does not establish US2000 Civic/CR-V
fitment, generic ELM access or reusable metric definitions. Further source and
license review is required before importing its code or a definition collection.

Current proof: 345 Python tests, 14 backend checks and 161 actual MCP calls;
the archive/native inventory, all 48 cards, 28 card inputs, 371 readiness inputs
and 3,402 context records checked. Counts:65 source families, 62,293 core
definitions and 85,869 references; MCP45 default/50 owner. See
[proof](../artifacts/obd-catalog/elm-parameter-verification.json).
Exact older Toyota/Honda metric routes, configuration binding, additional
module tasks, frame-context joins and phone acquisition remain open. Physical
validation is deferred to users and does not gate source preparation.

## Named source-year enhanced measurements and transmission quantities

The next source pass found relevant definitions already retained in the
licensed OBDb snapshots. The 2010 CR-V, for example, has a source-year ATF
temperature candidate on DA1D/1D, resolved explicitly to 18DA1DF1/18DAF11D.
The named cards previously exposed only a broad read-plan count. They now
separately audit their enhanced source-year inventory and expose selected
transmission quantities without reclassifying vendor references or inventing
additional unique sensors.

At the 48 exact checkpoints, 2,555 enhanced metric/year candidates are checked
against original definitions/licenses and preparation gates: 2,526 pass and
29 retain review gates. These gates use the retained compiled replay claims;
the card builder does not re-run every original fixture. The selected list
contains 24 temperature metric/year entries using 15 existing signal IDs
across 17 middle/recent cards. None is assigned to an EPA engine/transmission
configuration. Missing adjacent-year candidates do not become unsupported
claims, and older-card vendor recipes remain a separate conditional inventory.

Toyota pan/converter alternatives retain request and route distinctions:
2182, 700/708 and 701/709 221627 variants are not merged by name. Celsius and
Fahrenheit source formulas retain their own arithmetic. Honda ATF uses the
selected 1D route; Civic CVT candidates use 1E instead. Bit offsets apply to
signal data after the service/identifier echo. Ford retains source signed16
temperature math independently from the previously held unsigned vendor
variant. Source debug, year and null policies are not replaced.

Added `diagnostic_plan_metric`: exact dataset/year/signal/qualified-command
lookup, original source/license and compiled-formula equality, preparation
gates, route/protocol and echo checks, followed by original quantity decoding.
Missing/ambiguous selectors, wrong route, echo or short quantity fail explicitly.
Negative/pending replies remain distinct. Review conflicts produce no selected
value. Missing source response filters stay unknown; session and outgoing-
extension contexts remain held. No automatic poll selection or connection.

Native AI/helper tests now chain F-150 and CR-V card lookup and compare the
selected CR-V route/offset/gates with the helper result. Native lookup exposes
the descriptors; it does not execute this new supplied-response MCP tool.
All 24 selected entries additionally matched original upstream capture values
with fixture/manifest SHA checks and exact source pointers. The CR-V source
case yields 45°C, an upstream example rather than a current measurement.

Current proof: 352 Python tests, 14 backend checks and 185 actual MCP calls,
all 48 cards, 58 card inputs, 371 readiness inputs and 3,402 context records.
The source-family/core-definition/reference totals remain65/62,293/85,869.
MCP now has46 default or51 owner tools. The new exposure reuses existing
definitions; it adds no metric count or source-family count. See
[proof](../artifacts/obd-catalog/plan-metric-verification.json),
[selection](oem-measurement-selection.json) and
[attribution](NOTICE-OBDb-Selected-Measurements.txt).
Older Toyota/Honda definition gaps, exact configuration binding, other module
lanes, frame joins and phone acquisition remain open. Physical validation
continues later through live users and is not a preparation gate.


## Phone acquisition and owner feedback, 2026-12-07

The Android OBD placeholder now opens a deliberate Wi-Fi/TCP ELM standard
snapshot flow. Collection and upload are separate; unparsed replies are
retained privately on the phone and under the authenticated server owner.
Native AI/helper lookup lists raw receipts or hash-checks an exact original
capture. Existing owner MCP inspection can parse that same schema1 file before
summary import. This is a partial phone implementation, not new metric or
model-year coverage. The named 48-card matrices now describe this lane and
retain the selected-ECU/OEM/Bluetooth/USB gaps. The source inventory is unchanged.

A socket simulator exercises CAN/legacy snapshots, separate ECU replies,
NO DATA, bad protocol, oversized replies and cancellation. Backend validation
covers authenticated ownership, idempotence, source-file hash checks,
read-only request allowlisting and rejected owner/path injection. Python
inspection/import verifies the shared raw format. The APK and lint are checked,
but rendered/on-device verification remains open because the fresh emulator
cannot use KVM. No connected owner device or physical vehicle was used.

Current retained proof: 352 Python tests, 18 distinct focused backend checks, 33 Android
unit tests including six TCP cases, 185 source-regression MCP calls and three
owner MCP access/decoding/denial calls. All 48 cards and their 62 input hashes
are checked. No new source, metric, real-car validation or deployment is counted.


## Honda source-family and local numerical lane, 2026-12-07

New public primary research found HondaDiagnosticSuite, ArduinoHondaOBD and
Honda-ECU-Data. The suite's plaintext source database is retained locally with
nine pinned source/license hashes. Its author explicitly distinguishes GPL
code from Honda's original database rights. We export independent bounded
family/protocol/numeric facts, not the OEM descriptions/help/state corpus or
a redistributed database. The two older Arduino sources have no detected
repository license and remain architecture/fitment leads rather than ports.

The inventory is 182 system IDs: 67 VCAN, 58 VKWP, 55 HONDA and 2 VVAG. 25,833 part
rows make 18,461 wire selectors/18,421 system-signal IDs. The database's 36,000
DTC rows do not enter the reusable DTC-description catalog. Earlier README
claims of 25,833 signals need the part-row qualification. Older engine/CVT
HONDA/DIAG-H modules have no signal rows in this CAN/KWP table; the 58 VKWP
systems do not fill that engine gap. The suite's reported 2015 Accord and
partial 2019/2021 Civic work does not establish older US fitment.

The new source-checked MCP search and supplied-response interpreter support
selected CAN/KWP numeric definitions using independent bounded arithmetic.
No source program, DLL, encrypted release, activation or vehicle is executed.
Default-zero, missing converter/unit, states, ambiguous selectors, unsupported
equations and malformed data remain held. Native AI/helper references expose
182 family records and one inventory; numeric execution remains MCP-only.
Two further reader architecture references explain why an ELM-looking
translator endpoint is not evidence that an ordinary ELM can speak raw Honda.
All 12 Honda plan cards now attach the family research lead, without a year or
EPA configuration assignment. Core definitions and 48-card targets do not grow.

Checks pass 360 Python tests, 18 focused backend checks and 200 MCP calls
(185 existing-source regression, 15 new Honda cases). All 18,461 selectors were
structurally exercised with synthetic bytes: 8,381 yielded numeric candidates,
not proven sensors or DLL equivalence. Selected expected values were checked
for four source groups, including CANCVT temperature and KWP body data.
Physical validation is deferred as requested. Toyota older enhanced definitions,
Honda DIAG-H engine reads, ECU/year binding and live transport remain open.

## Older Toyota public scope review, 2026-12-07

Two further sources are registered: SECONS ToCOM and Bruce MacKinnon's
hello-obd2. Fourteen retained documents/images/source files are hash-pinned;
ten independently expressed reference facts are indexed. Six selected ToCOM
US engine-labelled pages describe module scope at the 2000/2005 Camry,
Corolla and RAV4 checkpoints. Counts on those pages are explicitly maxima,
not recovered PID definitions. Engine production fitment and installed-module
availability are not independently established. The 2019 manual distinguishes
9600/10400 KWP bus speeds, combined engine/AT ECUs and variant selection;
none of these facts assigns a protocol to a planned vehicle. Dedicated ToCOM
USB interface packaging does not demonstrate generic ELM interchangeability.

The separate hello-obd2 2005 Corolla report has unknown market/engine. Its
displayed readiness body is retained as an author report, without inventing
header/checksum/full capture evidence. A supplied `4101` application prefix
allows the existing standard decoder to interpret the four displayed bytes;
this is not an owner observation or a physical validation. Supported-PID
printing is unreliable because its formatter tests the same high bit and
changes the loop counter. Its coolant subtract50 conversion conflicts with
the retained subtract40 rule. The README power-pin statement is inconsistent
with the vendor DLC3 diagram. None is ported as a prepared definition or wiring
instruction. GPL files and the conflicting noncommercial/no-redistribution
notice remain explicit. Simulator images are not labelled as Corolla evidence.

Cards now expose exact dataset/year `reader_source_vehicle_claims`, retaining
unknown market/engine, vendor labels and source limitations. Existing context
and reference queries expose the same facts to AI/helper lookup. Native
lookup reads compiled summaries without rechecking original evidence. There
is no new enhanced request/formula, metric, live driver or strict legacy
checksum parser in this stage. The 48-checkpoint plan and original older
enhanced-data gaps remain unchanged. Physical validation stays deferred.

Verification passes 360 Python tests, seven focused backend integration tests
and 65 actual MCP stdio calls (48 cards, ten references, six contexts and one
supplied readiness example). All75 card inputs,371 readiness inputs and3,402
context records were checked. Totals are70 source families,62,293 unchanged
core definitions and86,064 reference records. See the local retained
[verification](../artifacts/obd-catalog/toyota-scope-verification.json).

## Toyota source-layout catalog, 2026-12-07

Registered kaikozlov/toyota-diagnostics at
6df0e24d5e696a33d5dd3acd27234ec26e12cb56. The public LFS catalog is
344,793,088 bytes, SHA256
ff09ef63a171bf7c8386435bf9f83c4a7b84af28aa605733423244060eee1091.
Eleven database/source/schema/tree files are pinned. No project LICENSE or
database redistribution grant was found in that tree/README. Originals stay
ignored local evidence; independent code publishes one inventory and four
selected numeric/layout facts, with bounded local source queries and no OEM
help, DTC or state corpus export. No upstream program or DLL runs.

The catalog contains 52,638 distinct older layout definitions represented by
79,879 source entry IDs. Numeric membership extraction covers950 categories
and126,052 appearances; those are repeated source relationships, not supported
cars or additional sensors. There are2,136 ECU-category rows in each ofNA/EU/JP,
and68,180 separate P5/P6 signal definitions, which were inventoried rather
than imported as executable measurements. Generation IDs are not model years;
regional labels do not prove installed US fitment.

The new `diagnostic_toyota_legacy_signals` reads exact source region/category
memberships and returns bounded labels, numeric layouts, physical coefficients
and support/exception/dynamic-field metadata. Entry147 in NA category1 has
Engine_P3 ATF metadata: PIDB4, bits0..15, mul1/div250/offset−40 and a Celsius
unit. It does not establish request01B4, bit order, native rounding or a route.
Those fields and the measurement value remain null. The same label cannot
replace existing Toyota2182 arithmetic. No healthy interpretation is added.
Four engine facts and the inventory reach both native AI and helper reference
queries. Broader local layout lookup remains MCP-only. Six older Toyota cards
link the source as a research lead without engine/year binding.

Preparation is reproducible through the tracked `toyota_catalog fetch` and
`build-memberships` commands, with pinned-download validation, bounded source
decompression and output-digest agreement before publication. One-time
Zstandard extraction uses Python3.14; runtime queries have no new dependency.
All950 numeric membership sets were independently reproduced from1,108 source
bodies and checked against their source rows. Every category received a bounded
query smoke check. Selected facts were compared with indexed references and
actual MCP results. Native HTTP integration verifies that coefficient fields
reach AI/helper without inventing a request or value.

Checks:369 Python tests, eight focused backend tests and71 MCP stdio calls,
including seven rejected argument/membership cases. All48 cards,89 card input
hashes,371 readiness inputs and3,402 contexts are current. Totals are71 source
families,86,069 references and62,293 unchanged core definitions. No new prepared
measurement, configuration fitment, live driver, physical validation or write
capability is counted. See [retained proof](../artifacts/obd-catalog/toyota-catalog-verification.json)
and [usage/reuse limits](README.md#older-toyota-local-source-layout-browser).
Next: trace the P3/P4 live-read selector and field/conversion semantics before
promoting a supplied-response decoder, then bind exact installed ECU evidence.
Honda DIAG-H, other module lanes and phone transport work remain in the goal.

## Toyota P5 supplied-response arithmetic, 2026-12-07

A separate review pins three additional files from that same revision: the
Service22 session reader, runtime DID dispatch and arithmetic tests. The
reader uses the actual DID membership group, verifies the echoed DID and
passes only the following data to the P5 decoder. `alternate_did` remains
metadata. Source arithmetic is inclusive MSB0 extraction, optional signed
two's complement, multiplication and integer division toward zero, then
offset and decimal placement. This is project-source behavior; agreement
with Toyota's native DLL is not established. No upstream program runs.

Reproducible local extraction yields703 region/category bindings and326
distinct DID membership sets. These reference25,967 P5 and42,213 P6 source
definitions. Two synthetic byte patterns per definition produce136,360
probes. An independent bit-string and exact-rational check agrees for the
18,198 numeric P5 results, representing9,099 source definitions. The remaining
results are explicit holds:25,216 state mappings,8,144 missing units,376 field
widths outside the reviewed bound and84,426 P6 decoder cases. These are
structural arithmetic checks, not vehicle observations or newly supported
sensors. Some definitions intentionally remain outside the reviewed subset.

New offline MCP tools `diagnostic_toyota_did_signals` and
`diagnostic_toyota_did_signal` search exact memberships and calculate supplied,
reassembled application responses. The synthetic MG/RearMG example
`6210C17800` yields80.0degC; the requested DID is10C1, not the alternate30C1.
Negative/pending responses, wrong echoes, unsupported protocols, truncation
and ambiguous memberships never return engineering values. Route/session,
model year, installed ECU, healthy assessment and automatic acquisition remain
unestablished. P5 rules do not close the older P3/P4 gaps.

Native AI/helper lookup exposes four additional selected P5 descriptors and
an independent inventory. Broad source search and numeric calculation remain
MCP-only. Local originals and membership indexes remain ignored; no database,
OEM text corpus or general reuse grant is distributed or inferred. There are
71 registered source families,86,074 references and62,293 unchanged core
definitions. No new vehicle binding or completed coverage card is claimed.

Checks pass378 Python tests, nine focused backend tests and81 actual MCP
stdio calls, including11 rejected argument cases. All48 cards,95 card inputs,
371 readiness inputs and3,402 context records were checked. The six older
Toyota cards retain zero selected OEM source-year candidates and unknown
installed-engine/ECU binding. Physical validation remains deferred to live
users. See [retained proof](../artifacts/obd-catalog/toyota-did-verification.json)
and [setup, examples and limits](README.md#toyota-p5-supplied-did-calculation).

## Native AI/helper Toyota source calculation, 2026-12-07

The previous P5 implementation exposed broad source lookup and calculation
through MCP only. Native AI/helper could read five compiled reference facts.
The new structured `diagnostics.toyota_did` tool now performs both source search
and supplied-response calculation in Rust, without Python subprocesses,
upstream executables, adapters or vehicle I/O. The existing source registration
now describes this capability. No additional source family or metric definition
is counted.

Every new numeric-tool call verifies the pinned database, source evidence,
both membership indexes, source metadata and schema/release against compiled
reviews. It selects exact region/category/DID/definition membership, preserving
the difference between group DID and `alternate_did`. Lookup is bounded and
literal; decoding requires one complete reassembled application response and
an explicitly supplied protocol number. P5 integer/decimal semantics and all
existing holds are preserved. Unknown fitment, route/session, native-DLL
agreement and healthy assessment remain explicit. Existing compiled-descriptor
lookup remains a separate path that does not recheck source files.

The native tool is registered for model and authenticated helper calls and is
blocked during configuration dialogs. Model argument validation now supports
bounded integers and nullable fields, with duplicate/unknown-field rejection.
JSON arbitrary precision preserves converted integers beyond64 bits; the exact
decimal string remains the display reference for floating-point clients. No
result is automatically converted into an owner observation.

Generated fixtures prove full source/provenance/result agreement for22 search
and decoding cases, plus source mutation, symlink, review-policy, duplicate
membership, argument and numeric-boundary failures. The explicit retained-source
audit compares all68,180 definitions against freshly generated Python evidence:
136,360 synthetic probes,18,198 numeric results across9,099 P5 definitions and
703 category query checks agree. These remain arithmetic/source records, not
supported sensors or vehicle measurements. The release HTTP test exercises the
same80.0degC synthetic MG sample through both an AI turn and the authenticated
helper endpoint; wrong echoes, pending responses, truncation and changed source
evidence retain their expected outcomes.

Checks pass378 Python tests,108 default backend checks, two explicitly run
retained-source release checks and81 actual MCP stdio calls. All48 cards,
101 card input hashes,371 readiness inputs and3,402 contexts are current.
Totals remain71 source families,86,074 references and62,293 core definitions;
no new vehicle binding or physical test is claimed. The first default-/tmp
full-suite run hit two SQLite I/O errors; the complete workspace-TMPDIR rerun
passes. Unoptimized debug hashing also exceeded the4s HTTP fixture deadline;
the unchanged release path passes, with a local source-hash check around166ms.
No evidence check or production deadline was relaxed.

See [retained verification](../artifacts/obd-catalog/toyota-native-verification.json)
and [usage/audit commands](README.md#toyota-p5-supplied-did-calculation). The
six older Toyota cards retain P3/P4 request/conversion and exact installed-ECU
gaps. Honda DIAG-H, broader named-card module coverage, source-category
discovery, owner-capture decoding, phone transports and other OBD uses remain
in the active goal. Physical validation stays deferred to live user reports.

## Native owner phone-reading analysis, 2026-12-07

The owner upload path now connects directly to native AI/helper interpretation
through `diagnostics.phone_analysis`. The backend verifies authorization, raw
hash and owner before decoding one selected event, without an operator import
or Python subprocess. CAN11/CAN29 ISO-TP and legacy full-header parsing preserve
per-address replies, incomplete streams, errors and negative responses. Legacy
checksums remain unchecked. At this analysis milestone, no new adapter
operations or Android polling were added; its fixed snapshot acquired six
scalar quantities. The subsequent selected-ECU acquisition change is described
in the README phone-capture section.

Twenty-four reviewed Service01 source formulas are available after fresh
source/license/provenance and exact compiled-definition checks. Numeric
interpretations remain separate from selected values. Selection requires an
earlier supported-PID chain from the same retained capture, reported protocol
and full address, plus an unambiguous complete reply. Other ECUs, future
advertisements, duplicate requests/replies and incomplete same-address streams
cannot authorize selection. Original nulls and all four unresolved source
issues remain visible. Source encoding ranges establish no healthy thresholds.

Analysis does not create a derived observation index entry; ordinary
conversation/tool history still applies and raw receipts stay
`raw_pending_decode`. Vehicle claims, origin, outgoing routing/session and
installed engine/ECU compatibility remain unverified. Fault, readiness, identity
and Service02 freeze-frame interpretation remain separate paths. Phone
Bluetooth/USB and broader selected-ECU acquisition remain open.

Checks pass378 Python tests,121 default backend checks and four explicitly run
prepared-source release checks. The latter include the existing complete
Toyota P5 audit and both native AI/helper HTTP paths. The new source audit
matches169 synthetic formula cases; generated fixtures also match89 transport
cases against Python. Owner HTTP tests cover actual local upload, receipt,
analysis, owner isolation and changed raw/source evidence. A fresh217-call MCP
stdio replay checks all48 cards and169 core-formula results, without changing
the five compiled indexes. All105 card inputs,371 readiness inputs and3,402
context records have current input hashes.

Totals remain71 registered sources,62,293 core definitions and86,074 references.
All48 named year cards retain407 EPA configuration rows; none establishes an
installed engine/ECU binding. This milestone adds native access to existing
knowledge and no new source family, formula definition or completed vehicle
configuration. Physical validation remains deferred to live user reports and
does not gate further preparation. See the [retained checkpoint](../artifacts/obd-catalog/phone-analysis-verification.json)
and [usage and limits](README.md#owner-phone-reading-analysis).

## Older Honda proprietary source interpretation, 2026-12-07

The existing ArduinoHondaOBD source registration has advanced from a README
research lead to selected framing, channel and arithmetic facts. Five pinned
files reproduce in a fresh local directory: README, two reader variants,
the Torque CSV and complete repository tree. No upstream program was executed.
The source author reports stock P2T and chipped P30 ECUs and a pre2002 scope;
these do not establish exact US model/year/engine applicability. The source's
9600-baud proprietary K-line reader and private ELM emulator are separate from
HondaDiagnosticSuite's CAN/KWP and55 HONDA system-family records. No family
equivalence or generic ELM vehicle access is inferred.

The index adds47 independently expressed references:17 channel definitions
(including two exclusive RPM variants),18 private emulator bit layouts,
11 arithmetic/framing/source issues and one protocol record. Source
initialization bytes/timing are metadata only; external voltage/AFR/thermistor/
pressure inputs remain separate from ECU data. Originals stay ignored local
evidence; no inspected license grants code redistribution. See the
[source-fact notice](NOTICE-Honda-Legacy-Facts.txt).

Two new offline MCP tools expose the reviewed layout and interpret one supplied
read row. Each call rechecks source/provenance. Only read-command20, length05,
16 data bytes and rows00/10/20/30 are accepted, with explicit source RPM variant.
The strict reply check requires expected header, declared length and checksum;
upstream checked only checksum. The reply echoes neither row nor ECU identity,
so request association remains a caller claim. Source trim integer division
still yields only−100/0. Signed16 intermediate/result overflow and missing units
remain held. Other values are independent decimal source candidates with
explicit integer steps, not AVR compiler/float equivalence or health verdicts.
Reset, DTC, private emulator commands, arbitrary rows and active operations are
outside this interpreter. No phone transport or adapter command was added.

Native AI/helper exposes all47 compiled facts through existing reference
lookup; its new authenticated HTTP test verifies a disputed trim record through
both a model turn and the direct helper endpoint. This compiled lookup does
not recheck source files. The new numeric interpreter is MCP-only. The two
MY2000 Honda cards link research leads without installed-ECU/request bindings;
MY2005 cards inherit no pre2002 claim. Every one of the48 cards still has an
unestablished installed engine/ECU binding.

Checks pass389 Python tests, including11 new tests, one new focused backend
HTTP AI/helper test and204 actual MCP stdio calls with12 rejected requests.
The prior125-check backend regression remains historical evidence and was not
rerun for this source/Python stage. Retained synthetic evidence covers68 row/
variant/boundary cases. All47 actual source-to-index records match; all48 cards,
113 card inputs,371 readiness inputs and3,402 context records are current.
Five compiled indexes remain unchanged during the MCP replay. Totals are71
registered sources,62,293 core definitions and86,121 references. No new source
family, core definition, vehicle fitment or physical validation is promoted.
Physical validation remains deferred to live user reports and does not gate
preparation. See [retained verification](../artifacts/obd-catalog/honda-legacy-verification.json)
and [usage](README.md#older-honda-proprietary-supplied-reply-interpretation).

## Toyota source vehicle/install/route discovery, 2026-12-07

The existing Toyota source now has a discoverable vehicle-to-installation-to-
category-to-route path through native AI/helper `diagnostics.toyota_vehicle`
and offline MCP `diagnostic_toyota_vehicle`. The source contains10,789 regional
vehicle records:6,057 EU,1,868 JP and2,864 NA. The exact NA Camry,Corolla and
Rav4 labels have176,154 and92 variants, while hybrid/other labels remain
separate. Neither vehicle type IDs nor source generations establish model year,
engine or installed ECU. No named US card has gained a fitment binding.

The independently implemented lookup preserves exact regional ownership,
source order, repeated installation sets/connections and explicit missing
owners/categories/routes. It validates source counts/order instead of silently
dropping unmatched edges. Routes with `has_route=false` cannot adopt another
record's route; physical addresses remain null when absent. Source Camry
type10042 links category1/Engine_P3 but retains an unrecovered transport-
controller address field16, with no established physical CAN/ELM address.
Service/session, timing, bus bitrate and generic adapter support are not
derived. Source-category selection feeds separate layout/DID tools with their
existing membership and decoder gates. This adds no connection or polling.

Every native/MCP call verifies the base source database/evidence, P5 membership
and metadata, plus four additional vehicle-index/test source pins. The runtime
uses native Rust or our independent Python lookup; upstream Go/DLL code does
not execute. Source preparation has an explicit extra-evidence fetch command
that checks existing base/P5 preparation and refuses changed files. Existing
project/OEM reuse limits remain unchanged; originals stay ignored local
evidence. No database or source-code redistribution grant is inferred.

The reference index adds one inventory and three selected source-profile
records. The six older Toyota cards link selected examples without assigning
them to their year/engine. Native and Python results agree on12 generated
cases, including cross-region owners, duplicates, paging, missing edges and
nullable routes. A compact retained oracle compares all10,789 source vehicles
and22,699 lookup pages across NA/EU/JP. The native release audit agrees with all
pages and the current Python implementation hash. The authenticated HTTP test
exercises a model's label search followed by exact source selection, compares
the direct helper result, and rejects unknown IDs and changed source evidence.
Configuration dialogs and malformed/extra selectors remain blocked.

Checks pass399 Python tests,126 default backend checks and six explicitly run
prepared-source release checks. The latter also recheck the previous full
Toyota P5 arithmetic and native phone paths. A fresh120-call MCP stdio replay
checks cards, selected source profiles, discovery, invalid selectors and24 core
formula paths; all five compiled indexes stay unchanged. All48 cards,120 card
inputs,371 readiness inputs and3,402 context records have current source hashes.
Totals remain71 registered sources and62,293 core definitions, with86,125
references. No new metric definition, installed-ECU binding or physical test
is counted. A focused Python attempt hit a/tmp SQLite I/O error; the complete
workspace-TMPDIR rerun passes399 tests. Physical validation remains deferred to
live users and does not gate preparation.

See [retained verification](../artifacts/obd-catalog/toyota-vehicle-verification.json)
and [usage/limits](README.md#toyota-source-vehicle-and-route-discovery). VIN/probe
source-vehicle selection, P3/P4 wire/conversion semantics, Honda native numeric
access, broader selected-ECU acquisition, remaining named-card module coverage
and other OBD uses/firmware remain in the active goal.

## Toyota VIN11 source-candidate matching

The existing Toyota source now supplies bounded VIN-pattern candidates through
native AI/helper `diagnostics.toyota_vin` and offline MCP
`diagnostic_toyota_vin`. This upgrades an existing registered source; the source
family count remains 71. The source resolver at the
[pinned revision](https://github.com/kaikozlov/toyota-diagnostics/blob/6df0e24d5e696a33d5dd3acd27234ec26e12cb56/internal/diagnostic/resolver.go)
was downloaded again and matched the retained SHA-256. Its program was not run.
Our independent Python matcher uses 88-bit masks; Rust compares prefix bytes.
The local extraction reproduces the reviewed database and regional-part hashes.

| Region | Source rules | Target0 rows | Duplicate rows | Fixed prefixes incompatible with VIN syntax | Rows with exact source vehicle/category/route chain |
| --- | ---: | ---: | ---: | ---: | ---: |
| NA | 2,402 | 1,346 | 0 | 0 | 462 |
| EU | 4,621 | 4,400 | 7 | 31 | 216 |
| JP | 414 | 414 | 41 | 411 | 0 |

These row counts overlap and are not vehicle coverage. Type0 is never promoted
to a vehicle candidate. All matching rules retain source positions, duplicates,
flags, wildcard positions and missing targets/links. A set flag bit ignores the
corresponding position among the first 11 VIN bytes. Remaining serial bytes are
unused. Validation is uppercase 17-character VIN syntax only, without check-digit,
manufacturer or year validation; the supplied identity is not observed.

Our separate candidate gate requires every matched row to have an exact regional
source vehicle/install/category/route chain and one distinct source vehicle type.
All matches influence the gate, including rows outside the current 20-row page.
A unique source candidate does not establish installed engine/ECU, model year,
metric support, route access or health. Full VINs are not repeated in results;
ordinary tool/conversation history still applies. No adapter is opened.

The source has 6,995 rows from which allowed synthetic witnesses can be formed.
Each witness selects its original rule; one changed fixed position per witness
excludes that rule. Additional unfiltered queries produce 14,060 lookup pages
whose full canonical results agree between Python and native Rust. Among these
synthetic witnesses, 662 have unique source candidates, 16 have multiple source
candidates and 6,317 retain unresolved links. These are synthetic rule outcomes,
not real VIN success rates or compatible vehicle counts. The 442 remaining rows
have fixed prefix characters outside the source's accepted VIN syntax.

Validation passes 408 Python tests and 138 backend checks: 130 default checks plus
all 8 prepared-source checks run explicitly in release. Authenticated HTTP tests
exercise model invocation, direct helper equality, invalid paired selectors and
changed-source failure. One hundred actual MCP calls include 23 rejection cases;
default/owner tool inventories are 55/60. The compiled catalog adds one factual
VIN inventory reference, reaching 86,126 references with 62,293 core definitions.
All 48 named cards, 124 card-input hashes, 371 readiness inputs and 3,402 contexts
were rebuilt/rechecked. Six older Toyota cards link the source research without
year/engine bindings. Physical validation remains deferred to live users.

See [verification](../artifacts/obd-catalog/toyota-vin-verification.json),
[usage](README.md#toyota-vin-source-candidates) and
[reuse limits](NOTICE-Toyota-Catalog-Facts.txt). P3/P4 request placement, response
and conversion semantics, observed identity selection, other module/vehicle
coverage, broader phone acquisition and other OBD/firmware uses remain open.

## Retained standard identity (issue37)

The native phone-analysis tool and new owner-scoped
`diagnostic_capture_identity` helper interpret reviewed CAN and legacy
Service09 InfoTypes01–06. Counts, full headers, sequences, malformed/partial
evidence, VIN syntax/check digit, CALID, CVN and firmware prefix contracts stay
distinct. Exact historical Toyota CALID source matches retain independent
model/year claims and missing/shared/conflicting states. No vehicle/engine or
fitment is selected. [Runtime scope and verification](../docs/obd-standard-identity.md)
distinguish generated/source preparation from later physical validation.
