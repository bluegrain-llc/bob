## Fresh-checkout public test pack

Run `python3 -m diagnostics.source_pack prepare` from the repository root to
build and verify a small pinned public pack and all seven native query indexes
offline. `python3 -m diagnostics.source_pack status` prints its immutable root,
optional-source gaps and last refresh attempt. See the
[source-pack distribution and refresh contract](../docs/diagnostic-source-packs.md)
for version retention, licenses, private evidence boundaries and named US plans.

# Diagnostic catalog and AI tools

See [vehicle provisioning and storage isolation](../docs/vehicle-provisioning.md)
for server-supplied model choices, persistent individual cars, separate private
capture storage and migration from the previous shared directory.

This module builds an attributed diagnostic knowledge catalog for common US
vehicles from model year 2000 onward. It is a separate Python 3.10+ toolset,
using the standard library for runtime tools. Importing upstream YAML fixtures
also uses the optional pinned PyYAML dependency. GarageAid's Rust tool executor exposes
read-only catalog lookup when configured. Android provides explicit selected-ECU
reads through TCP, Classic SPP, the named CX BLE profile and selected FTDI USB
bridges, with separate owner upload. Stream, GATT and USB serial/permission
layers are simulator-tested; no physical dongle, coding, actuator or flash
operation has been verified.

Importing the historical Subaru PDF table uses the system Poppler tools
`pdftotext` and `pdftocairo`. Offline tools read the compiled SQLite facts and
do not require PDF tools or network access.

[RESEARCH.md](RESEARCH.md) summarizes the DiagZone extraction findings, adapter
differences, current evidence and remaining coverage gaps.

## Toyota VIN source candidates

Native AI/helper `diagnostics.toyota_vin` and offline MCP
`diagnostic_toyota_vin` narrow source vehicle candidates from a caller-supplied
VIN. All five fields are required:

```json
{"region":"NA","vin":"000BR00E030123456","category_id":1,"route_selector":33,"offset":0}
```

This example is synthetic, without a check-digit claim. `region` selects the
exact NA/EU/JP source namespace. `category_id` and `route_selector` must both
be null to search all source patterns, or both be exact source selectors.
They are not observed ECU identity. Follow `next_offset` for pages of 20 rows.
Candidate status uses all matches, including those beyond the current page.

The source compares only the first 11 VIN bytes, with each set flag bit ignoring
one prefix position. Serial suffixes are unused. Validation checks 17 uppercase
ASCII VIN characters, excluding I/O/Q and all zeros; it does not validate the
check digit, manufacturer or year. Results preserve source row order,
duplicates, wildcard positions, unknown flag bits and missing/zero targets.
The full supplied VIN is not repeated in results; ordinary tool history applies.

Our separate candidate gate requires a known regional source vehicle with an
exact installation/category/route chain for every matching row and a single
distinct target. `unique_source_vehicle_candidate` remains a source candidate;
engine, year, installed ECU, route access and sensor support are unestablished.
For its graph details, pass the source vehicle type into `toyota_vehicle`.
This tool makes no connection or programming request.

The 7,437 reviewed rows include 6,160 target0 placeholders, 48 duplicate rows and 442
fixed prefixes incompatible with the source's VIN alphabet. Only 678 rows have
an exact regional source chain. These are row counts, not supported vehicles.
The ignored local extraction is hash-pinned to the existing source database;
only a factual inventory is added to compiled references.

Prepare the existing base/P5/vehicle evidence first, then run:

```sh
python3.14 -m diagnostics.toyota_vin build-decisions
python3 -m diagnostics.toyota_vin_oracle
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release --manifest-path backend/Cargo.toml toyota_vin -- --ignored
```

Python3.14 is needed only for the one-time Zstandard extraction, not runtime
queries. The audit generates 6,995 allowed synthetic witnesses, their fixed-byte
mutations and unfiltered queries across 14,060 pages. The independent Rust and
Python implementations agree; upstream source programs and DLLs never run.
See [source reuse](NOTICE-Toyota-Catalog-Facts.txt) and
[verification](../artifacts/obd-catalog/toyota-vin-verification.json).

## Owner phone-reading analysis

Native AI and the authenticated helper can interpret a retained phone event
without an operator import:

```json
{"tool":"diagnostics.phone_analysis","arguments":{"capture_id":"FULL_64_CHARACTER_CAPTURE_ID","event_index":1,"message_offset":0}}
```

Get the capture ID and zero-based event index from `diagnostics.query` with
`operation="phone_captures"`. The server checks authorization, owner and raw-file
hash before interpretation. The tool accepts only these three selectors. It
opens no adapter connection and issues no vehicle commands. Configuration
dialogs cannot invoke it. Twenty replies or incomplete streams are returned per
page; use the returned next offset to continue.

CAN11/CAN29 ISO-TP and full-header legacy replies retain their individual ECU
addresses, raw bytes, errors and incomplete streams. Legacy checksum bytes are
retained but unchecked. For the 24 reviewed Service01 quantities, native Rust
checks the pinned source/license bytes, provenance and exact compiled definition
before applying the source arithmetic. Upstream programs and Python do not run
in the backend. The four source-review issues, original null policies and
unselected alternative arithmetic remain visible.

`interpretation` can contain an unselected numeric candidate. `selected_value`
requires an unambiguous complete reply and an earlier supported-PID bitmap
chain from the same capture, reported protocol and full ECU address. Future
bitmaps, another ECU's advertisement, duplicate requests/replies and incomplete
streams cannot authorize selection. For example, `410C1AF8` yields1726rpm when
that ECU's earlier bitmap advertises010C. Another ECU's zero-valued reply can
remain an unselected candidate. Source-null sentinels remain null.

Reported protocol, vehicle labels and ECU origin remain unverified. Selection
does not establish installed engine compatibility or vehicle health; source
ranges describe encodings. Analysis does not create a derived observation index
entry: the receipt stays `raw_pending_decode`. Ordinary conversation/tool history
still applies. Fault, readiness, identity and Service02 freeze-frame decoding
remain separate paths. Android conditionally acquires these 24 quantities for
one explicitly selected complete ECU response address. A capture's optional
`acquisition` claim preserves that selection, per-quantity status and event
references. Native analysis leaves replies from other ECUs and unfinished
quantity events unselected, while retaining their raw and formula candidates.

Operator verification uses synthetic local evidence and prepared source files:

```sh
python3 -m diagnostics.phone_analysis_oracle
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --manifest-path backend/Cargo.toml phone_analysis
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release --manifest-path backend/Cargo.toml native_phone_core_prepared_sources_match_python -- --ignored
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release --manifest-path backend/Cargo.toml phone_analysis_prepared_sources_reach_ai_and_helper_from_owner_upload -- --ignored
```

The source audit compares169 formula cases; generated fixtures also compare89
transport cases with the Python reference. Authenticated HTTP tests exercise
upload, AI invocation, direct helper invocation, owner isolation and changed raw
or source evidence. These are software checks, with physical validation deferred
to live user reports. See [source reuse](NOTICE-Standard-Core.txt) and
[retained verification](../artifacts/obd-catalog/phone-analysis-verification.json).

## Older Honda proprietary supplied-reply interpretation

The existing [ArduinoHondaOBD research lead](https://github.com/kerpz/ArduinoHondaOBD/tree/8e990713628a28197eda2bdf094662ca0c86b98a)
now supplies selected framing and arithmetic facts. Its author reports stock
P2T and chipped P30 ECUs and a pre2002 scope. Those reports identify no exact
US model/year/engine. This9600-baud proprietary reader and its private ELM
emulator are separate from HondaDiagnosticSuite's CAN/KWP/system-family data.
No equivalence with its55 HONDA systems is established.

The catalog adds47 references:17 channel definitions,18 emulator bit layouts,
11 source issues and one protocol record. The17 definitions include two
mutually exclusive RPM variants. The source's external voltage divider, AFR,
thermistor and fuel-pressure inputs are listed separately from ECU data.
The MY2000 Civic/CR-V cards link a research lead without assigning its requests
to their installed controllers. The MY2005 cards inherit no pre2002 claim.

Preparation requires no vehicle or upstream executable:

```sh
python3 -m diagnostics.honda_legacy fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
python3 -m diagnostics.coverage_cards build
```

`fetch` verifies five pinned files plus snapshot provenance, reproduces absent
files and refuses changed local evidence. The runtime MCP checks source hashes
and provenance on every call. Its new tools are:

```json
{"name":"diagnostic_honda_legacy_layout","arguments":{}}
{"name":"diagnostic_honda_legacy_reply","arguments":{"request_hex":"20050010CB","reply_hex":"00131AF82A00000000000000000000000000B1","rpm_variant":"source_obd2"}}
```

The second example is synthetic: it produces source candidates1726rpm and
42km/h. Select `source_obd1` or `source_obd2` explicitly; these labels select
source arithmetic and do not detect the car's protocol. Input is one exact
five-byte read request and one reply, without echo or transport text. Only
the four reviewed16-byte rows00/10/20/30 are accepted. Full reply header,
declared length and checksum are checked; upstream checked only the checksum.
The reply echoes neither row nor ECU identity, so request association remains
a caller claim even when the checksum passes. Initialization bytes/timing are
source metadata; this implementation does not transmit them or validate timing.

Every result preserves raw bytes, equations, units, provenance and source
issues. Source integer trim arithmetic yields only−100 or0; no corrected
formula replaces it. Unsupported AVR signed16 intermediates/results and the
unitless knock channel remain held. The two source variants round and scale
some quantities differently. This implementation selects uni2 and applies
independent decimal equations with explicit source integer steps; it does not
claim AVR floating-point/compiler agreement or vehicle health.

The18 CSV layouts use private emulator commands21AA/22AA/24AA and responses
starting60. They do not describe ordinary ECU service21/22/24 behavior, and
some mappings conflict with uni2's discrete accesses. The source parser also
does not implement arbitrary letter-first hex addresses correctly. These
commands are excluded from the supplied-reply tool, along with reset, DTC,
actuator and programming operations. Generic ELM vehicle access is unestablished.

Native AI/helper can query the compiled references with
`diagnostics.query(operation="references", query="honda-legacy:protocol",
dataset="", year="")`, or select an exact key such as
`honda-legacy:short_term_fuel_trim`. Native reference lookup does not recheck
source files. Native `diagnostics.honda_read` now interprets the four reviewed
rows over supplied request/reply bytes and an explicit source RPM variant,
or reads an owner capture submitted through the separate authenticated upload
API. It uses the bundled factual review without opening ignored originals.
See [Honda checkpoint preparation](HONDA-CHECKPOINTS.md) for native arguments,
arithmetic/provenance limits and retained holds. Raw9600-baud phone acquisition
and automatic observation import remain unimplemented.

See [reuse and interpretation limits](NOTICE-Honda-Legacy-Facts.txt),
[reviewed facts](honda-legacy-reviews.json) and the
[retained verification](../artifacts/obd-catalog/honda-legacy-verification.json).

## Toyota source vehicle and route discovery

Native AI/helper `diagnostics.toyota_vehicle` and offline MCP
`diagnostic_toyota_vehicle` now expose the same bounded source lookup. It
connects source vehicle types to ordered installation sets, exact regional ECU
categories and route descriptors. This makes the existing layout/DID tools
discoverable without choosing an arbitrary category number.

The pinned source contains10,789 vehicle records:6,057 EU,1,868 JP and2,864 NA.
These are source variants, with no established model-year or engine mapping.
The exact NA labels `Camry`, `Corolla` and `Rav4` have176,154 and92 rows;
hybrid/other labels remain separate. Substring search for `Camry` also includes
35 `Camry HV` rows, so211 results is a source record count, not211 cars or years.

Prepare the existing base/P5 snapshot first, then the four additional evidence
files. The first command needs Python3.14 only for source membership extraction:

```sh
python3.14 -m diagnostics.toyota_did fetch
python3 -m diagnostics.toyota_vehicle fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
python3 -m diagnostics.coverage_cards build
```

`toyota_vehicle fetch` downloads only the additional vehicle-index/test evidence;
it checks the already prepared base/P5 snapshot and refuses changed files. No
upstream Go, DLL, vehicle connection or diagnostic session runs.

All five tool arguments are required, including explicit null:

```json
{"tool":"diagnostics.toyota_vehicle","arguments":{"operation":"vehicles","region":"NA","query":"Camry","vehicle_type":null,"offset":0}}
{"tool":"diagnostics.toyota_vehicle","arguments":{"operation":"connections","region":"NA","query":"","vehicle_type":10042,"offset":0}}
```

For MCP use `name="diagnostic_toyota_vehicle"` and the same argument object.
`vehicles` searches a literal label substring, with `vehicle_type=null`.
`connections` requires an exact source vehicle type and empty query. Both page
20 entries; follow `next_offset`. Region is exact and never falls back. Source
vehicle type10042 is one source Camry variant and is not model year10042,2000
or2005. It links category1/Engine_P3 in that source. The source has not identified
this variant with the engine or ECU installed in the user's car.

Every call verifies the source database, base/P5 evidence, membership/provenance
and additional vehicle-index pins. Search and connection lookup preserve
source ordering, repeated installation sets and connections. Missing owners,
categories and route descriptors remain explicit. Count/order contradictions
fail instead of silently dropping entries. `has_route=false` never adopts a
route from another record. Raw address fields and nullable physical addresses
remain distinct: the sample's `request_address=16` has unrecovered transport
controller semantics and no established physical request/response address.
It must not become an ELM/CAN address or a guessed service/session recipe.

The query establishes no installed ECU, bitrate, adapter capability, sensor
support or healthy assessment, and issues no requests. VIN/probe selection,
P3/P4 wire/conversion gaps and source-specific CAN-FD/DoIP/unrecovered transport
families remain separate work. Once a source category is selected explicitly,
the separate Toyota layout/DID tools retain their own membership and decoder
gates. The six older Toyota cards link selected source examples for research;
no example is assigned to their model year or engine.

Generated fixtures compare12 native/Python results, including cross-region
owners, duplicate sets, paging, missing routes and nullable addresses. The
retained-source audit compares all10,789 vehicle records and22,699 pages. An
authenticated release HTTP test exercises model search, exact source selection,
helper equality, unknown IDs and changed evidence. These checks establish
software/source agreement, with physical validation deferred to live users.

```sh
python3 -m diagnostics.toyota_vehicle_oracle
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release --manifest-path backend/Cargo.toml vehicle_prepared_source_pages_match_python -- --ignored --nocapture
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release --manifest-path backend/Cargo.toml toyota_vehicle_prepared_search_and_connections_reach_ai_and_helper -- --ignored
```

See [reviewed source selections](toyota-vehicle-reviews.json), the existing
[reuse limits](NOTICE-Toyota-Catalog-Facts.txt) and
[retained verification](../artifacts/obd-catalog/toyota-vehicle-verification.json).

## Older Toyota local source-layout browser

The pinned [Toyota diagnostics project](https://github.com/kaikozlov/toyota-diagnostics)
supplies local source-layout research. The catalog stores 52,638 distinct older
layout definitions through 79,879 source entry IDs. Those are metadata records,
not prepared measurements or supported cars. Its 2,136 ECU-category rows per
region repeat source families across NA/EU/JP and do not establish US fitment.
Nine new unit tests cover exact membership, integrity, bounded lookup and
reproducible preparation. Source code and vehicle interfaces never execute.

Operator preparation, independent of any vehicle:

```sh
# One-time Zstandard membership extraction requires Python3.14.
# Runtime queries remain compatible with Python3.10+ and have no new dependency.
python3.14 -m diagnostics.toyota_catalog fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
python3 -m diagnostics.coverage_cards build
```

`fetch` checks pinned files before publication and refuses changed local files;
it downloads the approximately345MB catalog only when absent. The source
release, LFS digest and numeric membership digest are fixed in
[toyota-catalog-reviews.json](toyota-catalog-reviews.json). Source and index stay
local. Rebuilding just the membership file uses `build-memberships` instead.

The offline MCP lookup accepts an exact source region/category and optional
entry ID, or a bounded label search:

```json
{"name":"diagnostic_toyota_legacy_signals","arguments":{"region":"NA","category_id":1,"entry_id":147,"limit":1}}
```

This source entry describes AT-fluid-temperature metadata in `Engine_P3.ddb`:
source PID180 (`B4`), bits0..15, physical coefficients1/250 with offset−40 and
a Celsius unit. **It does not establish request01B4.** The tool keeps
`wire_request`, `source_service_binding`, `bit_order`, `conversion_execution`
and `value` null. Support, exception and dynamic-field metadata are retained
for subsequent review. A different Toyota2182 conversion is not replaced by a
same-name match. Source display ranges are not healthy thresholds.

Native AI/helper `diagnostics.query` can read
`toyota_catalog_inventory_reference` and four selected
`toyota_legacy_signal_reference` facts. The broader local layout search is
MCP-only. All six older Toyota cards link this research source without assigning
a record to their year/engine. This browser exposes metadata; the separate
[P3/P4 supplied-response interpreter](../docs/toyota-legacy-preparation.md)
now prepares exact source frames and numeric recipes without installed fitment. See [reuse limits](NOTICE-Toyota-Catalog-Facts.txt).

## Toyota P5 supplied-DID calculation

A separate lane reviews the same project's P5 reader and integer arithmetic.
It uses exact source region/category, DID group membership and signal definition
ID. The source reader sends Service22 with the **group DID** and checks its
echo. A definition's `alternate_did` is not substituted into that request.
P3/P4 legacy metadata above does not inherit these rules.

```sh
# Also fetches the base catalog when absent; never runs upstream programs.
python3.14 -m diagnostics.toyota_did fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
python3 -m diagnostics.coverage_cards build
```

Search and supplied-response calculation use two offline MCP tools:

```json
{"name":"diagnostic_toyota_did_signals","arguments":{"region":"NA","category_id":395,"did":4289,"query":"Transmission","limit":5}}
{"name":"diagnostic_toyota_did_signal","arguments":{"region":"NA","category_id":395,"did":4289,"definition_id":3625,"protocol":6,"application_response":"6210C17800"}}
```

Native AI and authenticated helper `/v1/tools` also expose
`diagnostics.toyota_did`. It uses the same prepared local source files as MCP,
checks their hashes against the compiled reviews on each call and executes
independent Rust arithmetic. It needs no Python process or source executable.
Both operations return a `results` array; decode returns one interpretation.
All nine fields are present in model tool calls; unused fields are null:

```json
{"operation":"search","region":"NA","category_id":395,"did":4289,"definition_id":null,"protocol":null,"application_response":null,"query":"Transmission","limit":5}
{"operation":"decode","region":"NA","category_id":395,"did":4289,"definition_id":3625,"protocol":6,"application_response":"6210C17800","query":null,"limit":null}
```

This tool is unavailable during configuration dialogs. Missing/changed evidence
produces an explicit unavailable error; it does not fall back to unchecked
compiled descriptors. The result remains a supplied-byte candidate and is not
automatically saved as an owner measurement. Run the backend release build for
large-catalog use; unoptimized debug hashing can exceed short test deadlines.
Exact raw/converted integers and `value_decimal` retain precision; clients
using floating-point JSON numbers should use the decimal string for display.

This **synthetic** MG source example returns `80.0` degC. DID4289 is10C1;
the alternate value30C1 is retained as metadata. Input is one complete,
reassembled application response including62 and the DID echo, without ELM
text, CAN headers or ISO-TP framing. The caller supplies an ELM protocol number;
only CAN protocols6–9 are admitted by this review. That argument does not
verify a real adapter or ECU.

The reviewed P5 calculation uses inclusive MSB0 fields, two's-complement signed
values when specified, integer division toward zero, then offset and decimal
placement. It retains an exact decimal string. State mappings, absent units,
invalid coefficients, short data, ambiguous membership, negative/pending replies
and P6 decoders return explicit holds. They never become zero measurements.

The local membership inventory has703 region/category bindings and326 distinct
sets, referencing25,967 P5 and42,213 P6 definitions. These are source records,
not prepared sensors or supported cars. Native AI/helper references expose an
independent inventory and four selected P5 descriptors; broader local search
and calculation use MCP or `diagnostics.toyota_did`. No route/session, installed ECU, model year,
native-DLL equivalence, healthy assessment or automatic acquisition is established.
The Toyota cards now link separate P3/P4 supplied-response recipes; their
installed engine/ECU and acquisition bindings remain open. See
[review policy](toyota-did-reviews.json) and [reuse limits](NOTICE-Toyota-Catalog-Facts.txt).

The default backend tests use generated source fixtures. Two additional source
checks require the ignored prepared catalog and are run explicitly:

```sh
python3 -m diagnostics.toyota_native_oracle
cargo test --release --manifest-path backend/Cargo.toml --lib \
  toyota_native_prepared_catalog -- --ignored --nocapture
mkdir -p artifacts/obd-catalog/test-tmp
TMPDIR="$PWD/artifacts/obd-catalog/test-tmp" cargo test --release \
  --manifest-path backend/Cargo.toml --test pipeline \
  toyota_native_prepared_source_calculation -- --ignored
```

The oracle contains two artificial byte patterns per source definition, not
vehicle captures. The native audit compares all136,360 probes and703 source
category queries. The HTTP test verifies the same calculation through the AI
turn and authenticated helper endpoint, including explicit holds and changed
source evidence. Temporary test copies and audit output stay ignored locally.

## Source registry and scope

[sources.json](sources.json) registers source families: vehicle scope,
information types, extraction method, reuse status, inspected commits and limits.
This includes OBDb, opendbc, OVMS, AndrOBD, python-OBD, RomRaider, NefMoto,
VW_Flash, FORScan, Car Scanner, OBD Fusion and official service/API sources.
PCM Hammer adds older-GM logger data; its mostly restricted on-ECU kernels have
not been imported or integrated. A malformed legacy OS-specific XML file is
recorded in the reference rejection report.
ChryslerScanner adds historical CCD/SCI message tables and module-specific fault
descriptions. Independently expressed CCD scales are bound to the inspected
source hash. The current repository lacks most GUI source; the registry pins
the 2021 revision used for these definitions. A separate old-Prius Torque list
is registered as an excluded lead because its reuse license is unresolved.
Bundled RomRaider definitions are resolved into exact US ECU-ID profiles.
FreeSSM adds a separately registered protocol reference. The separate
RomRaider/SubaruDefs repository remains excluded from the usable catalog because
its inspected files did not provide a clear reuse grant.
DOE/EPA adds US test-vehicle configurations and official fuel/energy references,
including older models with missing enhanced-OBD definitions. Configuration
records retain engine, transmission and fuel labels without inferring ECU
compatibility. The full government snapshot is retained; the searchable import
selects exact priority-name labels only. Heavy-duty vehicles and unmatched labels
remain gaps. A dated government snapshot is not an immutable upstream release.
Pinned OBDb generation YAML adds date claims; it does not establish US model
years, engines or ECU compatibility. Selected Toyota USA product facts and a
Ford Pro VIN guide supply independently reviewed identity facts and conflicts.
Only the reviewed 2025 Camry and 2004 F150/Heritage cases are currently indexed.
Reference-only, subscription-only and unclear-license sources are explicitly
distinguished from imported data. Public availability does not establish a
redistribution license.

[scope.json](scope.json) contains the current 126-nameplate US priority list and
the 2000–2026 year scope, including common discontinued cars. It is a working
priority list, not a statistically weighted census of the US vehicle fleet.
Related hybrid/EV and make-level datasets are supplemental. They do not establish
compatibility with another nameplate or powertrain automatically.

Coverage keeps data preparation separate from live evidence:

- **Source present:** a nonempty licensed snapshot exists for a target nameplate.
- **Data prepared:** attributed requests, supported decoding, quantity metadata,
  recorded-year examples and source review checks pass. Physical validation and
  the current acquisition driver do not gate this measure.
- **Complete catalog coverage:** reviewed year/generation/ECU applicability and
  metric/module scope across the target inventory. Source documentation can
  establish scope; a nameplate match or one prepared metric is insufficient.
- **Vehicle verified:** actual responses from the specified vehicle/ECU have been
  independently checked against a trusted reading.

The requested 80% target applies to catalog readiness. Imported row counts and
nameplate presence do not prove this target. Live connections and user problem
reports will supply later validation; physical tests are not a prerequisite for
preparing or expanding the catalog. Absent year filters mean unknown
applicability, not support for all years since 2000. Encoding min/max values do
not establish healthy operating limits. Source debug flags are retained.

## Reproduce and inspect

Run from the repository root:

```sh
# Network: fetch immutable OBDb snapshots for the selected scope.
python3 -m diagnostics.catalog fetch

# Optional data dependency: generation YAML and response fixtures.
python3 -m pip install -r diagnostics/requirements-data.txt
python3 -m diagnostics.applicability fetch

# Network: reproduce the other pinned references, then index them.
python3 -m diagnostics.references fetch
python3 -m diagnostics.fleet fetch

# Offline: rebuild from snapshots, inspect coverage, search.
python3 -m diagnostics.catalog build
python3 -m diagnostics.catalog status
python3 -m diagnostics.catalog search 'transmission temperature' --dataset Toyota-Camry
python3 -m diagnostics.references index
python3 -m unittest diagnostics.test_diagnostics diagnostics.test_elm -v
python3 -m unittest diagnostics.test_ssm diagnostics.test_gm -v
python3 -m unittest diagnostics.test_chrysler -v
python3 -m unittest diagnostics.test_firmware -v
python3 -m unittest diagnostics.test_applicability -v
python3 -m unittest diagnostics.test_identity -v
python3 -m unittest diagnostics.test_gm_identity -v

# Optional: upstream model-year response evidence, not physical testing here.
python3 -m diagnostics.fixtures fetch
python3 -m diagnostics.fixtures audit
python3 -m diagnostics.fixtures metadata-audit
python3 -m diagnostics.plans build
python3 -m diagnostics.fleet inventory
python3 -m diagnostics.applicability build
python3 -m diagnostics.applicability context Ford-F-150 2004
python3 -m diagnostics.plans search Toyota-Camry 2015 transmission
python3 -m unittest diagnostics.test_fixtures -v
```

Replay results now retain an exact formula digest, including standard SAE
definitions. After updating the decoder or catalog snapshots, rerun
`diagnostics.fixtures audit` before `diagnostics.plans build`. Older results
without a digest are rejected instead of being attributed to a changed formula.

The separate historical Subaru calibration-package import is reproducible:

```sh
python3 -m diagnostics.subaru_calibrations fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m unittest diagnostics.test_subaru_calibrations -v
```

Selected historical Toyota calibration IDs are imported separately:

```sh
python3 -m diagnostics.toyota_calibrations fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m unittest diagnostics.test_calibration_info -v
```

Generated snapshots, source notices, hashes, per-dataset registry, SQLite indexes,
reference JSONL and reports live under ignored `artifacts/obd-catalog/`. Python
code and curated scope/registry live in this module. `--root` selects a
different artifact directory. OBDb fetch reuses complete hash-verified cached
snapshots; it does not silently refresh them to a newer upstream commit. Failed
fetches remain in the generated registry. Builds verify snapshot hashes.

The OBDb catalog retains full source requests, signal formats and ECU hints.
Synthetics are stored separately and never evaluated. Unreasonable or unsupported
decoding layouts carry `decoder_issue`. Reference records retain their own types:
CAN broadcast definitions, DTC descriptions, Subaru SSM parameters and EV poll
references are not interchangeable. DOE/EPA records use the separate
`us_test_vehicle_configuration` reference type; `fleet-inventory.json` identifies
listed years with missing replay candidates without counting them as ready.
Raw DBC files retain comments, enumerations,
includes and multiplexing that the searchable index does not resolve.

## AI access

Start the offline stdio MCP server:

```sh
python3 -m diagnostics.mcp
```

Example MCP client configuration, with the working directory set to this repo:

```json
{
  "mcpServers": {
    "garageaid-diagnostics": {
      "command": "python3",
      "args": ["-m", "diagnostics.mcp"],
      "cwd": "/absolute/path/to/this/repository"
    }
  }
}
```

Client configuration formats differ; this example is not installed into any
client automatically. The server exposes status, registered sources, measurement
and reference search, supplied-payload decoding, supported-PID bitmap decoding,
battery summaries, signed energy integration, before/after DTC comparison,
bounded firmware-file inspection and a feature inventory. It has no vehicle connection.

`diagnostic_vehicle_context(dataset, year)` displays generation date candidates,
year-specific DOE/EPA configurations, primary-source reviews and replay counts.
Its shared nameplate/year grouping does not bind a metric to an engine or ECU.
It also includes typed `manufacturer_calibration_references` from the registered
historical Subaru package table and selected Toyota calibration bulletin.
The Subaru package numbers and Toyota ECU calibration IDs are different kinds
of identifier. Neither reference type verifies installed software or binds a metric.
It flags overlapping/open-ended source ranges and a known primary-source
contradiction for the US 2025 Camry. Reviews apply only to their specified year;
the contradiction is bound to the inspected generation-file hash and pointer.
The 2004 Ford guide identifies parallel F150 and Heritage series, so an overlap
cannot simply be resolved by choosing the newest generation. Engine descriptions
in generation prose are retained as source text and are not parsed into fitment.

`applicability build` materializes the same context in `vehicle-context.sqlite3`
for GarageAid's `diagnostics.query` operation `context`, with exact `dataset` and
`year`. Rebuild after reference or read-plan changes. It records both input
database hashes and audits all 3,402 priority nameplate/year slots. This includes
empty source slots, not a claim that all those vehicles existed. The audit
prioritizes older US source gaps and reports overlaps, missing generation
claims and primary-source contradictions. It adds no catalog-ready targets.
The ordinary tool returns at most 100 EPA configurations per context and marks
truncation; the MCP caller can choose a smaller limit. Neither tool connects to
a vehicle. Deploy the built context index with the other configured indexes;
no running server has been changed automatically.

`diagnostic_ecu_identity(brand, observations)` compares supplied firmware evidence
with the pinned opendbc table. Each observation contains `ecu` (the source role,
such as `engine`), integer `address`, optional integer `subaddress`, and
`version_hex` with no separators. `brand` is the upstream namespace: for example
`honda` also includes Acura, `hyundai` includes Kia/Genesis and `toyota` includes
Lexus. The 12 imported namespaces contain 5,544 firmware records across 230
fingerprint platforms in 11 namespaces. GM's firmware table is empty; its
platform/query references do not fill that gap.

Firmware bytes must be the final application response **after the expected
response prefix of the source query is removed**, matching upstream
`IsoTpParallelQuery`. Preserve count/format bytes, NUL padding and every other
byte. This matcher does not validate acquisition or guess prefixes. Inputs from
different query formats for the same ECU must be submitted separately. It does
not trim text, guess ECU roles, infer receive IDs or match another subaddress.

A shared ECU response can identify multiple source platforms; one source radar
signature matches 14 Toyota/Lexus platforms. Additional ECU observations may
contradict some candidates, while identities absent from a platform's source
table remain unknown. Unobserved source ECUs are shown as missing evidence,
without assuming they are installed or required on every variant. Even one
remaining candidate does not establish verified vehicle identity, metric
support, firmware interchangeability or programming readiness. This independent
matcher does not implement upstream essential-ECU, fuzzy, VIN or driving-support
rules. No live query, diagnostic session or write occurs.

The separate `ecu_firmware_fingerprint`, `ecu_fingerprint_platform` and
`ecu_identity_query_reference` types are searchable through MCP and GarageAid's native
reference lookup. Query references retain symbolic requests, expected prefixes,
buses, multiplexing and session configuration for further inspection; expressions
are not evaluated or dispatched. The matcher itself is currently an offline MCP/
Python feature. GarageAid's context lookup includes platform references only where an
explicit source model label and year match; it still reports missing ECU/metric
binding and unverified market applicability. Platform initializer/inheritance
effects and footnotes require review. The source archive, extracted files,
hashes, MIT notice and per-brand counts remain in the evidence directory.
Source query bus numbers are logical adapter buses; they do not establish which
vehicle connector pins or harnesses provide access. Some source configurations
include diagnostic sessions, tester-present messages, multiplexing changes or
CAN FD platforms. The current TCP ELM reader does not execute these recipes;
firmware-reference availability does not prove a generic dongle can acquire it.

`diagnostic_decode_elm` decodes a supplied header-bearing ELM capture. It keeps
ECUs separate and reports incomplete ISO-TP sequences, negative responses and
messages that do not match the request. `diagnostic_year_evidence` exposes the
upstream fixture replay results for one vehicle dataset and model year. Passing
cases demonstrate agreement with upstream examples, not all engines in a year
or a verified physical car here.

`diagnostic_read_plans` searches compiled candidates for a dataset and year.
Each candidate retains the source request and decoder, transmit/receive
IDs when specified, positive and negative support reports, replay counts and adapter gaps.
Exact command qualifiers distinguish timeout, forced flow control and year
filters. Explicit extended address bytes are preserved. A receive ID observed
in a fixture is recorded separately; it does not fill an omitted source receive
ID automatically. Diagnostic sessions and unknown qualifiers remain unsupported
in replay. A capture's identifier width does not establish bus
bitrate. Null-only examples and source debug flags remain visible. These plans
do not execute automatically or count as nameplate-wide catalog readiness.

The year evidence importer retains immutable-commit paths and hashes for source
YAML. It reads hex strings without YAML numeric coercion. Generic mode-01 cases
explicitly identify use of the separate SAEJ1979 formula dataset; enhanced cases
require the vehicle definition. Mixed/unsupported addressing and decoder
disagreements stay visible instead of being counted as passing coverage.

## GarageAid backend access

Set `GARAGEAID_DIAGNOSTICS_ROOT` to the absolute artifact directory when starting the
backend, for example `/path/to/bob/artifacts/obd-catalog`. This is server-owned
configuration; model arguments cannot select paths or SQL. No Python process is
required for runtime lookup. Build/import the data before enabling the tool.

The native `diagnostics.query` tool supports `status`, `sources`, `metrics`,
`plans`, `evidence` and `references`. Its four string arguments are `operation`,
`query`, `dataset` and `year`; use empty strings for irrelevant fields. Plans and
evidence require an exact dataset/year; raw metrics reject a year because they
have not established year applicability. Results are limited to ten; query words
narrow the result. All databases open read-only. With no configured root the
tool returns `available:false`; a missing/corrupt index returns an error.

The tool uses GarageAid's existing AI tool loop and authenticated `/v1/tools` endpoint,
including device-selection and revision checks. It is unavailable in a
configuration dialog. Example arguments for either caller:

```json
{"operation":"plans","query":"transmission","dataset":"Toyota-Camry","year":"2015"}
```

This implementation does not install a new backend binary or change a running
server's environment. Preserve upstream licenses/notices with deployed indexes.

## Manufacturer monitor references

[ford-obd-reviews.json](ford-obd-reviews.json) records selected factual extracts
from Ford's public OBD operation summaries. The reviewed scope is MY 2000 and
MY 2004 gasoline systems: 33 monitor references, including 16 reviewed numeric
conversions, plus three MY 2004 Focus/Ranger 2.3L system facts. These references
are searchable through MCP and GarageAid's native reference lookup. Exact-year facts
also appear in `manufacturer_monitor_references` in vehicle context. The Focus
secondary-air fact retains its PZEV qualifier; the Ranger thermostat example
does not establish every 2.3L Ranger calibration.

`diagnostic_ford_monitor_values` inspects an exact model year and ID pair.
`j1850_tid_cid` interprets `id_a`/`id_b` as TID/CID; `can_mid_tid` uses MID/TID.
CAN references retain their own namespace and do not inherit J1850 factors.
The optional `raw_values` array contains already-extracted unsigned 16-bit
numeric fields, preserving caller order. It does not accept bus packets.

For example:

```json
{"year":2000,"layout":"j1850_tid_cid","id_a":"4A","id_b":"30","raw_values":[65535]}
```

The source's old `4A/30` rule treats `65535` as signed `-1`, yielding
`-0.0078 inH2O`. Its replacement `49/30` rule uses offset binary, yielding
`255.5826 inH2O` from the same unsigned input. The source explicitly ties this
replacement to newer MY 2000 software; model year alone cannot select it.
No limit direction, pass/fail, completion status or healthy assessment is inferred.

Two source issues remain blocked: a hose-test table identifies TID `43` while its
conversion footnote names `45`, and a duty-cycle factor has an unresolved
percent/fraction convention. CAN unit/scaling-ID parsing is also unimplemented.
Queries without values return those attributed issues; conversion attempts fail.
Repeated maximum/minimum rows do not establish roles for supplied values.

Review evidence uses the publisher PDF text returned by web retrieval. Direct
downloads from both official hosts returned HTTP 403, so the stored hash binds
extracted text rather than original PDF bytes or images. The MY 2000 title is
retained despite a 2007 revision header and deletion artifacts; the MY 2004
header year is truncated. No date is reconstructed. The application bundles
independently expressed facts and numerical rules, not PDF text or diagrams.
No Mode 06 acquisition, physical vehicle validation or broader year/engine
coverage is established by these selected references.

## CAN Mode 06 monitor results

`diagnostic_decode_can_monitor` accepts one CAN application response with its
`46` service byte retained, or ELM `ATH1` text. Supply exactly one of `payload`
or `text`, with `protocol` 6–9. `requested_mid` is an optional numeric byte;
the decoder checks it against every returned record. Framing and address bytes
belong only in `text`; an already-reassembled `payload` excludes them.

```json
{"protocol":6,"requested_mid":1,"payload":"4601010B01F4000003E8"}
```

This synthetic record has MID `01`, TID `01`, unit/scaling ID `0B`, value
`0.5 volt`, minimum `0` and maximum `1 volt`. Each test record supplies its own
unit ID, so a Ford J1850 conversion is never transferred to a CAN record.
The decoder reports numeric inclusion within the returned bounds, while leaving
test completion and vehicle health unestablished. Zero values or an in-range
comparison do not prove a monitor ran or a repair succeeded.

Availability MIDs `00/20/40/60/80/A0/C0/E0` use five-byte bitmap records;
test records use nine bytes including MID, TID, unit ID and three two-byte fields.
The eight availability IDs are independently checked against AUTOSAR DCM
R24-11 section 7.4.3.7. Unsupported units retain raw fields. Duplicate MID/TID
records remain separate, inverted numeric limits remain flagged, and partial
records fail instead of being truncated. ELM input retains separate ECU
responses and incomplete ISO-TP streams; extended addressing requires an
explicit `receive_extension` byte.

The catalog imports 92 unit/scaling definitions from pinned python-OBD and
compares available coefficients with pinned Scapy. Ninety numeric rules are
enabled. ID `20` has a source precision conflict and remains blocked. Boolean
ID `2E` accepts only the agreed encodings `0` and `1`; other raw values remain
unresolved. Literal tables are inspected with AST parsing, without importing
upstream modules or evaluating source functions/lambdas. Source monitor/test
labels remain references rather than a verified current standard revision or
engine-specific interpretation. Attribution and distribution requirements are
in [NOTICE-CAN-Monitor-Sources.txt](NOTICE-CAN-Monitor-Sources.txt).

An explicit TCP ELM read can request one MID on a detected CAN connection:

```sh
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 --request 0601
```

The CLI returns reassembled application bytes and ECU addresses. Pass each
response's `payload` to the AI decoder or supply its original ELM text.
`0600` requests the first supported-MID bitmap. Legacy protocol numbers 1–5
are rejected before the monitor request is sent. The reader and decoder have
software/stream tests; no physical adapter or vehicle has been validated.

## CAN software observations and historical Toyota references

`diagnostic_decode_can_calibration` accepts a complete application `payload`
or ATH1 ELM `text`, with CAN `protocol` 6–9 and optional `requested_pid` 4/6.
PID `0904` supplies calibration IDs (16 bytes each); `0906` supplies opaque
four-byte calibration verification numbers (CVNs). The source layout has a
record-count byte; truncated records and extra tail bytes are rejected.
Raw bytes, order, duplicates, case and spaces remain visible. Only trailing
NUL bytes are excluded from CALID display; embedded/leading NUL or nonprintable
identifiers remain raw. CVNs do not prove authenticity. Separate ECU replies
and incomplete streams stay separate; no CALID/CVN pairing is inferred.
Legacy Mode 09 sequencing and VIN/ECU-name decoding are outside this codec.

The existing explicit TCP ELM reader can request `--request 0904` or
`--request 0906`. Pass each returned application payload to the decoder, or
supply its original capture. Stream tests cover the full CLI handshake and
positive, negative, incomplete and no-data replies; physical testing is zero.
The generic dongle must actually support the vehicle's CAN protocol and
multi-frame responses. Successful reading does not establish programming support.

`diagnostic_match_toyota_calibration` compares IDs supplied from **one ECU**
with eight source configurations from Toyota T-SB-0247-12 Rev1 (2013-09-05):
2013 Avalon/Sienna and 2012–2013 Camry/Venza, all 2GR-FE. For example:

```json
{
  "dataset": "Toyota-Camry", "year": 2012,
  "calibration_ids": ["30677000"], "engine": "2GR-FE",
  "drivetrain": "2WD", "dtcs": ["P219A"]
}
```

This matches a previous ID in that historical revision. Optional engine and
drivetrain filters compare exact source text. Unknown IDs and duplicate
observations remain visible. IDs are never normalized through integers,
prefix matching, case folding or trimming spaces. If other DTCs are supplied,
the tool reports that the bulletin's DTC condition is not met. Missing DTCs
are distinguished from an empty supplied list. Passing that one condition
does not determine update eligibility, ECU identity or a repair diagnosis.
The two Camry previous IDs are alternatives; mixing old/new observations
does not establish a coherent installed software identity.

`manufacturer_calibration_transition_reference` records retain PDF/review
hashes, source page/row, engine, years and drivetrain. Seventeen distinct IDs
are indexed; the four matching priority nameplate/year contexts bring combined
Subaru/Toyota context enrichment to 63. Venza remains a supplemental reference.
"New" means new in the source revision, without a latest/current claim.
The bulletin requires Techstream or an approved J2534 interface for updating;
no firmware, flash procedure or generic-ELM programming is implemented.

These two codecs/matchers are offline MCP tools. GarageAid's existing native
`diagnostics.query` exposes their typed source references and materialized
vehicle contexts; native matching/decoding is not added or deployed here.

## Retaining vehicle and ECU observations

`diagnostics.captures` retains the exact input JSON bytes under their SHA-256
identity, with a separate SQLite summary index. A bundle has supplied vehicle
reference/dataset/year, optional engine/drivetrain, adapter description, origin,
owner and up to 64 timestamped ATH1 events. The input limit is 1 MiB. Each event
keeps the original request/text, protocol and optional explicit CAN addresses.
ECU replies, incomplete streams, mismatched/negative replies and malformed
CALID record issues remain distinct. Clock reversals are retained and flagged;
event order is never reconstructed by sorting timestamps. Legacy captures
retain their unverified checksum status. No legacy Mode 09 interpretation is
inferred from the CAN calibration codec.

The bundled example is generated evidence, explicitly marked `simulator`:

```sh
python3 -m diagnostics.captures import diagnostics/examples/capture.json
python3 -m diagnostics.captures search --owner local
python3 -m diagnostics.captures inspect CAPTURE_SHA256 --owner local --event-index 2
python3 -m diagnostics.mcp --capture-owner local
```

The opt-in MCP tools `diagnostic_capture_search` and `diagnostic_capture_event`
use only the server's configured owner. They recheck raw hashes and index
agreement; callers cannot supply another owner. Without `--capture-owner`,
these tools are absent: the default offline inventory is 39, or 44 with
capture lookup, standard-profile audit and attributed metric decoding enabled. Import is an operator
CLI action, not an AI write tool.
Event detail pages complete replies and incomplete streams in groups of 20;
use the returned `next_message_offset` as `message_offset` for the next page.
The original raw text remains available in the selected event. Summaries carry
explicitly truncated previews: at most eight events, four replies/incomplete
streams per event, four calibration records per reply and 128 payload/signal
bytes per reply. Full detail remains available through the paged event tool.
Repeated imports of identical bytes reuse one ID. Different contents remain
separate, even with the same claimed vehicle reference. Raw files are published
before the index transaction, so a failed index write can be recovered by
re-importing the retained bytes. Neither raw files nor a corrupt identity are
silently overwritten. Raw files and the index have owner-only file permissions.

The explicit TCP ELM reader can save its selected request with `--save-capture`,
`--vehicle-ref`, `--dataset` and `--year`. Optional `--engine`/`--drivetrain` are
claims, without automatic VIN/ECU validation. `--capture-calibrations` adds CAN
`0904`/`0906` reads before the selected measurement, avoiding a duplicate of
that selected request, and retains the observations in one bundle. It requires
`--save-capture` and a detected CAN protocol. Replies from different ECUs stay
separate; capture membership does not establish a CALID/CVN pair. Example:

```sh
python3 -m diagnostics.elm --host ADAPTER_HOST --port ADAPTER_PORT \
  --request 010C --save-capture --capture-calibrations \
  --vehicle-ref MY_LOCAL_CAR --dataset Toyota-Camry --year 2012 \
  --engine 2GR-FE --drivetrain 2WD
```

This performs explicit reads when run against an adapter. Current validation
uses TCP simulators only. The origin `local_reader_unverified` describes the
reader path, without proving physical hardware or measurement accuracy. With
`--save-capture` alone, legacy standard reads can also be retained; the GM
property/PID acquisition workflow does not yet support persistence.

For GarageAid, an operator imports with `owner` set to the backend's owner UUID
(`users.id`), or supplies `--capture-owner OWNER_UUID` to the reader. Never
use an authorization token as this value. `diagnostics.query` operation
`observations` searches summaries and their bounded payload/calibration previews,
optionally by dataset/year. The native
executor binds the authenticated owner internally and accepts no owner argument;
`local` captures are excluded from app queries. It reads compiled summaries
without rechecking raw files; offline MCP inspection performs that check.
This code is not deployed, and an Android capture/import UI or API is not added.

Observed source bytes and vehicle claims are now retained together, but there
is no automatic binding of a catalog formula to an engine/ECU, no trusted
measurement comparison and no model-wide readiness increase. Samples do not
prove vehicle health, software authenticity, update eligibility or flashing.

## Decoding retained measurements with pinned formulas

`diagnostic_capture_decode_metric` interprets one explicitly selected complete
reply from a retained capture. Supply its `capture_id`, `event_index`, absolute
`message_index`, and an exact `definition_dataset`, `definition_pointer` and
`source_sha256` from catalog lookup. The server-configured capture owner is
used; callers cannot supply another owner. The tool opens no connection and
does not save a result.

The decoder verifies the raw capture hash, source JSON/license hashes and
equality of the cached definition to its original source location. It checks
the request echo and supported source addressing. OEM definitions must match
the claimed vehicle dataset. Reviewed inclusive ranges, inverted-range unions
and range/list unions are checked with source-version provenance. Malformed
filters, required diagnostic sessions and outgoing address extensions whose
evidence is not retained stay blocked. Source debug flags/filters and unverified timing/flow qualifications
remain visible. A missing source year filter remains unknown.

The selected standard `SAEJ1979` Service 01 formula can decode legacy or CAN
application bytes without treating the source's 7E0/7E8 template addresses as
vehicle fitment. Legacy checksum validation remains unverified. Complete
negative, mismatched or truncated responses yield blocked results. Duplicate
responses are counted and require an explicit selected index; separate ECUs
and same-address calibration-event references are not merged into an identity.

An operator can save a derived record for later AI/app lookup. For the pinned
SAEJ1979 snapshot, `/commands/11/signals/0` is RPM with source hash
`eff73b10b33de96b9348f4ec280e16950b704ae9f1ec0a1c3a4a6f06079078d7`:

```sh
python3 -m diagnostics.capture_metrics derive CAPTURE_SHA256 --owner local \
  --event-index 2 --message-index 0 --definition-dataset SAEJ1979 \
  --definition-pointer /commands/11/signals/0 \
  --source-sha256 eff73b10b33de96b9348f4ec280e16950b704ae9f1ec0a1c3a4a6f06079078d7 \
  --save
python3 -m diagnostics.capture_metrics search --owner local --query RPM
```

This decodes the generated capture example's `1AF8` bytes as **1,726 rpm**.
It remains a simulated, source-derived candidate. The result retains the
source definition, pointer/hash, selected ECU, request, response bytes, time,
origin, decoder/binding code hashes, source conditions and blocking reasons.
`source_null` is not a number, and encoding ranges are not healthy limits.
No engine/ECU metric binding or trusted measurement validation is established.

Saved derived JSON has its own content hash and private owner-filtered index;
repeated identical derivations reuse one identity. Offline
`diagnostic_capture_measurements` lookup rechecks derived/raw/source evidence
and index agreement without reinterpreting old values with a new decoder.
Missing/changed evidence fails lookup rather than silently presenting a stale
validated value. Saving is CLI-only; both new MCP tools are read-only.

GarageAid's native `diagnostics.query` operation `measurements` reads saved results
for its authenticated owner, with optional dataset/year/query filters. It
keeps blocked/null results and source conditions visible. Native queries read
compiled results without rechecking evidence files; their envelope explicitly
reports that limit. Integrity fields within a stored result describe the checks
at derivation time. Android TCP, Classic SPP, CX BLE and selected FTDI USB raw
ingestion are available in source; the native query does not open a vehicle
connection. Other transport profiles and automatic decoded-summary import
remain open. No deployment was performed for this change.

## Older Subaru and GM measurements

`diagnostic_calibration_candidates` filters historical Subaru J2534 package
references by exact dataset/year, with optional `engine_liters`, `aspiration`,
`transmission`, `specification`, `unit` and `pack_number`. For example:

```json
{
  "dataset": "Subaru-Forester", "year": 2004, "engine_liters": 2.5,
  "aspiration": "Turbo", "transmission": "MT", "specification": "FED",
  "unit": "ECM"
}
```

The April 2016 chart lists `UD-S222C` for these fields. This is a historical
reference candidate. **Pack Number is not an SSM ROM ID or OBD calibration ID**;
it does not prove current update eligibility, interchangeable firmware or a
repair for a reported DTC. The tool keeps multiple packages/revisions separate
and reports omitted filters. Exact source tokens are used: `MT` does not guess
`5MT`/`6MT`, and unspecified fields are not universal compatibility claims.

The import retains 346 rows across ECM, TCM, BIU, CAMERA, DMCM, EPB, DCM and VDC.
Source model years span 2003–2016; six campaign-only rows have no year, and one
camera package is blank. Default US context/filtering excludes the two explicit
CANADA-only rows; the filter can retrieve them with `specification: "CANADA"`.
Unspecified market is still unverified. Five 2003–2005 Impreza references specify
an `E/G-2` connector. `None` in that column does not remove the need for a suitable
pass-through interface. The PDF supplies no generic-ELM programming capability.

Only factual configuration fields and historical DTC/campaign identifiers are
compiled as `manufacturer_calibration_package_reference`; problem-history prose
is excluded. P030X/P030* remain wildcards, not inferred individual DTCs. Every row
retains a PDF page/row and snapshot hashes. The original PDF is a linked source;
no blanket manufacturer-document or firmware license is asserted. Generic
reference lookup includes models outside the five fixed priority Subaru labels;
WRX and XV Hybrid are not silently mapped into Impreza or Crosstrek. Vehicle
context exposes matching rows in 59 priority nameplate/year slots, adding no
catalog-ready targets. No firmware or programming procedure is executed.

`diagnostic_ssm_profile` takes one supplied SSM2 engine-init response, checks the
frame length/checksum, extracts the five-byte ROM ID and matches exact US source
profiles. Each inherited metric retains its source capability bit, byte addresses,
conversion, unit label and adapter requirements. Partial ECU IDs and non-US
profiles are excluded; alternate RAM addresses and boolean switches without a
reviewed bit extractor remain blocked. A missing
capability flag is not assumed present. Source model/year descriptions remain
source claims, and source unit spelling is preserved.

`diagnostic_ssm_decode` decodes a named catalog metric from an init capture,
request byte-address list and read response. It checks identity, advertised
capability, framing and byte coverage. SSM read replies do not echo addresses or
transaction IDs, so the caller must associate each capture with the correct
request. The protocol module generates only BF initialization and single-shot A8
reads, opens no device and implements no writes. Its K-line framing is for a
raw SSM2 interface at 4800 baud, 8N1; generic ELM compatibility is unestablished.
SSM over CAN and transmission-module communication are separate, unimplemented
paths. The published protocol example is a decoder check, not a car tested here.

`diagnostic_gm_pid` exposes the PCM Logger's VPW PID requests and optional
recorded-response decoding. These physically addressed GM requests include a
trailing `01` and must not be sent through the ordinary three-byte UDS path.
Inputs include the three-byte message header, service, PID echo and data;
`response_without_crc` explicitly excludes the VPW CRC. CRC processing belongs
to the adapter/transport and is not checked by this offline tool. Choose a source
unit when multiple conversions exist. OS filters describe the upstream
controller scope; `all` does not mean every GM vehicle. The separate explicit
TCP PID reader below is simulator-tested; no RAM kernel, verified controller
fitment or flash operation has been integrated. An inconsistent
source km/h-to-mph formula is preserved but blocked from execution.

Both decoders interpret only bounded arithmetic (`+`, `-`, `*`, `/`, `%`) with one raw
value. They do not evaluate arbitrary source code or cross-parameter expressions.
Division uses real-number arithmetic; this is not a general C# interpreter.
Remainder follows the dividend's sign. This supports the GM O2 formulas that
select voltage from the first byte of a two-byte reply.
GM bit-mapped definitions additionally use the source's explicit bit index and
literal true/false labels; labels such as `On,Off` are data, not arithmetic.
Their compiled records are separately searchable as `ssm_ecu_metric` and
`gm_vpw_pid_metric`, including through GarageAid's existing reference lookup.

`diagnostic_gm_controller` adds exact OS-ID source lookup and supplied VPW
property-message decoding. Inputs can supply decimal `os_id`, or
`response_without_crc` with the complete header and application bytes. The
default `property` is `os_id`; other choices are `hardware_id`, `calibration_id`
and `engine_calibration_id`. The decoder checks the engine-to-tester header,
positive-response service, property/block echo and exact 24/32-bit value length.
It requires the caller/interface to remove the CRC correctly; it cannot detect
a 24-bit value followed by a CRC masquerading as a 32-bit value. No CRC or
acquisition verification occurs here. Other controllers may reuse block labels.

For example, the source request for OS ID is `6C10F03C0A`, excluding CRC.
The expected response begins `6CF0107C0A`, followed by a three- or four-byte
big-endian value. A supplied primary value `FFFFFFFF` exposes a `3C0B` fallback
candidate; `fallback_response_without_crc` is accepted only alongside that
primary sentinel and must echo block `0B`. The source workflow then treats the
fallback value as an OS candidate. An ordinary hardware/calibration reply never
becomes an OS ID automatically. The source explicitly warns that its hardware
ID is a software variable and may not identify the installed physical hardware.

For a capture that still includes its CRC byte, use `diagnostic_decode_gm_elm`
instead. It accepts ELM `ATH1` text, checks CRC-8/SAE-J1850 against each complete
message, validates header/block/length, and retains negative or mismatched replies.
Multiple replies yield no selected value, even if they are identical. The CRC
implementation is checked against the published numerical vectors in
[AUTOSAR's CRC reference](https://www.autosar.org/fileadmin/standards/R24-11/CP/AUTOSAR_CP_SWS_CRCLibrary.pdf),
page 20. CRC validity alone does not establish a physical ECU identity.

The explicit TCP reader can acquire these four properties through a VPW-capable
ELM adapter. Replace the example address/port with the actual adapter:

```sh
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 --gm-property os_id
```

It first discovers standard OBD and requires detected protocol `2` (J1850 VPW).
It sets physical header `6C10F0`, destination filter `F0` and automatic header-based
IFR settings, then sends only the selected `3C` property request. The adapter
supplies the outgoing CRC; the reader checks the incoming CRC and full `6CF010`
header. The optional `--gm-os-fallback` flag permits `3C0B` only after one positive
`3C0A` reply contains `FFFFFFFF`. It never automatically converts hardware or
calibration IDs into OS IDs. CLI results retain primary and fallback captures.

A subsequent ordinary OBD read restores adapter defaults and framing, then
selects only the previously detected VPW protocol using `ATTP2`. This clears the
custom GM header/filter. Invalid frames, failed configuration and transport
timeouts retire the connection. Raw `3C` commands remain excluded from the
general request API; arbitrary legacy headers and other GM services are not
enabled. Socket and TCP CLI simulators exercise acquisition and fallback gating.
No physical adapter/vehicle test or Android acquisition has been completed.

The index retains 2,706 explicit source OS cases. It resolves only literal
case bodies, leaving 212 with unresolved control flow and 154 that explicitly
select `Undefined`. It does not execute the constructor's numeric-prefix
heuristics or other C# logic, including rules that may precede the switch.
Comments and nested switch cases do not become OS IDs. OS 12587603's service
number disagrees with its source description; both values and the conflict
remain visible. No description is promoted to measured hardware or engine fitment.

Exact OS filters link to logger references: source OS 12593358 has eight and
12587603 has 22. An `OS=all` filter does not enter this exact-OS result. RAM
locations remain source references requiring controller-specific acquisition;
no kernel or memory-read driver is implemented. Protocol layouts are bound to
reviewed source hashes; source changes require review before re-enabling them.
`gm_os_controller_reference` and `gm_identity_property_reference` are searchable
through MCP and GarageAid's native reference lookup; the decoder itself is currently
an offline MCP/Python feature. The explicit TCP reader can execute the four
reviewed VPW property requests. No programming, security access or live vehicle
test was added.

The TCP reader also supports one source-bound PID request:

```sh
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 \
  --gm-parameter EngineSpeed --root artifacts/obd-catalog
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 \
  --gm-parameter ECTSensor --gm-unit '°C' --root artifacts/obd-catalog
```

Use the actual adapter address. This requires the pinned reference snapshots and
rebuilt index, including the source LICENSE. Before connecting, the CLI checks
the parameter and exact source unit, source XML/protocol hashes and equality of
the compiled definition with the reviewed XML. The reader first detects VPW
protocol `2`, acquires `3C0A`, and requires exactly one literal P01/P59 source
controller candidate and agreement with the parameter's source OS filter.
`--gm-os-fallback` explicitly permits `3C0B` only after a unique positive
`3C0A=FFFFFFFF`. Unknown, zero, negative, duplicate or unresolved identity replies
prevent the metric request. This source match is not verified engine fitment.

The requested payload includes the source's trailing `01`, using fixed
`6C10F0` addressing and the existing receive/IFR configuration. The response
must retain its CRC byte; CRC, `6CF010` header, PID echo and byte count are checked
before conversion. Negative, mismatched, missing and duplicate replies remain
visible. Duplicate replies select no value. A subsequent ordinary OBD read
restores the protocol defaults using the same reset path as property reads.
If a source formula is undefined for a valid value, the frame and raw number
are retained with a conversion issue. For example, `TargetAFRatio` in `EQR`
cannot be calculated at raw zero.
Corrupt frames and transport errors retire the connection. No dynamic logging,
RAM request, security access or write is dispatched.

`diagnostic_decode_gm_pid_elm(text, parameter, unit?, os_id?)` exposes the same
CRC capture decoder to offline AI clients without opening a connection. The
TCP reader remains a Python/CLI feature; no Android pairing, physical vehicle
test or deployed backend acquisition has been added.

`fixtures metadata-audit` checks all retained fixture hashes and inventories
top-level/case fields and Mode 09 leads. The current 75,046 files, containing
305,727 cases, have only model-year/support or command/response/expected-value
fields. There are no extra engine, ECU, VIN or session fields and no Mode 09
files in this retained snapshot. This does not exclude proprietary identity
commands or future upstream metadata. Year folders can aggregate multiple cars;
one case must not supply an identity for every other case in that folder. The
report is stored in `fixture-metadata-audit.json`; it establishes no new fitment.

PCM Hammer's current supported-vehicles page says much of its content came from
Google's AI. It is registered as a research lead, not imported as verified
nameplate/year/engine coverage. Historical web OS lists also retain broad labels
and third-party attribution; they do not resolve the catalog's fitment gap.

## Older Chrysler CCD observations

`diagnostic_chrysler_ccd` decodes one supplied CCD frame with its message ID and
additive checksum. Remove scanner framing and timestamp bytes first. The tool
checks the checksum and exact inspected message length. It decodes the reviewed
voltage, temperature, pressure, speed, distance and state-bit layouts without
opening a connection. Values retain source scales before display rounding;
different message IDs can use different temperature offsets. Unknown layouts
return no metrics. Distance values do not establish an odometer-tampering finding.

Search `chrysler_legacy_message`, `chrysler_legacy_dtc` and
`chrysler_ccd_metric` through the reference tools or GarageAid. Legacy one-byte fault
identifiers remain distinct from SAE two-byte DTCs. Table entries include
descriptions of writes and actuator operations as references only; these are
never converted into executable read plans. SCI is indexed but has no decoder
or transport here. The source does not establish exact year/engine/ECU fitment.

These buses need a compatible CCD/SCI interface; generic ELM support for standard
OBD or J1850 does not establish CCD/SCI capability. No Chrysler interface has
been tested here. The current V2 API document and historical host code disagree
on wrapper checksum/routing rules, so no scanner-wrapper driver was inferred.

`--enable-online` additionally exposes the NHTSA reference lookup. That tool
sends the supplied VIN/year or make/model/year to NHTSA. It preserves raw API
error fields and the retrieval URL/time. A model-level recall result does not
establish an open unrepaired recall for a VIN. HTTP errors surface to the caller;
there is no fabricated empty-success result or automatic service fallback.

## Simos firmware-file inspection

`diagnostic_simos_firmware` exposes the registered Simos18.1/18.6 (`simos18`) and
Simos18.10 (`simos1810`) layouts. With no `file_name`, it returns layout metadata.
To inspect bytes, the owner prepares a regular file in the configured catalog's
`firmware-inputs` directory and supplies only its basename. Paths, symlinks and
nonregular files are rejected. This server-side input reader requires Unix
directory-relative/no-follow file access. Inputs are limited to 4 MiB.

```sh
python3 -m diagnostics.firmware simos18
python3 -m diagnostics.firmware simos18 owner-prepared.bin
python3 -m diagnostics.firmware simos1810 owner-calibration.bin --input-format CAL
```

Supported formats are full source-layout binaries or individual plaintext,
decompressed CBOOT/ASW1/ASW2/ASW3/CAL blocks. FRF, ODX and encrypted containers
are not interpreted. The inspector checks exact size, source project text,
ordered inclusive CRC areas and the secondary CBOOT checksum. CAL inspection
also checks ECM3's separate 64-bit sum over exclusive word ranges. It follows
the source's normal/early ASW1 table selection, with explicit bounds checks.
For CAL-only inputs, a source CSV fallback requires exact part and calibration
version matches and unambiguous valid offsets. Missing address information,
conflicting rows and unsupported headers remain unverified.

Search `ecu_firmware_layout` and `ecu_calibration_reference` through the reference
tools or GarageAid. The CSV also contains other Simos families; market/year fitment is
unknown and questionable address ranges remain flagged. A shared project prefix
does not prove the selected ECU family. These records are not OBD metric plans.

The implementation never modifies the file or ECU. A passing supported check
does not validate signatures, SBOOT, padding, bytes outside checksum areas,
firmware compatibility or flash readiness. Tests use generated nonflashable
images and cross-check CRCs against both pinned upstream implementations;
no factory firmware or physical ECU was tested. The upstream BSD notice is
preserved in [NOTICE-VW_Flash.txt](NOTICE-VW_Flash.txt).

## Adapter communication

The optional CLI opens only the explicitly supplied TCP address:

```sh
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 --request 010C
```

Replace that example address with the actual Wi-Fi adapter endpoint. The reader
resets adapter defaults, requests header display, probes supported standard PIDs
and detects the selected ELM protocol. Enhanced classic-CAN reads require complete
transmit and receive IDs; shorthand source addresses must be expanded correctly
first. Explicit 11-bit extended-address reads and forced flow control configure
ELM tester/target bytes and custom flow-control responses, then restore defaults
before a normal read. Tester-address changes close the protocol, select the
detected protocol, configure while inactive and bypass standard discovery.
The CLI accepts `--transmit-extension` and
`--receive-extension` as hex bytes and `--force-flow-control`. Capture decoding
uses an explicit integer `receive_extension` for the byte before ISO-TP PCI.
These commands follow the [ELM327 datasheet](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327DS.pdf),
pages 14 and 60–61; simulator tests check configuration and reassembly.
The client rejects write/security/routine requests and retires a connection
after a framing error or timeout. Bluetooth/USB phone drivers, custom legacy
addressing, 29-bit mixed/extended live addressing, source-specific timeout setup,
CAN FD and DoIP remain unimplemented.
ELM clones and real-car performance still need testing.

## Analysis contracts

`decode_signal` expects signal-data bytes **after** CAN/ISO-TP framing and the
service/PID/DID response prefix have been removed. Incorrect framing changes
every bit offset. Its current decoder handles bounded integer bitfields, aligned
little-endian values, signedness, linear scaling, source-null sentinels and enum
metadata. Unrecognized layouts fail rather than guessing. These tests do not
establish correctness for every imported definition.

Battery analysis requires simultaneous voltages in volts and optional
temperatures in Celsius. Cell versus module meaning comes from the vehicle.
Energy analysis integrates kW against increasing seconds using the trapezoid
rule, excludes long gaps and requires a known positive-discharge/negative-charge
convention. Neither returns an inferred battery SOH or universal fault threshold.
The SAE two-byte DTC decoder does not accept UDS three-byte DTC/status records.

[features.json](features.json) records further uses and their implementation
status, including used-car inspections, maintenance history, charging,
configuration backups, service routines and ECU programming. Generic firmware
inspection returns file size and SHA-256; the separate Simos tool implements the
specific layout/checksum checks above. Programming integrations still require
exact ECU/software identities, supported hardware, signature/compatibility
validation and family-specific write/recovery procedures.

## Reuse and attribution

OBDb snapshots carry CC BY-SA 4.0 licenses and attribution/launch-contact notices,
retained per snapshot. Maintainers request contact before launching a product;
no message has been sent. opendbc is MIT; the inspected OVMS project is majority
MIT with component exceptions. python-OBD DTC data is GPL-2.0-or-later; the
RomRaider snapshot carries its project GPL notice. Licenses and original source
files remain alongside generated data. Dependencies and individual files may
have additional terms; no proprietary app database or OEM firmware has been
declared licensed for redistribution or embedded into GarageAid.

## Per-ECU standard capability and readiness evidence

`diagnostic_decode_standard_obd` interprets complete Service 01 application
payloads or supplied ATH1 text. Reviewed inputs are support bitmaps `00`, `20`,
`40`, `60`, `80`, `A0`, `C0`, `E0` and monitor status since DTC clear, PID `01`.
It accepts classic ELM protocols 1–9, including legacy headers and normal or
extended-address CAN text. Replies from different ECUs, duplicate replies,
negative responses and malformed complete payloads remain distinct. Unfinished
ISO-TP streams stay incomplete. Legacy checksums are retained without claiming
that this decoder verified them.

PID 01 reports MIL command, emissions DTC count, spark/compression monitor
layout and separate support/incomplete bits. Unsupported monitors have
`complete:null`. Unnamed source bit positions stay uninterpreted; reserved bits
and contradictory unsupported/incomplete bits remain visible. Completion is
not a health assessment or an inspection-pass decision. This does not determine
when codes were cleared. PID 41, OBDonUDS and state inspection rules are outside
the reviewed decoder scope.

The layout follows the pinned python-OBD status/label facts with attribution
in [NOTICE-CAN-Monitor-Sources.txt](NOTICE-CAN-Monitor-Sources.txt). The newly
inspected pinned Scapy PID 01 layout disagrees in ignition-bit treatment and
noncontinuous-monitor bit order; it is not used for readiness. Its PID 00 bitmap
order is independently cross-checked. No upstream scanner/code is executed.
The older `diagnostic_supported_pids` tool also now excludes the E0 block's
out-of-range `100` position; the full decoder preserves its set bit as a flag.

With `--capture-owner`, `diagnostic_capture_standard_profile` rechecks the raw
bundle and audits one explicitly supplied `capture_id`, `protocol`, `ecu` and
optional numeric `receive_extension`. It keeps declared transmit/receive routes
separate. The bitmap chain stops on missing, repeated, negative, malformed,
incomplete or out-of-order evidence. It does not choose among duplicate replies
or union different ECUs. Unobserved PID ranges remain unknown. The response
address and shared bundle do not authenticate an ECU/session identity or bind
OEM metrics to an engine. Outgoing address-extension and diagnostic-session
evidence is not retained by the current bundle schema.

The explicit TCP reader can acquire and retain a bounded profile:

```sh
python3 -m diagnostics.elm --host ADAPTER_HOST --port ADAPTER_PORT \
  --request 010C --save-capture --capture-standard-profile \
  --capture-owner local --vehicle-ref MY_LOCAL_REFERENCE \
  --dataset Toyota-Camry --year 2000
```

Replace the claimed vehicle fields with the actual vehicle. This command is
an acquisition example, not a claim that every 2000 Camry supports these PIDs.
The reader requests the next bitmap only when a complete positive reply
advertises it, stops after E0, and requests PID 01 only if advertised. A
functional request may reach several ECUs; one ECU's continuation can trigger
the next request, while retained capability claims remain separate. It reuses
a selected request already acquired in the profile. `--capture-calibrations`
can also be supplied on CAN; retained event order follows acquisition order.
The expanded profile scan runs only with the explicit flag.

[examples/standard-profile.json](examples/standard-profile.json) contains generated
legacy protocol 3 evidence, explicitly marked `simulator`; it is not a real car.
Import it with `python3 -m diagnostics.captures import diagnostics/examples/standard-profile.json`.
Use the returned capture ID with protocol `3`, ECU `486B10` and the configured
owner `local` to inspect its profile through MCP. Saved capture previews expose
standard observations through GarageAid's authenticated `observations` query too.
The native query reads compiled summaries; MCP/profile lookup rechecks raw
hashes. Older indexes containing these PIDs need an explicit re-import of the
same immutable capture file to refresh their compiled preview. The raw hash
stays unchanged; lookup does not silently rewrite an old index.

## Reader-app feature and hardware references

[The dated capability/export map](../docs/reader-capabilities.md) adds five
`reader_app_capability_map` references for DiagZone Android/iOS identity,
Car Scanner iOS, OBD Fusion iOS and the current GarageAid import boundary.
These tracked factual reviews are always indexed, including in public source
packs without the original optional vendor pages. Search `reader-map:` through
native AI/helper `diagnostics.query(operation="references", ...)` or local MCP
`diagnostic_reference_search`. Each record retains its own source hashes,
review date, missing sample/profile gaps and explicit import limitations.

[reader-app-reviews.json](reader-app-reviews.json) contains additional selected
reviews from vendor documents, including OBD Auto Doctor and OBDLink. They compile as
`reader_app_capability_reference`, searchable through reference lookup and GarageAid's
native `references` operation. They describe readiness/export ideas, mobile
transport limits, enhanced DTC versus live-parameter coverage, and Ford network
reachability. They contain no proprietary PID requests or decoding formulas.
In particular, an app's lack of Chevrolet enhanced live-data support does not
mean another tool cannot read Chevrolet live data.

Local research snapshots are hash-checked with:

```sh
python3 -m diagnostics.reader_apps audit
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
```

`python3 -m diagnostics.reader_apps fetch` can retrieve missing evidence only
when it matches the reviewed hashes. Vendor URLs are mutable; a changed page
requires review and is not silently adopted. Raw vendor pages/PDFs stay in
ignored research artifacts and are not bundled with the app. Only independently
summarized facts and references are indexed; no redistribution grant is asserted
for vendor databases, pages or the linked mixed-market 2021 coverage PDF.

## Historical Nissan ECM configuration references

[Source reviews](nissan-ecm-reviews.json) independently transcribe ten configuration
rows and 54 distinct reported ECM part numbers from Nissan's NTB06-051,
2006-08-18. The reviewed table covers **US 2003 Altima L31 and Sentra B15 with
QR25DE**, not every engine or later model year. The original PDF is available
from [NHTSA](https://static.nhtsa.gov/odi/rcl/2006/RCRIT-06V242-9126.pdf).
The merged configuration cells and every identifier on PDF page 6 (printed
5/24) were visually reviewed. OCR errors in `U` and zero characters were not
used as the factual source.

Records use `manufacturer_reported_ecm_part_reference`. They preserve automatic
versus manual transmission, explicit five/six-speed manual entries, ASCD and
immobilizer qualifiers. Unmentioned equipment is unspecified; it is not
independently confirmed absent. Numbers have the role `current_in_historical_table`.
The reviewed chart supplies no updated target number. The illustrative ASIST
screen elsewhere in the bulletin is not imported as a real update mapping.

```sh
python3 -m diagnostics.nissan_ecm fetch
python3 -m diagnostics.nissan_ecm audit
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
```

The offline MCP tool `diagnostic_match_nissan_ecm_part` accepts, for example:

```json
{
  "dataset": "Nissan-Sentra",
  "year": 2003,
  "part_numbers": ["23710-8U560"],
  "engine": "QR25DE",
  "transmission": "M/T",
  "gears": 5,
  "immobilizer": true
}
```

It preserves duplicate and unknown observations, exact case/punctuation/spaces,
configuration conflicts and unspecified equipment. A suffix such as `8U560`
is not automatically promoted to the full reported ECM number. Source unknowns
stay visible when the caller supplies a qualifier the table does not establish.
An unknown part number does not mean already updated or ineligible. Runtime
matching reads the compiled references without rechecking the source PDF files;
`audit`/indexing verifies both reviewed evidence hashes.

Nissan's [2007-05-31 campaign update](https://static.nhtsa.gov/odi/rcl/2006/RCMN-06V242-3499.pdf)
corrects the older procedure's paid-DTC-repair prerequisite. The correction is
retained with every table record; the matcher does not turn the original DTC
text into an eligibility gate. The update names 2003–2004 QR25DE campaign
vehicles, but it is not a replacement 2004 ECM-number table. Two exact-2004
manufacturer engine/campaign scope reviews are also retained in vehicle context.
Neither a historical chart match nor those reviews establish current VIN/campaign
status, the latest software, ECU identity, a repair diagnosis or metric support.

Reported ECM part numbers, hardware labels, Mode09 CALIDs, five-character Nissan
ROM ECUIDs and firmware file identities remain separate types. No prefix join,
firmware download, session, raw K-line driver, kernel upload or flash operation
is implemented by this lookup. The reviewed historical programming workflow uses
CONSULT-II/ASIST; it does not establish a generic ELM programming interface.

## Nissan DataScan and additional source triage

Five additional app reviews cover Nissan DataScan's platform requirements,
three literal vehicle examples, logging and service-workflow ideas. They are
separate capability or `reader_app_vehicle_scope_reference` records. The
[US 2000 Altima example](https://nisscan.com/vehicles/) explicitly calls for
Consult I with an OBDII-shaped plug; its engine is unspecified in that exact
entry. The 2002 Sentra SE-R QR25DE and 2004 Altima QR25DE examples have unspecified
market in the vendor list. Chassis generations and general build-year ranges
are not expanded into US model-year coverage.

The [vendor adapter page](https://nisscan.com/adaptors/) distinguishes raw K-line
cables for NDS II Windows from ELM327-based adapters for NDS II/III Android.
Consult I is a separate adapter family. A generic dongle's ELM label or plug
shape alone therefore does not establish enhanced access. The current helper's
TCP reader has no Consult I/II acquisition implementation; no vendor PID
formulas or proprietary service commands were recovered.

Nisprog and its pinned Nissutils dependency are registered as selected GPL
architecture/metadata references. They add no vehicle metric rows or verified US
fitment. Nissutils' test ECU-ID CSV is not imported as a production database;
security keysets, CPU vendor headers and binaries are not imported. The inspected
NissECU application uses a custom noncommercial license and is excluded from
implementation. Older Ford EDP author notes have no located license and their
principal 1995 example is outside the requested years; no tables are reused.
These source statuses are searchable in the registry and do not count as ready
vehicle coverage.


## Candidate evidence audit and unknown coverage

`python3 -m diagnostics.readiness build` checks every current OBDb read-plan
candidate against its hash-pinned source JSON/license and qualified request.
It materializes all 3,402 priority nameplate/year slots in `readiness.sqlite3`.
Inspect a slot with:

```sh
python3 -m diagnostics.readiness query Honda-Civic 2000
```

AI tools use `diagnostic_readiness(dataset, year)`. The helper app and native AI
use `diagnostics.query` with `operation="readiness"`, exact `dataset` and string
`year`. Queries read the compiled audit and do not recheck evidence files.

The audit reports source integrity, decoder format, source debug/review flags,
year-filter interpretation, non-null compiled examples, support reports,
response addressing and acquisition implementation separately. It preserves
unknown years and negative support reports. Standard formula template addresses
do not establish the actual vehicle route. Session/outgoing-address requirements
remain gaps even when an older plan omitted them from its transport-gap list.

The current corpus has 132,749 candidates across 1,266 nameplate/year slots.
The initial audit left 3,070 year predicates unreviewed; the source review below
resolves them as matching their recorded years. In total, 25,219 candidates
match an explicit year predicate and 107,530 have no explicit source year
constraint. Separately, 119 candidates retain negative support reports and
6,024 have acquisition/evidence gaps. These counts overlap and must not be
added into a failure or coverage percentage. An outgoing-address evidence gap
does not imply the underlying ELM transport cannot issue that request.

The [data preparation policy](catalog-readiness-policy.json) requires source
integrity, decoder format, quantity metadata, a read request, a non-null compiled
example and resolved source debug scope. Negative support reports, conflicting
explicit response addresses and excluded source years still hold back a
candidate. A valid `dbgfilter` only holds back its matching years; explicit
`dbg=true`, empty or malformed debug scope remain unreviewed. Predicate details
and provenance appear in candidate samples. Missing physical validation,
configuration binding and a currently unsupported acquisition driver are
reported separately and do not hold back prepared data.

The current audit prepares 131,743/132,749 imported candidates (**99.2%**).
Among the 2,279 distinct priority nameplate/year entries in the retained EPA
inventory, 1,156 (**50.7%**) have at least one prepared definition; 1,061
(**46.6%**) have an enhanced definition. For 2000–2007, 49/511 (**9.6%**) have
at least one prepared definition. These are source-inventory measures, not
complete engine/module coverage or a fleet-weighted production census.
The fixed 126-by-27 grid includes years when some models did not exist and
should not serve as a production-coverage denominator. Reference-only SSM,
VPW and other families are outside the candidate denominator. Compiled replay
counts are retained, not independently replayed again by this audit.

Coverage now returns `catalog_ready.numerator=null` and `fraction=null` with an
explicit status, replacing the previous hardcoded zero. `null` means unmeasured;
it does not mean zero cars work or that physical testing is required. The
complete target scope audit is still unfinished. Existing context `catalog_ready=false` fields
remain conservative unapproved flags. Running `catalog build` invalidates the
coverage audit status; rebuild the audit after read plans or sources change.

## SubieScope and early US Subaru year conflicts

[SubieScope](https://github.com/marvin-socialista/subiescope) adds three attributed
application references: interface selection, external-data licensing, and
logging/offline ROM-analysis ideas. Project code is GPL-3.0, but its selected
metadata source and definition notes identify external RomRaider/SubaruDefs
origins with separate or unclear terms. No newer external logger/ECU database,
`known_ecus`/dyno data, firmware or derived OBDb Mode22 data was imported.
The existing bundled RomRaider source remains separately attributed to its
original pinned repository; another application's license is not used for it.

Subaru of America's [history](https://www.subaru.com/about/history-of-subaru.html)
identifies the US debut as the 2002 WRX in calendar 2001. Its page shell loads
the timeline separately; the retained public milestones JSON contains the SRT
USA entry supporting this fact. Six pinned RomRaider
US WRX ROM-ID profiles contain MY01 or MY01/02 labels. Their original IDs,
labels and source-year lists remain intact; `model_year_claim_issues` flags the
2001 portion and cites the primary review. The 2001 Impreza vehicle context
also exposes this conflict. No corrected year, engine/ECU fitment, raw K-line
ELM support, ROM-read or programming operation is inferred.


## Reviewed OBDb year-filter semantics

The pinned [OBDb tooling predicate](https://github.com/OBDb/vscode-obdb/blob/e009cf3bdfd6eb892c2a34a078643d7404e5acc8/src/utils/debugFilterCalculator.ts)
provides the rule for command year filters. The pinned [filter optimizer](https://github.com/OBDb/vscode-obdb/blob/e009cf3bdfd6eb892c2a34a078643d7404e5acc8/src/utils/filterOptimizer.ts)
can include years with uncertain support; membership is not verified fitment.
The [schema](https://github.com/OBDb/.schemas/blob/bb631ab0d14170101ae6d2c2711a8a5b513a3b87/signals.json)
defines the field types and distinct year-list entries. The tooling is
Apache-2.0; the schema reference is CC-BY-SA-4.0. Both source families are
registered, with pinned original files/licenses retained. Runtime code is an
independent implementation; it does not load the extension or execute source
code. See [attribution and local differences](NOTICE-OBDb-Year-Filters.txt).

- `from <= to`: an inclusive closed interval, with equal bounds selecting one year.
- `from > to`: `year <= to OR year >= from`.
- `years`: adds individual years to the interval or one-sided bound.
- Empty/missing restrictions permit upstream dispatch, but this helper reports
  applicability as `source_year_unspecified`.
- Malformed values remain unreviewed; no string/boolean coercion, duplicate years,
  unknown fields, null bounds or out-of-domain years are accepted.

For example, `{from:2015,to:2009,years:[2012]}` includes 2009, 2012 and 2015,
but excludes 2010, 2011, 2013 and 2014. Inspect the predicate offline with:

```sh
python3 -m diagnostics.year_filters 2012 '{"from":2015,"to":2009,"years":[2012]}'
```

Read plans now retain a compact `source_year_assessment`, a separate
`source_debug_year_assessment` when present, and a version/hash reference.
Retained decoding results include the original source filter and full basis.
The debug annotation reports predicate membership only; it does not clear
source debug flags or establish readiness. Saved historical derivations are
not recalculated when rules change. A new derivation retains its new policy
and implementation hash, while original immutable records remain inspectable.

The reference index exposes `obdb_year_filter_semantics_reference` and
`obdb_year_filter_validation_issue` through existing AI/native reference
lookups. Current source validation retains one Lexus RX command filter with
`from:20232` at `/commands/42/filter`, affecting the source declaration for
`RX_COOLANT_VALVE_1_CLOSE`. No replacement year is guessed and the upstream
snapshot remains unchanged. This issue has no current replay candidate.

Verification compared 49,100 valid, bounded predicate cases with the actual
pinned upstream helper (type annotations removed in a separate offline test
harness), with zero mismatches. This covers retained source filter/debug shapes
and boundary cases; malformed filters follow the stricter local policy. The
out-of-domain Lexus field is explicitly excluded from semantic agreement and
retained as an issue. This is source-grammar verification, not independent
formula correctness, US model/engine compatibility, adapter validation or
programming support.

A separate replay-only artifact retains an actual pinned 2016 Chrysler 300
response fixture and matches its expected high-beam-status value through capture
retention, decoding and owner-scoped MCP lookup. Its origin is `simulator`;
no car was connected and no physical lamp state was measured.


## Reader-app empirical profiles and offline decoding

`diagnostics.logger_profiles` imports two pinned Apache-2.0 JSON profiles from
NathanNam/obd2-logger. It adds 69 `reader_profile_metric` records and two
`reader_profile_reference` records to the separate reference index. Search them
with `diagnostic_reference_search` or GarageAid's `diagnostics.query` operation
`references`, for example query `reader_profile_metric mg2_torque`.

The source reports testing a 2020 Lexus RX450hL and a 2026 Kia Niro LX Hybrid
rental. Broader source year/model claims are retained separately. The RX 2020
vehicle context includes the source-tested-vehicle profile reference; later
claimed years and other powertrains do not inherit it. US market, exact engine
code and ECU software fitment remain unknown. Niro does not expand the fixed
priority nameplate inventory or the OBDb readiness audit's denominator.

The offline decoder requires the positive application service/PID prefix and
an explicit response CAN identifier, after CAN/ISO-TP framing is removed:

```sh
# Synthetic arithmetic example, not a physical capture:
python3 -m diagnostics.logger_profiles lexus-rx450hl-2020 mg2_torque 7EA '6162 00 44 00 80 00'
```

The equivalent MCP tool is `diagnostic_reader_profile_decode(profile_id,
signal_id,response_ecu,application_response)`. The example returns a candidate
0 Nm from bytes D/E, with supplied-unverified origin. ECU/echo/short-reply
mismatches are rejected; negative replies remain negative. Every call checks
the pinned profile/schema/license bytes. The independent arithmetic interpreter
accepts byte names A..Z and bounded arithmetic only, with no Python eval/exec,
functions, indexes or attributes. No upstream application code is executed.

Fifty source entries allow arithmetic decoding; nineteen return a review block
without a number. These include conflicting Lexus pack-voltage notes, Kia's
explicit signed-current hypothesis, a temperature sentinel disagreement, and
16 unidentified raw DID placeholders whose `A` formulas are not identified
physical measurements. The Kia notes also mislabel standard 015C as HV voltage;
the pinned python-OBD engine-oil-temperature reference is retained as a
contradiction and no such voltage metric is added. Source min/max are retained as display ranges without
clamping or a health verdict. Source notes and formulas remain unchanged.
The Kia session requirement is recorded; this decoder does not enter a session,
poll, connect or write. Referenced raw empirical captures are unavailable here.

GarageAid's native reference/context lookup exposes the indexed evidence and review
blocks through authenticated AI/app calls. Numerical decoding is currently the
Python/MCP/CLI function above, not a native `diagnostics.query` operation. Native
lookup does not revalidate source hashes. Neither interface proves physical
adapter support or adds a programming executor. Attribution and reuse limits
are in [NOTICE-OBD2-Logger.txt](NOTICE-OBD2-Logger.txt).


## Older VW/Audi KW1281 measuring-block formats

`diagnostics.kw1281` retains 167 hash-pinned MIT source formats from
`gmenounos/kw1281test`, with [attribution and license](NOTICE-KW1281.txt).
156 formats produce numeric candidates; 11 produce categorical/bit/character/
date/display values without a numeric measurement. Format IDs describe scaling
and units, not named sensors or compatibility with every VW/Audi. Source
README scope includes MKIV Golf/Jetta/Beetle/Passat modules, with no reviewed
US year/engine/ECU applicability. These records are outside the OBDb readiness
candidate denominator and do not raise catalog readiness.

The separate index exposes `kw1281_value_format_reference`,
`kw1281_interface_reference`, and `kw1281_group_signal_claim`. Search GarageAid's
`diagnostics.query(operation=references)` with `KW1281-format-083`,
`KW1281-K-line`, or `1C0907379M`. The last claim records an upstream test comment
about ESP part 1C0907379M, group 5 and brake-pressure format 83. It has no cell
position, controller address or US vehicle fitment, so it does not label decoded
cells. `parameter_identity` and healthy assessment remain null.

For a separated ECU block (length, counter, title, body, final `03`):

```sh
# Synthetic reconstruction of a source test's type/A/B example, not a capture.
# Format ID 83 decimal is byte 53 hex. Group/controller are supplied claims.
python3 -m diagnostics.kw1281 5 3 '0601E753004203' --expected-counter 1
```

The MCP equivalent is `diagnostic_decode_kw1281(block_hex,group_number,
controller_address,expected_counter?)`. The example yields a 0.66 bar candidate,
without naming the sensor. The decoder checks length and terminator, optionally
checks the exact counter, and requires complete triples for E7 blocks. It retains
unknown IDs, duplicate cells, negative acknowledgments and other block titles.
The maximum byte-length block contains up to 84 triples. It rejects group zero,
which uses the source's separate raw-data layout. Source display precision is
retained as metadata; numeric candidates are unrounded. Categorical/date/text
formats remain nonnumeric, and invalid calendar components remain visible.

Remove echo and byte-complement acknowledgments before supplying a block.
Initialization, timing, the entire counter sequence, text-label blocks and KWP2000
are outside this decoder. Replies echo neither group nor controller address;
`association_verified:false` remains explicit. Controller address is a numeric
value, so cluster address 0x17 is decimal 23. No sensor labels are inferred from
that address or from units alone.

The source uses a raw KKL/legacy Ross-Tech VCP interface, with 5-baud wakeup,
keyword handling and per-byte complements. Current TCP ELM ASCII acquisition
does not implement KW1281; compatibility of an arbitrary generic dongle remains
unknown. No live K-line driver, coding, actuator, security-access or flash
operation is implemented here. GarageAid's native backend exposes indexed references;
Python/MCP/CLI supplies the offline decoder. Native lookup does not recheck raw
source evidence at lookup.

The arithmetic follows the pinned source, including integer division toward zero
for format 61 and `B>128` (not signed8) for format 32. A separate constrained C++
arithmetic harness agrees across 39,936 boundary cases for all numeric formats;
it does not validate source sensor meanings, display rounding, actual vehicles
or adapters. Unit tests also check framing, malformed input, unknown/categorical
values, source tampering and authenticated AI/helper propagation.


## GM Class2 monitor interpretation

The registered [GM manufacturer reference](https://gsi.ext.gm.com/gmspo/mode6/pdf/GM%20Class2%20mode%20%2406%20data%20final_dm.pdf)
provides nine reviewed historical caveats for J1850/Class2 Mode06 results.
Search `gm_class2_monitor_caveat` through MCP or GarageAid's `diagnostics.query`
references operation. Exact priority vehicle contexts add conditional facts
for 2005–2006 Colorado, Trailblazer, Malibu and Cobalt SS. Engine displacement,
VIN engine code, SS/Redline variant and truck/hybrid qualifiers remain required
where the source specifies them. A nameplate/year entry does not establish
all-engine applicability.

The Python/MCP matcher operates on supplied manufacturer table IDs and numeric
fields, with source evidence hashes checked at each call. For example:

```python
from diagnostics import catalog, gm_monitors

result = gm_monitors.inspect(
    catalog.DEFAULT_ROOT, year=2006, tid="0A", cid="0A",
    layout="j1850_class2_table", model_label="Chevrolet Malibu",
    engine_liters=2.2, vin_engine_code="F",
    raw_limit=0, raw_value=100, p0450_currently_active=True,
)
```

The matching source clause selects raw upper bound 89 (hex 59), with printed
threshold `0.3499`; the supplied 100 exceeds that source bound. The result
remains a numerical candidate comparison: no monitor completion, installed
ECU identity or fault diagnosis follows. Omit `p0450_currently_active` and the
matcher leaves threshold selection unresolved. A stored/history code list does
not establish current active-status. The separate `p0446_set` field represents
the source's set-status condition for footnote 6.

The MCP equivalent is `diagnostic_gm_class2_monitor` with these same arguments.
Its `table_limit_type` option selects the particular signed-format row in
footnote 1; a shared TID/CID can have another unsigned row. Do not strip CID bit
7, apply CAN MID/TID/UAS decoding, infer ratio scaling from printed thresholds,
or automatically swap the possibly transposed limits. This module does not
parse legacy wire replies or connect to a vehicle. Generic adapter support
still requires inspection of the actual vehicle protocol and dongle. The
reference PDF's publication date/current service validity is unknown.


## Legacy Mode 06 observations

The reviewed [SAE J1979 APR2002 section 5.6](https://law.resource.org/pub/us/cfr/ibr/005/sae.j1979.2002.pdf#page=24)
adds a decoder for the older Service 06 reply layout on ELM protocols 1–5:
J1850 PWM/VPW, ISO 9141-2 and ISO 14230-4. The standard is historical and the
public mirror does not provide a blanket redistribution license. Four
independently expressed protocol references are searchable as
`legacy_obd_monitor_reference`; the original scanned PDF and reviewed page
images remain local research evidence.

Each seven-byte application reply has `46`, TID, combined TLT/CID, a two-byte
test value and a two-byte limit. Bit 7 of the combined byte identifies a
minimum (`1`) or maximum (`0`); bits 0–6 identify the component within that
manufacturer's test. The decoder preserves both `wire_tltcid` and
`wire_component_id_low7`. It does not automatically associate either with
literal GM/Ford table labels, apply signed/offset/scaling exceptions, identify
a sensor, compare limits or combine separate replies into one min/max sample.

```python
from diagnostics import legacy_mode06

result = legacy_mode06.decode_payload("46028400100000", protocol=2, requested_tid=2)
# wire_tltcid="84", wire_component_id_low7="04", reported_limit_type="minimum"
# raw_unsigned={"test_value": 16, "limit": 0}; engineering_values=None
```

That payload is an example in the standard, not a vehicle capture. The MCP
counterpart is `diagnostic_decode_legacy_monitor(protocol,payload=...,requested_tid=...)`.
For supplied ATH1 text use `text` instead of `payload`; `requested_tid` is then
required. Each ECU/reply stays separate, including duplicates, wrong-request
replies, negatives and malformed payloads. CAN keeps its existing separate
`diagnostic_decode_can_monitor` layout.

TIDs 00/20/40/60/80/A0/C0/E0 use a four-byte availability bitmap with a mandatory
FF filler byte. This optional feature may be absent even when monitor tests
exist; `NO DATA` is not a finding that the ECU supports no tests. The E0 bit
outside the one-byte TID range remains visible as reserved evidence. A result
can survive ignition cycles, and a timestamp marks observation time rather
than test execution time. Service 01 PID 01 evidence needs a reviewed
same-ECU monitor mapping before it can establish completion for a selected TID.

The existing bounded TCP reader now accepts a selected legacy request and can
retain it with optional standard support/readiness observations:

```sh
python3 -m diagnostics.elm --host ADAPTER_HOST --port ADAPTER_PORT \
  --request 0602 --capture-standard-profile --save-capture \
  --capture-owner local --vehicle-ref my-car --dataset Chevrolet-Malibu --year 2006
```

Replace the vehicle claims and selected TID with those actually under review;
this example is not a compatibility claim for every Malibu. The reader uses
the detected legacy protocol's ordinary functional headers; custom legacy
routes remain unsupported. It does not automatically discover or poll all
monitor tests. Legacy checksums are retained with
`checksum_checked_by_this_module:false`. Manufacturer caveats still apply.

Retained `legacy_monitor_response` previews reach GarageAid's authenticated AI/app
`diagnostics.query` observations operation. Owner-scoped MCP capture tools
recheck raw evidence and expose full details. Malformed replies keep their raw
payload and `legacy_monitor_decode_issue`. Underlying TCP simulation, raw-byte
unit tests and the authenticated application pipeline are verified; physical
hardware, Android Bluetooth/USB and vehicle/engine applicability remain
unverified. The decoder and lookups open no connection; only an explicitly
invoked reader connects to the supplied TCP endpoint.


## Historical GM diagnostic documents and MAF criteria

The registered `gm-diagnostic-parameter-library` source pins GM's public
[year/category library](https://gsi.ext.gm.com/gmspo/mode6/index.html).
The retained inventory covers 45 indexes for 2000–2025 and 1,128 literal PDF
link labels. The 256 unique linked PDFs for 2000–2007 have layout-text exports;
newer PDF bodies remain unimported. There is no 2026 index in this snapshot.

Reproduce the reviewed evidence, then compile the reference/context indexes:

```sh
python3 -m diagnostics.gm_parameters fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
```

The fetch requires `pdftotext` and verifies publisher bytes and text export
hashes against `gm-parameter-pins.json`. Changed files or a different text export
require review. Original HTML/PDF code, prose and images remain local research
artifacts; only independently expressed facts and identifiers are bundled.

Five separate reference types add 19,789 records:

| Type | Count | Meaning |
| --- | ---: | --- |
| `gm_diagnostic_application_reference` | 1,128 | Literal link label, index year/category, candidate engine tokens |
| `gm_diagnostic_document_reference` | 256 | Retained document, publisher links, page count and DTC identifier inventory |
| `gm_diagnostic_DTC_mention` | 18,401 | Unique document/code with page locators; primary row versus dependency unreviewed |
| `gm_diagnostic_criterion_reference` | 2 | Visually reviewed P0102/P0103 frequency criteria for explicit MY2006 engine scope |
| `gm_diagnostic_source_issue` | 2 | Unresolved printed contradictions; executable interpretation disabled |

MCP `diagnostic_gm_parameter_documents` locates publisher labels. For example:

```json
{"year":2006,"unit":"engine","engine_rpo":"LM7","query":"Silverado","dtc":"P0102"}
```

It returns the source label/document and page-3 mention, not proof of installed
ECU fitment. Missing RPO tokens remain unknown candidates. A code absent from
layout-text indexing is not proof that the source or vehicle lacks it. Different
index/header year candidates remain explicit. These DTC codes are not PIDs or
Mode06 test IDs. Native AI/app `diagnostics.query` with `operation: references`
can search each attributed record, including `GM-PARAM-2006-P0102` and
`GM-PARAM-2006-ECT-row-names-IAT-voltage`.

MCP `diagnostic_gm_maf_samples` compares supplied frequency samples against
selected facts in the [2006 source PDF](https://gsi.ext.gm.com/gmspo/mode6/pdf/2006/2006file6.pdf).
P0102 uses MAF frequency <=1,200 Hz and 6 threshold samples in a 40-sample window;
P0103 uses >=13,500 Hz and 18 of 24. Both specify a 100 ms sample period, engine
runtime >=2 s, engine speed >=400 rpm, system voltage >=8 V and the enable
conditions held for strictly more than one second. Source RPO clauses remain
explicit, including LM7 excluding hybrid and LQ4 excluding CNG.

Supply `dtc`, `year`, `frequency_unit: "Hz"`, `engine_rpo`, applicable `hybrid` or
`cng` booleans, `enable_held_seconds_before_window`, and 1–40 increasing
`samples` with `time_ms`, `frequency_Hz`, `engine_runtime_seconds`, `engine_rpm`
and `system_voltage_V`. A partial example is:

```json
{"dtc":"P0102","year":2006,"engine_rpo":"LM7","hybrid":false,"frequency_unit":"Hz","enable_held_seconds_before_window":1.5,"samples":[{"time_ms":0,"frequency_Hz":1200,"engine_runtime_seconds":2,"engine_rpm":400,"system_voltage_V":8}]}
```

This yields a single numeric threshold comparison; the full window comparison
stays null. Missing qualifiers, readings, enable claims, wrong cadence or an
incomplete window cannot produce a full count verdict. Supplied scope matches
remain unverified claims. Standard Service01 MAF mass flow in g/s cannot replace
sensor frequency. No frequency request/PID or automatic connection to a GM
logger definition is inferred. Even a complete supplied window does not prove
continuous enable conditions, reproduce ECU scheduling/filtering/MIL state or
diagnose a failed sensor. Health and actual ECU bindings remain unknown.

The retained P0030/P0036/P0050/P0056 voltage inequality is mathematically
impossible as printed. The P0118 ECT row labels both voltage quantities IAT.
Neither issue is silently corrected or made executable. The current verification
is software/source testing only, with no physical dongle or vehicle tests.


## GM GMLAN CAN monitor caveats and raw observations

The registered `gm-gmlan-mode06` source pins the official
[40-page GMLAN document](https://gsi.ext.gm.com/gmspo/mode6/pdf/GM%20CAN%20mode%20%2406%20data%20final_dm.pdf).
Twelve independently reviewed footnotes cover selected 2004–2011 configurations
or an exact reply pattern. Nine auxiliary notes retain hybrid/era scope claims,
and an explicit source issue preserves conflicting test IDs. Seven exact-label
priority vehicle/year references attach engine/variant qualifiers to context;
these do not establish installed ECU or US configuration applicability. The
PDF's table pages say rev4 and footnotes say rev3; its publication date is unknown.

```sh
python3 -m diagnostics.gm_can_monitors fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
```

The pinned PDF is checked at import and every GM interpretation call. Source
prose and page images remain local research artifacts. The independent fact
review is `gm-can-monitor-reviews.json`; the wider table is not automatically
imported as ready metrics. Its J1979-2 column labels do not enable that transport.

MCP `diagnostic_gm_can_monitor` accepts one separated classic-CAN application
response (`46` service retained, ISO-TP removed), protocol 6–9, year and optional
exact `model_label`, `engine_liters`, `vin_engine_code` and `variant` claims.
For a generated 2005 Malibu example:

```json
{"payload":"46A20B2400020000000A","protocol":6,"year":2005,"model_label":"Chevrolet Malibu","engine_liters":3.5,"vin_engine_code":"8"}
```

This preserves raw test/min/max `2/0/10` and produces the separate source
correction candidate `20/0/10 counts`: footnote 4 multiplies only the test value.
That is a numeric comparison with reported limits, not a fault diagnosis.
Missing engine/VIN qualifiers remain unknown. Wrong UAS IDs cannot trigger a
correction, and a neighboring TID cannot inherit it.

| Source condition | Implemented interpretation |
| --- | --- |
| Selected MY2005 Equinox 3.4/VIN F and Malibu/Grand Am 3.5/VIN 8; `01/88/90` | Signed UAS millisecond values and both limits divided by 1,000; unit retained |
| Same scope; `A2..A7/0B/24` | Test count multiplied by 10; reported limits unchanged |
| Selected MY2006 Lucerne/DTS 4.6/VIN Y or DTS VIN 9; `31/A9/FD` | Signed kPa fields multiplied by 4 and clamped to -32.768..32.767 |
| MY2007 Solstice/Sky 2.0/VIN X; selected misfire MIDs | A3/A4/A5 source cylinder assignments are 3/4/2 |
| Exact historical year/engine/variant clauses in footnotes 8/9, or `3A/C0/31` | Equality with a limit can accompany failure; no passing/failure state inferred |
| MY2004 XLR/SRX 4.6/VIN A, or MY2011 Cruze 1.8/VIN H | Possible aliases, unavailable or unsupported tests remain distinct source facts |

No ID is rewritten. Footnote 5 names `3D/6C`; the row marked with that footnote
is `3D/C6/11`. Both observations return the conflict without a numerical validity
rule. Likewise the literal later-scope `Cololrado`/RPO/fuel labels remain source
claims. Open-ended era notes are not universal modern-GM support. Hybrid misfire
counting may use an autostop/autostart interval; EWMA and last/current-cycle
counts are not interchangeable lifetime totals or live rates.

The existing explicitly invoked TCP ELM reader now annotates CAN Service06 reads
with raw `can_monitor_response` records. Capture import and authenticated native
`diagnostics.query` observations preserve per-ECU MID/TID/UAS and all three raw
words, duplicates, negatives, malformed replies and incomplete ISO-TP streams.
No source unit table or manufacturer correction is selected during capture.
Previews contain at most four records per message with explicit truncation;
owner-scoped event inspection retains the full decoded raw records and exact
immutable input hash. For example:

```sh
python3 -m diagnostics.elm --host ADAPTER_HOST --port ADAPTER_PORT \
  --request 06A2 --save-capture --capture-owner local \
  --vehicle-ref my-car --dataset Chevrolet-Malibu --year 2005
```

Only run an explicitly selected request for the actual vehicle; the example's
claimed vehicle label does not validate fitment. The reader does not poll all
MIDs or automatically interpret manufacturer exceptions. A legacy Service06
reply uses a different layout. Physical adapters and Android Bluetooth/USB
transport remain unverified/unimplemented respectively.

If a capture index was built before the new CAN annotations, re-import the
original immutable JSON with `diagnostics.captures import FILE` to rebuild its
summary under the current decoder. Its content hash stays unchanged. Lookup
reports a stale/corrupt summary mismatch rather than silently repairing it.
Neither old nor new observation summaries establish fresh/completed monitors,
trusted measurements, healthy components or ECU programming support.

## Toyota Gen2 hybrid measurements and compact detail pages

[BETSY](https://github.com/alrighdee/BETSY/tree/8175c6807a05cb45b03eee94f7237fe504925ece)
provides an MIT-licensed independent Toyota reader and public capture files.
The [pins](betsy-pins.json) retain 83 file hashes, and
[NOTICE-BETSY.txt](NOTICE-BETSY.txt) preserves attribution. Project code is
inspected as data and is never executed. Reproduce its snapshot and index:

```sh
python3 -m diagnostics.toyota_hybrid fetch
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
```

The selected profile `betsy-nhw20-14` implements the documented 14-block NHW20
layout. The author reports a stock US 2009 Prius; 2004–2009 is a wider README
scope claim. Context lookups attach that claim to those years and the specific
source-tested-vehicle reference only to 2009. Neither is installed-ECU proof.
Gen1, Gen3, 7E2 battery reads, 15-block and spillover layouts remain outside
this decoder. Gen3-labeled device captures conflict with the source's
untested-Gen3 prose, and that issue is searchable.

There are 38 measurement/count definitions: SOC, current, 14 block voltages,
14 resistances, reported block count, auxiliary voltage, charge/discharge
control limits, delta SOC and three temperatures. Standalone `21CE`, `21D0`
and `21CF` reads use `7E3`/`7EB`. The reviewed combined read `21CED0CF` checks
the D0/CF tags at exact section boundaries. Current/voltage use offset binary;
temperature uses integer division before the offset. Source delta SOC is
`raw/2` percent, with only synthetic nonzero regression examples. Numeric
encoding ranges and the source's display bands are not health thresholds.

Five additional compact INF-field references cover `21C6`–`21CA` on
`7E2`/`7EA`. Only the documented 48-byte page layout is accepted. The unsigned
big-endian word at payload bytes 29–30 is retained as a detail value. Zero
means no nonzero value in that field. Page number/order does not establish
DTC ownership, and unknown codes retain no inferred meaning.

`diagnostic_toyota_hybrid(profile_id, request, response_ecu,
application_response)` exposes source-checked offline interpretation to AI.
Application bytes include `61` and the local-ID echo, after CAN/ISO-TP framing
has been removed. Header-off three-digit ELM length strings and arbitrary
padding are not application bytes. Exact echo, route and length checks retain
negative replies and reject incomplete or incompatible layouts.

The standalone reader can explicitly select the profile and retain a capture:

```sh
python3 -m diagnostics.elm --host ADAPTER_HOST --port ADAPTER_PORT \
  --request 21CED0CF --transmit-id 7E3 --receive-id 7EB \
  --toyota-hybrid-profile betsy-nhw20-14 --save-capture \
  --capture-owner local --vehicle-ref my-prius --dataset Toyota-Prius --year 2009
```

Use the actual backend owner's UUID instead of `local` for authenticated
helper queries. An operator-imported event can select
`"decoder_profile":"betsy-nhw20-14"` with its explicit route. No interpretation
is attached without selection. Native `diagnostics.query` observations expose
all 38 values as compact id/value/unit rows, plus counts, derived voltage sum
and spread, raw payload preview, source-profile ID and decode issues. Full
raw-field offsets/formulas are retained by owner-scoped `diagnostic_capture_event`;
native references queries expose the corresponding definitions. Existing
owner isolation and immutable raw hashes remain in force. Phone Bluetooth/USB
acquisition and deployment are separate work.

This stage adds 77 reference records: 38 metrics, five INF fields, 30 public
capture-file locators, one profile, one wider-year claim and two source issues.
The corpus now has 85,695 references; core OBDb counts are unchanged. The
source labels 25 capture files as device/real and five as synthetic; these are
author claims. One device-labeled file contains 54 normalized responses shorter
than their declared ELM length. They remain issues and are excluded from
complete-layout replay without guessed repair.

Verification replays 188 source-provided cases through standalone/combined
paths and 227 complete combined responses from the raw logs. It also checks
136 synthetic temperature vectors, all 65,536 raw temperature words, 1,024
scalar cases, 290 Python tests, 18 focused backend checks, six MCP stdio calls
and the actual CLI against a 14-command loopback TCP simulator. See
[toyota-hybrid-verification.json](../artifacts/obd-catalog/toyota-hybrid-verification.json).
Physical validation remains deferred to live use and does not gate preparation.
These supplemental definitions are outside the OBDb candidate denominator;
they do not turn the existing 50.7% year-inventory measure into full coverage.

## Additional sources and supplemental definition inventory

Readiness queries now return `additional_source_definitions` alongside the
OBDb preparation audit. Each family reports source definition records,
distinct parameter labels, source-profile counts, decode/quantity issues,
held source-year claims, required runtime selectors and attributed examples.
The report summary is `additional_source_inventory`. Rebuild after references:

```sh
python3 -m diagnostics.references index
python3 -m diagnostics.applicability build
python3 -m diagnostics.readiness build
python3 -m diagnostics.readiness query Subaru-Forester 2005
```

The original inventory contains four families, with explicit source claims for 19
priority nameplate/years. Family totals include records without a priority
model/year match. Repeated definitions for different ROMs remain distinct from
the number of parameter labels:

| Family | Definition records | Source profiles | Distinct parameter labels |
| --- | ---: | ---: | ---: |
| Subaru SSM | 9,944 | 63 exact ROM profiles | 158 |
| GM VPW PID | 195 | One logger scope, not one installed controller | 195 |
| OBD2 Logger | 69 | Two vehicle profiles | 69 |
| BETSY Toyota | 38 | One selected layout | 38 |

For example, the US MY2005 Forester source labels span six ROM profiles and
948 definition records, of which 936 have supported decode/quantity fields.
These are source-scoped candidates requiring the remaining evidence audit;
they do not pass the OBDb preparation policy automatically. Source years are
not extended when absent. Subaru selection still needs the exact ROM ID,
advertised capability bit and an appropriate SSM2 K-line interface. GM's
`OS=all` marker supplies no nameplate/year range, so all 195 GM records remain
unscoped in this year inventory. Runtime identity matching and hardware
evidence are separate from preparing definitions.

The [US MY2004 Subaru brochure](https://xr793.com/wp-content/uploads/2020/02/2004-Subaru-Forester.pdf)
describes the 2.5 XT turbo on PDF page2. A new review holds 474 definitions
from three logger ROM profiles labeled US MY2003 Forester XT pending year
review. It preserves their labels/IDs and does not silently move them to 2004.
The brochure supplies product facts, not a corrected ROM/year map or an
exhaustive negative production census. Existing MY2001 US WRX review flags
remain separate from the normal MY2001 Impreza RS source profile.

[Mearman OBD](https://github.com/Mearman/obd/tree/0639a2b509343fee383fa29b041c7d02d04234f3)
is an MIT-licensed Node CLI/offline web reader. Six selected files support two
application capability references and 29 `reader_app_unit_route_reference`
records: nine Focus and twenty Ranger module routes. Each retains its origin
note, source diagnostics/bus claim and unknown model-year/engine scope.
Attribution is retained in [NOTICE-Mearman-OBD.txt](NOTICE-Mearman-OBD.txt).
Response addresses, bus placement and session requirements are not promoted
to observed facts. No automatic scan, session or metric definition is added.
For AI/helper lookup use, for example, `diagnostics.query` references with
`query="mearman-obd:ford-focus:abs"` and empty dataset/year, or the MCP
`diagnostic_reference_search` with that query and the route-reference kind.
Per-unit source/inference notes and separate protocol/session metadata are
useful design patterns for later live connections.

The [PCM Hammer supported-PCMs page](https://pcmhammer.github.io/users/supported-pcms)
explicitly discloses Google-AI origins for much of its vehicle information.
Its provenance warning is registered and searchable. Its broad model/year
tables are excluded from positive applicability evidence; the separately
pinned source-code OS mappings and logger definitions remain available.

There are now 62 registered source families and 85,728 reference records.
This stage adds 33 references: 29 routes, three application/source-quality
reviews and one manufacturer fact review. Validation passes 299 Python tests,
18 focused backend checks and 13 MCP stdio calls, with all 3,402 materialized
audit slots checked. See
[supplemental-inventory-verification.json](../artifacts/obd-catalog/supplemental-inventory-verification.json).
The OBDb preparation denominator and percentages are unchanged. This inventory
does not establish complete module/engine coverage or the 80% target, and
physical validation remains deferred to live users.

## Selected ScanGauge Ford and GM recipes

The public [ScanGauge vendor catalog](https://www.scangauge.com/support/x-gauge-commands/)
and [coding reference](https://www.scangauge.com/wp-content/uploads/dlm_uploads/2016/09/XGaugeCoding.pdf)
add 83 selected numeric recipes: 14 Ford/Lincoln/Mercury PWM, 18 Ford CAN,
10 Ford 7.3L diesel, 23 Ford 6.0L diesel, 9 GM VPW and 9 GM CAN.
Numeric request/filter/bitfield/conversion facts
and independent summaries are tracked; original copyrighted pages/PDFs stay
in local ignored evidence. Their publication is not a grant to redistribute
the vendor's prose, artwork or complete compilation.

```sh
python3 -m diagnostics.xgauge fetch
python3 -m diagnostics.xgauge decode --arguments '{"recipe_id":"ford-73:eot","protocol":1,"transmit_id":"C410F1","response_ecu":"C41110","application_response":"6213104E20"}'
```

The synthetic example returns 320°F using the source recipe. Supply positive
service/PID application bytes without CAN, ISO-TP, PWM header or CRC bytes.
The parser accounts for the vendor's internal three-byte prefix, decimal
flags and signed additive term. Values use exact rational arithmetic, without
emulating device integer division, rounding or wraparound. The explicit
protocol/header and vendor response-filter rule are required; a CAN filter
can allow several response IDs and does not establish an exact installed ECU.

The same PID can have different 7.3L/6.0L conversions. Boost recipes need an
explicit `boost_zero_psi` from the source's 10.8–15.0 psi table, in 0.1 psi
steps; a missing baseline yields no value. Two 6.0L quantities require an
explicit MY2005-or-later claim. The PWM/CAN fuel-level scale and VREF unit remain
under review and return no value. Ford CAN 1E1C high-bit values are held for
signedness review: unsigned ScanGauge math conflicts with a pinned signed
OBDb formula. Positive words agree after Celsius/Fahrenheit conversion; this
does not establish older-vehicle fitment. Negative/truncated/mismatched responses
remain distinct. Undocumented special, HEX and ON/OFF flags are excluded.

The MCP `diagnostic_xgauge` interprets supplied bytes after checking the
original pinned vendor evidence. AI/helper native `diagnostics.query` can
retrieve `xgauge_metric_reference` and `xgauge_source_issue` references; for
example query `xgauge_metric_reference ford-60:eot` with empty dataset/year.
The native helper does not execute this new decoder or acquire a car reply.
Exact US year/engine/ECU bindings remain unknown; none of these engine-only
recipes is fanned out across the year inventory. The corpus now has 65
registered source families, 62,293 core definitions, 85,869 references and
46 default MCP tools (51 with owner tools).

GM VPW uses protocol2 and requires an exact physical response header:
6C10F1 requests pair with 6CF110, 6C18F1 with 6CF118. PCM Hammer source
independently supports destination/source reversal; the conflicting generic
ScanGauge PDF header remains a source issue. Optional request suffix `01`
stays an unselected alternative; it is not part of the positive PID echo.
The Allison and V6/V8 qualifiers remain attached to recipes.

Six older Ford/GM cards expose 50 unique conditional recipe references
(119 appearances), with no recipe assignment to EPA configurations. Toyota
and Honda older cards keep explicit source gaps. UltraGauge contributes
11 selected scope/device facts; its control fields are not generic ELM
commands. See [vendor terms](NOTICE-Vendor-Reader-Facts.txt) and the
[coverage matrix](COVERAGE-MATRIX.md).

The preceding OEM-reference validation passed 340 Python tests, 14 focused backend checks and 148 actual
MCP stdio calls. Retained original evidence, 26 card inputs, 371 readiness
inputs and all 3,402 context inputs were checked. See
[oem-cohort-verification.json](../artifacts/obd-catalog/oem-cohort-verification.json).

## Concrete coverage planning

The user retired the 80% target. The active [coverage plan](COVERAGE-PLAN.md)
and [machine-readable scope](coverage-plan.json) use named batches and
explicit functions. The initial older-car batch is 16 cards: eight named
vehicles at MY2000 and MY2005, with 130 EPA inventory configuration rows.
Two later batches use MY2010/2015 and MY2020/2025 checkpoints. These are
research cards, not promises of all variants or intervening years.

Each card will enumerate conditional common diagnostics and 24 engine
quantities, then specific sourced OEM and module functions. Definition
preparation, implemented acquisition and later live evidence remain separate.
Current inventory percentages remain descriptive; no overall completion
percentage or physical-test prerequisite applies to this plan.

## Named coverage matrices and selected core measurements

The [coverage matrix](COVERAGE-MATRIX.md) now materializes all 48 planned
nameplate/year cards: 407 retained EPA configuration rows, including 130
rows on the 16 older-first cards. The cards expose common workflow status,
24 shared standard formula references, request-level source-year candidate
counts, adapter gaps and separate transmission/ABS/SRS/body tasks. They do not
extend to intervening years or establish installed engine/ECU support.

Twenty common formulas pass preparation checks; four retain source-review
flags. The arithmetic comparison checks 165 synthetic vectors across the
24 formulas, not independent vehicle measurements. Pinned OBDb null policies
for zero fuel level, maximum speed and upper RPM differ from python-OBD's
numeric conversion. Timing direction prose also requires review. The source
value remains unchanged; reference arithmetic alternatives are never selected
silently. Original source/license bytes and compiled definition equality are
checked before the new `diagnostic_core_metric` MCP interprets supplied
application bytes. See [NOTICE-Standard-Core.txt](NOTICE-Standard-Core.txt).

```sh
python3 -m diagnostics.references index
python3 -m diagnostics.coverage_cards build
python3 -m diagnostics.coverage_cards query Toyota-Camry 2005
python3 -m diagnostics.standard_core decode --request 0105 --application-response 41057B
```

The synthetic coolant example returns 83°C and makes no healthy or fitment
claim. `diagnostic_coverage_card` retrieves a compiled card. Authenticated
native AI/helper `diagnostics.query` uses operation `coverage_card` with exact
dataset/year and an empty query; lookup does not recheck build-time inputs.
The 24 `standard_core_metric_reference` and four `standard_core_source_issue`
records remain searchable separately. They are a subset audit of existing
definitions, not new unique sensor types.

Stored and pending faults now have read-only protocol-aware interpretation.
CAN permanent faults are interpreted; legacy Service0A remains unreviewed.
Frame00 supports exact PID/frame matching, cause DTC, support bitmaps and the
24 pinned core formulas. Additional manufacturer frames stay raw. Automatic
same-ECU/frame/route cause/support/quantity joins and native freeze-frame formula execution
remain separate tasks. Four shared source issues retain their original values
and unselected alternatives. Physical vehicle access is not a preparation gate.

The earlier emissions verification passed 333 Python tests, 14 focused backend checks and
59 actual MCP stdio calls against retained sources. It checks seven fault-source
inputs, all 24 Scapy frame bindings, 23 coverage-card inputs, 371 readiness
inputs and all 3,402 context input records. The corpus contains 63 source
families and 85,811 references. MCP exposes 44 default tools or 49 with owner
tools. Proof: [emission-fault-verification.json](../artifacts/obd-catalog/emission-fault-verification.json).

## Classic emissions faults and freeze frames

`diagnostic_decode_emission_faults` takes a classic ELM protocol 1..9, an
explicit request (`03`, `07`, `0A` or one `02 PID frame`) and exactly one of
application `payload` hex or ATH1 `text`. It opens no connection and verifies
retained source/license hashes. For example:

```python
from diagnostics import catalog, mcp
mcp.call('diagnostic_decode_emission_faults', {
    'protocol': 6, 'request': '03', 'payload': '43010133'
}, catalog.DEFAULT_ROOT)  # one stored P0133, not a repair diagnosis
mcp.call('diagnostic_decode_emission_faults', {
    'protocol': 6, 'request': '020C00', 'payload': '420C002080'
}, catalog.DEFAULT_ROOT)  # 2,080 rpm in frame00; storage validity unestablished
```

CAN lists require an exact reported count and two bytes per nonempty code.
Transport padding is removed by ISO-TP; excess application bytes are decode
issues. Legacy03/07 replies are separate seven-byte fragments, each with three
slots and no count/sequence byte. Empty 0000 slots are retained without being
reported as codes. Fragments, duplicates and ECUs are never silently merged.
An empty fragment does not prove the response set is complete. Missing replies,
negative replies and NRC78 do not establish a zero-fault report.

Freeze-frame requests and positive replies must match PID and frame number.
Frame00 PID02 distinguishes a reported cause from 0000 (no stored frame);
other readings can be invalid when no frame is stored. The interpreter does
not join separate events to establish this validity. It retains actual42
context while applying shared PID arithmetic, without manufacturing a41 reply.
Nonzero manufacturer frames and unreviewed PIDs remain raw. Service02 support
bitmaps do not establish Service01 support. Truncated/malformed/negative and
unmatched per-ECU replies remain visible; incomplete ISO-TP streams stay separate.
Legacy ATH1 parsing retains the existing three-byte-header/unchecked-checksum
assumption. No UDS three-byte codes, inspection verdict or healthy range is inferred.

Owner capture summaries now expose bounded `dtc_observation` and
`freeze_frame_observation` previews through MCP owner search and authenticated
native `diagnostics.query` operation `observations`. Full owner inspection keeps
raw replies, slots and provenance. Native summaries do not execute freeze-frame
formulas or recheck raw/source files. Reimport the original immutable capture
to refresh its derived index after a decoder change; stale Python indexes are
rejected.

The separate native `diagnostics.phone_analysis` tool now interprets retained
Service02 events on demand through both the authenticated AI turn and helper
endpoint. It first verifies owner and raw-capture hash; the caller supplies only
`capture_id`, `event_index` and `message_offset`. Retention accepts canonical
read-only `02 PID frame` requests, including support blocks, unreviewed PIDs and
additional manufacturer frames. It sends no commands and saves no derived record.

For frame00 quantities, `interpretation` preserves the supplied-response Python
formula result and original42/PID/frame payload. `selected_value` additionally
requires exactly one earlier cause request/reply reporting a stored frame, and
an earlier ordered Service02 support chain, in this capture with the same full
reported ECU address/protocol/frame. Another ECU, Service01 support, future
context, duplicate attempts, incomplete streams or out-of-order bitmap chains
cannot establish that join. `cause` and `support` expose the context checks.
Cause0000, missing/unsupported/malformed evidence, negative/pending responses and
source-null candidates remain distinct from numeric zero. Nonzero manufacturer
frames have no reviewed quantity layout. All four standard-core source-review
issues and their arithmetic alternatives remain visible. Reported routes and
installed identity remain unverified, and legacy checksum bytes stay unchecked.

Native Service02 execution requires the retained source root configured through
`GARAGEAID_DIAGNOSTICS_ROOT`: every file/hash in `emission-fault-reviews.json`,
plus the standard-core source/license files, SAEJ1979 provenance and matching
compiled definitions in `catalog.sqlite3` for a selected quantity. Layout
verification is exposed in `freeze_frame_source`; formula verification is
separate in `formula_source_integrity_verified`. Missing or altered evidence
returns unavailable while the original `raw_pending_decode` receipt stays intact.
The redistributable priority pack omits the SAE J1979 PDF and some Scapy layout
inputs, so that pack alone does not execute this tool's Service02 path. The PDF
remains external evidence; its public mirror does not grant redistribution rights.

Run the generated parity/join cases with `cargo test --manifest-path
backend/Cargo.toml --lib freeze_frame`. With the full pinned retained source root,
run the normally ignored source/authentication checks explicitly:

```sh
GARAGEAID_TEST_CATALOG=/path/to/retained/obd-catalog cargo test --manifest-path backend/Cargo.toml retained_freeze_sources_owner_hash_and_python_parity -- --ignored
GARAGEAID_TEST_CATALOG=/path/to/retained/obd-catalog cargo test --manifest-path backend/Cargo.toml freeze_frame_authenticated_ai_and_helper_preserve_context_and_integrity -- --ignored
```

These are synthetic supplied-response checks, not physical vehicle validation.
Later consented connections and problem reports supply physical validation.
The generic ELM transport remains conditional on actual adapter and
vehicle protocol support; phone Bluetooth/USB acquisition remains open.

Source review and independent wire facts are in
[emission-fault-reviews.json](emission-fault-reviews.json), with attribution in
[NOTICE-CAN-Monitor-Sources.txt](NOTICE-CAN-Monitor-Sources.txt). Five separate
layout references are searchable as `emissions_fault_layout_reference`; they
add no unique vehicle-specific sensors or compatibility claims.

## Older Toyota app research and supplied adapter parameter reports

[ELMScan JDM Diagnostics](https://elmscansoft.ru/applications/elmscan-toyota)
claims Toyota/Lexus/Scion vehicles built 1998–2010 across several markets,
including the US. Its selected module/read-function claims and
[initialization requirements](https://elmscansoft.ru/articles/faq) are indexed
as three app references. These build-year claims do not establish exact US
model-year/engine/ECU applicability. Six older Toyota cards link the research
references while retaining enhanced-definition gaps.

The official public APK was inspected as an archive and static native symbols.
Its arm64 library exposes 13 named Toyota ECU classes and 94 ECU JNI exports;
these are architecture observations, not sensor definitions or supported-car
counts. No portable metric-definition file was recovered by this inspection.
The library was not executed. Original APK/library bytes remain local evidence.

`diagnostic_elm_parameters` interprets a supplied `AT PPS` reply after verifying
the retained ELM327DSL v2.3 reference. For example, MCP arguments are:

```json
{"text":"AT PPS\r1A:08 N 1B:0A F\r>","version_claim":"ELM327 v1.5"}
```

The reported enabled PP1A maps to a stored 20 ms candidate; disabled PP1B
has no selected timing candidate. The manufacturer factory reference is 25 ms.
The report does not prove active timing: these parameters take effect after
defaults restoration. PPS lists unsupported slots too, so a complete report
or claimed adapter version is not command/electrical-support evidence. The
interpreter performs no configuration write, reset or vehicle request.

Owner capture schema1 optionally accepts `adapter_parameter_snapshot` alongside
the existing fields, containing `observed_at`, `text` and optional
`version_claim`. The complete original report remains immutable. Derived
`adapter_parameter_observation` summaries reach native AI/helper observations;
they retain missing/disabled slots and malformed reports without discarding
vehicle replies. Derivation here does not recheck the reference document;
`source_evidence_verified_here=false` remains explicit. MCP interpretation
checks the document, but neither path authenticates the adapter or vehicle.

Two OBDLink transmission-document unit/formula conflicts are indexed as held
app-source review items. Their formulas are not imported as executable metrics
and do not replace selected values. UI min/max fields remain display settings.
Source terms: [NOTICE-Vendor-Reader-Facts.txt](NOTICE-Vendor-Reader-Facts.txt).

The preceding adapter stage passed 345 Python tests, 14 backend checks and 161 MCP calls.
All 48 cards, 28 card inputs, 371 readiness inputs and 3,402 context records
were checked. The corpus has 65 registered source families, 62,293 core
definitions and 85,869 separate references. That stage exposed 45 default tools or
50 with owner tools. See
[elm-parameter-verification.json](../artifacts/obd-catalog/elm-parameter-verification.json).

## Source-year OEM quantities and exact read-plan interpretation

Each named card now has `source_replayed_OEM_data`, separate from the selected
vendor profiles in `OEM_live_data`. The 48 checkpoints contain 2,555 existing
enhanced metric/year candidates: 2,526 pass source-data preparation and 29
retain review gates. The selected transmission-temperature list contains
24 entries using 15 existing signal IDs on 17 cards. These are source-year
candidates, with no assignment to EPA configurations or adjacent years.

Selected entries retain source format, request/filter, exact selector,
preparation gates, unit, source/hash/pointer/license and runtime gaps. The
compiled replay counts are labeled as such; native lookup does not replay
the original fixtures. Source null policies and debug/year filters remain
visible. The wider enhanced inventory remains searchable in read plans.

`diagnostic_plan_metric` requires the exact dataset/year/signal_id/command_id
tuple and a supplied protocol/transmit/response route. It verifies original
formula/license bytes and compiled definition equality, evaluates preparation
gates, checks service/PID echo and applies the original decoder to quantity
bytes. For the retained 2010 CR-V example, MCP arguments are:

```json
{
  "dataset": "Honda-CR-V",
  "year": 2010,
  "signal_id": "CRV_ATF_T",
  "command_id": "DA1D.1D.222201",
  "protocol": 7,
  "transmit_id": "18DA1DF1",
  "response_ecu": "18DAF11D",
  "application_response": "622201FFFFFF8000000002C00000029C09245000341A267A331F946460558B0000000000000000"
}
```

This upstream example yields 45°C. The source uses bit offset208 in signal
data after removing the positive service/PID echo. It is not a current car
measurement. Missing/ambiguous selectors, wrong routes, framing, echo and
truncation fail explicitly; negative and pending replies remain distinct.
Source preparation conflicts yield no selected value. A source without an
exact receive filter retains that unknown rather than an inferred +8 route.
Session/outgoing-extension contexts remain held where required. Protocol
alternatives 6/8 or 7/9 do not prove a bitrate. No automatic poll occurs.

The interpreter handles an exact retained plan, preserving its own source
arithmetic and policies; it does not select a ScanGauge/UltraGauge/OBDLink
alternative. Physical validation, installed-ECU/engine/transmission fitment
and healthy limits remain unestablished. Native helper/AI card queries expose
the descriptors; they do not execute this additional MCP decoder.

All 24 selected entries agree with expected values from original retained
upstream captures after file/manifest hash and pointer checks. Current proof
passes 352 Python tests, 14 backend checks and 185 actual MCP calls, with
58 card inputs, 371 readiness inputs and 3,402 context records checked. MCP
now exposes 46 default tools or 51 with owner tools. The source-family, core
definition and reference totals remain65, 62,293 and 85,869; selecting existing
definitions did not manufacture a new source family or sensor count. See the
[matrix](COVERAGE-MATRIX.md#source-year-enhanced-data-audit),
[terms](NOTICE-OBDb-Selected-Measurements.txt) and
[proof](../artifacts/obd-catalog/plan-metric-verification.json).


## Android Wi-Fi/TCP standard snapshot

Open **Devices → OBD-II**, select a saved car or add a named car, connect the
phone to the adapter Wi-Fi and enter its IPv4 address and TCP port. **Discover
ECUs** initializes volatile ELM framing, reads `0100` and asks `ATDPN`. Select
one reported protocol/full ECU response header explicitly, then **Read and
save** starts a fresh connection and checks that protocol and the selected
address's support again. No automatic connection occurs when the screen opens.
The port default is an editable convenience, not an adapter capability claim.
TCP requires no new permissions. The same finite plan is also available through
Classic SPP, the named OBDLink CX BLE profile and selected FTDI USB bridges; see
the capability matrix and USB section below.

The finite plan follows the selected ECU's `0100` → `0120` → `0140` support
chain only when its preceding range advertises continuation. It conditionally
requests all 24 named core quantities in `standard-core-reviews.json`. Another
ECU's bitmap never contributes support. A clear bit is unsupported; a missing,
ambiguous or malformed chain remains unknown. Each quantity reports its status
and retained event index, including no data, negative response, response pending
and interrupted reads. These are acquisition states, not numerical or healthy
measurements. Existing readiness, VIN/CALID/CVN, stored/pending faults and
selected frame00 reads remain; CAN protocols also request permanent faults.

Commands use standard functional addressing and retain all returned addresses;
selection filters the support plan and interpreted responses rather than
asserting physical ECU identity or establishing an OEM session. Complete CAN
11/29-bit and legacy three-byte headers stay distinct. Legacy checksums remain
unchecked. OEM routes and universal PID support are not assumed.

TCP accepts only literal IPv4 endpoints with a three-second connect bound. All
profiles use an eight-second command bound, a 90-second session bound and
8 KiB per reply. A session stops after its bounded raw budget to keep JSON
within the 256 KiB upload limit. Cancellation closes the transport and saves
completed replies plus any unfinished quantity response in private,
account-scoped phone storage. Setup command attempts are retained separately,
including unfinished `0100` and `ATDPN` replies, without assigning an unconfirmed
vehicle protocol. Initial discovery also saves its raw attempts. Its acquisition
claim has no selected ECU; the protocol is null until confirmed. Discovery and
interrupted setup-only captures may contain zero vehicle events; both require
a bounded raw setup trace. Failure text preserves the
recovery instruction, including a changed protocol requiring fresh discovery.
**Cancel operation; keep received evidence** and closing
the dialog preserve that partial capture. A later reconnect starts a fresh
support plan, without appending to or replaying the old capture. No arbitrary
command, fault-clear, actuator, OEM session, persistent parameter-write or
flashing API is exposed.

**Send capture to GarageAid** is a separate action. Restore internet after
reading if the adapter Wi-Fi has no internet; failed upload leaves the private
local copy available for retry. Local archives preserve earlier snapshots,
while the current screen exposes the latest snapshot for retry. An archive
browser and platform Wi-Fi network binding are not implemented.

The authenticated endpoint `POST /v1/diagnostics/captures` accepts bounded
read-only snapshot claims, derives owner from server authorization and rejects
caller-supplied `owner` or path fields. It publishes a private immutable
schema1 JSON file at `captures/<capture_id>.json` and an independent
`phone-captures.sqlite3` receipt index. The content hash includes the assigned
owner. Repeated uploads of identical content are idempotent. Private uploads use
`GARAGEAID_DIAGNOSTICS_DATA_ROOT` (default: the work-root path with `.diagnostics`
extension); source evidence still uses `GARAGEAID_DIAGNOSTICS_ROOT`. No service was
deployed here. See the migration guide above for existing capture directories.

Native `diagnostics.query(operation="phone_captures", query="", dataset="",
year="")` lists up to ten owner receipts. Use a complete capture ID as query
to retrieve original events with the file hash and owner checked. These results
are `raw_pending_decode`, retain supplied vehicle/protocol claims and establish
no ECU binding, complete fault list or healthy verdict. List summaries retain setup counts rather than raw traces; an exact capture-ID
query returns the hash-checked full trace. The native query never opens an
adapter connection. This operation is included in the native model
tool registry as well as the helper's direct tool path.

For captures containing vehicle events, owner-scoped MCP
`diagnostic_capture_event` can inspect the saved schema1 raw file immediately,
including per-event parsing, without a summary index. Setup-only captures have
no vehicle event to interpret; use the native exact-ID capture query for their
raw trace. An operator can separately run:

```sh
python3 -m diagnostics.captures --root artifacts/obd-catalog import \
  artifacts/obd-catalog/captures/CAPTURE_ID.json
```

That explicit import populates the compiled `observations` index; a malformed
raw stream may fail decoding while its raw phone receipt remains inspectable.
There is no background import or automatic source-formula assignment. The
separate [owner phone-reading tool](#owner-phone-reading-analysis) provides
on-demand native interpretation of24 reviewed Service01 quantities without
writing derived observations.

Verification uses a real local TCP simulator, authenticated backend tests and
cross-language Python inspection/import. Android compilation, unit tests,
APK packaging and lint pass. Screen rendering and on-device integration were
not verified: the fresh emulator cannot access KVM. No attached owner phone,
physical adapter or vehicle was used. See the retained
[phone verification](../artifacts/obd-catalog/phone-path-verification.json).

The original phone stage passed 352 Python tests, 18 distinct focused backend checks,
33 Android unit tests (six socket-simulator cases), APK packaging and lint.
The retained source/card regression replays 185 MCP calls; three additional
owner-scoped stdio calls verify raw event access, a sourced coolant conversion
and cross-owner denial before summary import. These are software checks only.


## Honda system families and selected local numeric interpretation

Three additional sources are registered: HondaDiagnosticSuite, ArduinoHondaOBD
and Honda-ECU-Data. The latter two describe dedicated proprietary Honda DLC
readers/ELM emulators; neither has a detected repository license or an exact
US 2000/2005 Civic/CR-V engine binding. Their source-code/metric tables are not
ported. Their independently summarized architecture facts are searchable as
`reader_app_capability_reference`.

HondaDiagnosticSuite is pinned at `60d26aed0434fec9b1a7f1da6e9c32cab18a225d`.
The public source contains an unencrypted SQLite database derived from HDS
3.105.12. Its README expressly separates its GPL code grant from Honda's
original database rights. The original 21 MB database and source/license files
are ignored local evidence, not redistributed with this repository. We index
182 independently expressed system-family/protocol/address/count references
and one aggregate inventory. OEM DTC descriptions, help text, state prose and
the database corpus are not copied into the reference catalog. Bounded local
queries expose selected technical identifiers and numeric facts for a chosen
source selector.

The actual inventory has 67 VCAN, 58 VKWP, 55 HONDA and 2 VVAG systems. These are
source system identifiers, not discovered ECUs, vehicles or model-year coverage.
The older HONDA/DIAG-H engine/CVT lane does not become VKWP because both use a
K-line wire. ELM compatibility remains conditional for CAN/KWP; a dedicated
Honda DLC-to-ELM translator is different hardware. No automatic module scan,
init/session, security access, actuator or flash operation is added.

There are 25,833 part rows, 18,461 unique `(system,identifier,signal)` selectors
and 18,421 unique `(system,signal)` IDs. These counts must not be described as
25,833 compatible sensors. No selector is assigned to an EPA configuration or
2000/2005 Civic/CR-V. The 12 planned Honda cards link the inventory as a research
lead and keep engine/ECU/year binding unknown. Other named-card and core
formula counts remain unchanged.

Two read-only offline tools are available:

- `diagnostic_honda_signals(system, query?, identifier?, limit?)` searches a
  named source system, with at most 20 results. It returns identifiers, symbols
  and source unit claims, without exporting OEM descriptions. Querying local
  source descriptions does not return the description corpus.
- `diagnostic_honda_signal(system, identifier, signal, protocol,
  application_response, converter_id?)` checks the selected source and license
  hashes, validates exact positive service/identifier echoes or a related
  negative reply, extracts declared masked parts and interprets selected
  numeric converters. It accepts supplied application bytes only, without an
  adapter connection. VCAN expects 22/62 and protocols 6..9; VKWP expects 21/61,
  byte-sized LIDs and protocols 4/5. These are family gates, not observed
  protocol or receive-route validation.

For example, source selector `CANFI/9744/6258` (`ECT`) has a 54-byte DID body
and uses its byte11 with `x-40 degC`. A54-byte synthetic body containing 123
at that offset gives 83°C through the exact supplied reply `62 26 10 ...`.
This demonstrates a selected formula; it does not identify a connected engine.
The source `CANCVT/8961/3667` (`TATF`) is a separate36-byte group, byte26,
using its own source converter. No Civic/CR-V year is inferred from its name.

Linear, reciprocal, two-input and piecewise-linear numeric equations are
implemented independently. The decoder preserves source floating coefficients
and right-sided step-map behavior. Ambiguous converter/unit choices, missing
coefficients, zero divisors, map values outside the source domain, unsupported
equation3, absent units, source states, source packet-length conflicts, short
payloads and invalid parts/masks are held with raw data/reasons. Source
fallback zeros are not promoted to measurements. Raw-only fields retain raw
integers. The numeric range is not a healthy range.

Native `diagnostics.query(operation="references", ...)` exposes family and
inventory references to the AI/helper. Native `diagnostics.honda_read` now
interprets the reviewed VCAN/VKWP exact-selector path and proprietary9600 rows
over supplied bytes, or reads one authenticated owner capture. See
[Honda checkpoint preparation](HONDA-CHECKPOINTS.md) for arguments, pinned
source prerequisites, owner upload boundaries and remaining issue gaps.
Use `honda-suite:inventory` or an exact system reference such as
`honda-suite:ACL`. The source/local-query boundary and missing vehicle mapping
stay attached to results.

Verification: 360 Python tests, 18 focused backend checks, 185 retained-source
regression MCP calls and 15 new stdio MCP calls. An original-source structural
audit tried one repeated-byte synthetic reply for each 18,461 selector: 8,381
produced numeric candidates; the rest retained blocked/raw/state conditions.
That audit is not a differential test against Honda DLLs, an exhaustive
conversion-correctness proof or physical validation. Four explicit supplied
source cases cover engine/CVT/body temperature and a KWP voltage field.
See [Honda proof](../artifacts/obd-catalog/honda-path-verification.json) and
[structural audit](../artifacts/obd-catalog/honda-structural-audit.json).


## Android Bluetooth transport profiles

In **Devices → OBD-II**, explicitly select **Bluetooth Classic · ELM SPP** or
**BLE · OBDLink CX**. This is an advanced adapter setting, separate from initial
setup. Explain and request Nearby devices access only here. Android 11 requires
location permission for scanning; the app does not derive physical location.
Denied access leaves Wi-Fi available. **Open GarageAid permission settings**
opens this app’s settings; choose Permissions and allow Nearby devices (or
Location for Android 11 scanning), return and retry. This also recovers when
Android stops showing a permission prompt after repeated denial.
Permission approval alone never scans, pairs, reads a vehicle or uploads data.

Choose a paired device, scan for nearby devices, or enter a known Bluetooth
address. Scans are bounded to 12 seconds for Classic and 8 seconds for BLE,
with at most 64 entries; names do not establish adapter identity. **Pair selected
adapter** starts Android's explicit pairing flow. It waits at most 30 seconds;
cancelling the app's wait may leave the OS pairing dialog open. CX can also
prompt for pairing when subscribing to its encrypted notification channel;
the vendor limits new bonding to the first five minutes after power-on.

| Profile | Required interface | Vehicle protocol scope |
| --- | --- | --- |
| Wi-Fi ELM TCP | Literal IPv4/port, ELM ASCII replies | Detected ELM protocols 1–9 |
| Classic ELM SPP | Paired device, secure RFCOMM SPP UUID `00001101-0000-1000-8000-00805f9b34fb` | Detected ELM protocols 1–9, if actually supported |
| OBDLink CX BLE `obdlink_cx_fff0` | Service FFF0; FFF1 notifications and CCCD; FFF2 acknowledged writes | ISO/KWP and CAN, ELM protocols 3–9; no J1850 |
| Other BLE layouts | Unsupported until a separate sourced profile is added | Never inferred from a name or ELM version |
| USB OBD | FTDI 0403:6001/6015 single serial interface | Explicit UART rate/consent; other bridges and hardware validation remain open |

Bluetooth connections are explicit and finite. Classic connection establishment
is bounded to 12 seconds and blocking writes to three seconds. BLE serializes
connection, service discovery, profile validation, CCCD subscription and writes;
each GATT callback has a 12-second bound, while an ELM command's eight-second
bound includes its write acknowledgement. Default-MTU writes use chunks of at
most 20 bytes. A failed write acknowledgement still retains notification bytes already
received. Poll timeouts wait on wake signals; payload bytes remain in a
synchronized queue until consumed. Notification and Classic fragments feed the
same prompt/framing parser, per-ECU support plan and raw-retention path as TCP.
A callback queue has 16 entries; each byte queue has a 16 KiB ceiling. Overflow,
disconnect, missing/rejected callbacks, unsupported properties and permission
loss fail visibly rather than selecting another profile. Bluetooth addresses
are kept in local adapter preferences; capture metadata labels the selected
profile as unverified without copying the address.

Cancelled or interrupted reads preserve received setup/vehicle evidence in
private storage. An explicit retry creates a new connection and repeats support
discovery; it never resumes or replays the previous command stream automatically.
Upload remains a separate owner-authenticated action. Tests use simulated
Classic streams and GATT callbacks, including partial disconnects, cancellation,
write deadlines, profile rejection, bounded queues and fresh reconnect. They do
not establish physical adapter compatibility or OS pairing-dialog behavior.

Profile evidence reviewed 2026-12-08:

- [OBDLink CX developer notes](https://support.obdlink.com/support/solutions/articles/43000746707-obdlink-cx-adapter-notes), modified 2025-07-16: UART UUIDs, encrypted bonding, default ATT MTU and supported protocol families.
- [Android Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions): runtime Nearby devices and Android 11 scan permission requirements.
- [Android Bluetooth connections](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices): RFCOMM connection, explicit pairing and close-to-cancel behavior.

These references supply interface facts, not redistributed proprietary software
or a promise of every OBDLink feature. Preparation remains read-only: no fault
clearing, coding, actuator or programming commands are exposed.


## Android USB serial OBD acquisition

Devices → OBD-II → **USB · FTDI serial ELM** lists attached devices with their
Android attachment address, VID/PID, profile and permission state. Choose one
supported device explicitly. Identical bridges remain separate rows; GarageAid
does not select the first match. Unsupported rows remain visible but disabled.
Only a single vendor-class interface with one full-speed 64-byte bulk endpoint
in each direction is accepted. Video-class and composite devices are excluded;
no camera interface is opened, claimed or reset. The existing USB camera path
and camera permissions remain separate.

| Prepared bridge profile | VID:PID | UART choices | Vehicle-protocol scope |
| --- | --- | --- | --- |
| FT232R-compatible single serial interface | 0403:6001 | 115200 / 38400 / 9600, 8N1, no flow control | Conditional ELM protocols 1–9 |
| FT-X-compatible single serial interface | 0403:6015 | Same explicit choices | Conditional ELM protocols 1–9 |

VID/PID establishes only a prepared USB bridge lane. It does not prove an ELM
interpreter, OBD wiring, a particular adapter model or vehicle compatibility.
Use the UART rate documented for the actual adapter. The initial 115200 value
is explained in the UI; 38400/9600 are explicit alternatives, without automatic
baud probing or command replay. Unknown bridges, customized IDs, multiport
FTDI, high-speed endpoints and other serial drivers remain unsupported.

**Grant USB access** explains and requests Android consent for only the selected
attachment. It does not open the serial port, connect to an ECU, record media or
upload. A unique immutable permission action routes its result to the selected device
and checks current Android permission without relying on mutable fill-in extras.
Its scoped receiver ignores another device's result and is removed on grant, denial,
timeout or cancellation. Denial offers the same explicit grant action again.
Android may still show its permission prompt after GarageAid stops waiting;
dismiss it before retrying. No broad storage, location or camera grant is added.

**Discover ECUs**, ECU selection and **Read and save** then use the same finite
planner and immutable raw retention as TCP/SPP/BLE. Each operation claims only
its selected serial interface with `force=false`, opens a fresh connection and
releases it afterward. Late detach-listener registrations are closed even if
detach already closed the connection. FTDI controls configure the UART, not vehicle parameters.
Each read receives one USB packet and strips its two FTDI status bytes; payload
is queued within 16 KiB. UART overrun/parity/framing/break errors and their received payload are
published atomically: reads fail visibly while the raw prefix remains drainable.
USB polling runs on the acquisition IO coroutine, with no independent producer
that could publish received bytes after cancellation has saved the capture.
Status-only UART errors also fail the current operation, including after the
final response. Unexpected pre-command bytes stay in the failed setup trace;
a failed post-prompt check preserves the delimiter and trailing raw context.
Idle/drain checks skip up to 64 consecutive benign header-only packets so they
cannot hide queued payload or terminal status. Exhausting that bound fails the
operation visibly instead of accepting an unchecked response or looping forever.
Bulk reads poll for at most 100 ms; each idle/drain poll uses one ms. Writes are
bounded to three seconds and individual control transfers to one second.
Short writes fail without resending. Existing command/session/upload bounds
still apply. Capture adapter claims include the profile VID/PID and selected
UART rate without exposing an Android device path or USB serial number.

Detach closes the selected connection, preserves received evidence and clears
its phone ECU selection. Reattach never resumes or replays the old operation:
select the device again, grant access if Android requires it, and discover its
ECUs afresh. No automatic device fallback occurs. Local capture/upload behavior
and authenticated owner/hash checks remain the shared path.

Preparation is checked with simulated production serial/permission layers,
including multiple devices, denial, cancellation, timeout, detach/reattach,
packet boundaries and all 24 conditional quantities. Physical FTDI adapters,
USB host power/cables and actual Android consent dialogs remain untested;
future live problem reports supply that hardware evidence.

Primary evidence: [FTDI FT231X default VID/PID, datasheet section 8.1](https://ftdichip.com/wp-content/uploads/2024/05/DS_FT231X.pdf),
[FTDI FT232R datasheet](https://ftdichip.com/wp-content/uploads/2020/08/DS_FT232R.pdf),
[FTDI UART divisor encoding, AN_120](https://ftdichip.com/Support/Documents/AppNotes/AN_120_Aliasing_VCP_Baud_Rates.pdf),
[Android USB host consent and interface ownership](https://developer.android.com/develop/connectivity/usb/host),
and [Android bounded bulk/control transfers](https://developer.android.com/reference/android/hardware/usb/UsbDeviceConnection).
The FTDI request/divisor/status geometry was cross-checked against
[usb-serial-for-android v3.9.0 FtdiSerialDriver](https://github.com/mik3y/usb-serial-for-android/blob/v3.9.0/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java).
This implementation uses those protocol facts; no upstream driver dependency,
OEM definition database or adapter-wide compatibility claim is added.


## Ford F-150 and Explorer checkpoint recipes

[Ford checkpoint preparation](FORD-CHECKPOINTS.md) exposes all 103 retained EPA
variants at the twelve 2000–2025 checkpoints, exact source selectors and
per-function unresolved outcomes. A hash-checked attributed source bundle
replays 65 original selected temperature cases while retaining each ECU's
value. Installed engine/PCM/ROM joins remain unresolved; neither replay values
nor vendor engine profiles assign fitment. Existing authenticated AI/app
reference queries and two read-only source tools expose the same records.

## Silverado checkpoint preparation

[The Silverado guide](SILVERADO-CHECKPOINTS.md) documents 116 retained EPA rows at
2000/2005/2010/2015/2020/2025, literal P01/P59 OS-gated VPW reads, separate CAN
routes, monitor/RAM semantics and explicit missing installed/module bindings.
The small licensed bundle works from a checkout; a full optional source pack is
still required for existing live Python CLI and manufacturer-PDF workflows.
MCP and native reference queries expose exact checkpoint/configuration/controller
and recipe records; no name-based controller selection or arbitrary write exists.

## Toyota P3/P4 supplied-response preparation

See [the current runtime and eighteen checkpoint preparation guide](../docs/toyota-legacy-preparation.md).
Exact source-frame selection, P3/P4 placement and both conversion contexts now
have independent native/Python implementations. Installed engine/ECU-to-source
recipe joins remain an explicit open requirement of issue #35.

## Native retained faults and readiness

The authenticated native `diagnostics.phone_analysis` operation also interprets
retained Service03/07/0A faults and Service01 PID01 readiness, per complete
response address. It shares reviewed Python semantics, preserves legacy fragment,
unchecked checksum and unreviewed legacy0A limits, and exposes MIL/count and
spark/compression monitors without inspection or health conclusions. See
[the native contract and validation command](../docs/obd-fault-readiness.md).
Raw receipts stay `raw_pending_decode`; no DTC clearing or connection occurs.

Fault execution requires every retained source/hash in
`emission-fault-reviews.json`, including the external SAE APR2002 PDF. The public
priority pack lacks those external prerequisites and fails closed. PID01
requires the python-OBD originals/license listed in `readiness-reviews.json`.
These prerequisites are checked after authenticated owner and raw-hash checks.
Missing/corrupt evidence preserves the saved raw capture. Pack expansion is
separate work; no copyrighted source asset is redistributed here.

## Exact owner-operated programming

[The Speeduino bench workflow](PROGRAMMING.md) is a separate local programming
CLI for exact source-built202501.6/.7 images on a stock v0.4/Mega2560 ECU.
Its read-only `diagnostic_programming_plan` AI tool exposes prepared plans,
diffs, checksums and simulator evidence. It cannot authorize or execute writes.
The restricted serial executor, durable owner consent and source-specific
interruption recovery have packet/memory simulator evidence only; no physical
ECU or AVR application execution was tested. Ordinary diagnostic readers remain
separate. No other ECU family gains programming support.
