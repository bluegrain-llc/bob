# Honda Civic and CR-V source preparation

Issue [#36](https://github.com/bluegrain-llc/bob/issues/36) remains open. The native
numeric and owner-capture paths are implemented for reviewed supplied-response
facts. Exact engine-code/ECU/calibration/transmission/protocol bindings remain
unresolved for all twelve checkpoints. Physical connections are later evidence,
not a prerequisite for completing source preparation.

The packaged manifest pins 73 separate DOE/EPA configurations from the retained
2026-12-07 snapshot. It also pins MIT opendbc platform/firmware evidence and two
independently expressed HDS numeric examples. The complete HDS database, OEM
text and unlicensed Arduino source stay outside the repository. See
[the source notice](NOTICE-Honda-Checkpoint-Sources.txt).

| Checkpoint | Civic configurations | CR-V configurations | Separate source configurations that matter |
|---|---:|---:|---|
| 2000, first priority | 8 | 3 | Civic 1.6 SOHC/VTEC/DOHC, HX VTEC-E and CNG; CR-V 2.0, 2WD/4WD and manual/automatic |
| 2005, first priority | 12 | 3 | Civic 1.7/lean-burn/CNG, 2.0 manual and 1.3 hybrid manual/variable; CR-V 2.4 with5-speed manual/automatic |
| 2010 | 5 | 2 | Civic 1.8 gasoline/CNG, 2.0 manual and 1.3 hybrid; CR-V 2.4 automatic |
| 2015 | 7 | 2 | Civic 1.8 gasoline/natural gas, 1.5 hybrid and 2.4 manual; CR-V 2.4 variable ratio |
| 2020 | 16 | 3 | Civic 1.5/2.0, body styles/manual/variable ratios; CR-V 1.5 and 2.0 hybrid |
| 2025 | 7 | 5 | Civic 1.5/2.0/manual/variable/hybrid; CR-V 1.5/2.0 hybrid and separate e-FCEV |

These are EPA engine descriptions and transmission labels, not Honda engine
codes, ECU part numbers or transmission codes. Every row keeps its source ID,
fields, attribution and null identity fields. The opendbc literal platform/year
hints retain their whole-platform firmware lists, packages and market limits;
no firmware list item is paired with an EPA engine or a measurement.

The source HDS `ecus` table contains system, ID pattern and name columns. It does
not provide a complete checkpoint/US engine/transmission/firmware/signal join.
The `can_signal_parts` inventory comprises 15, 174 VCAN and 3, 287 VKWP selectors.
None are HONDA/DIAG-H. Reusing a matching word, system name or controller pattern
would not establish that missing join. The source scope claim for Arduino
P2T/P30/pre-2002 remains unassigned even to the2000 configurations; it is never
transferred to2005 or later.

The official [2005 Civic sedan sheet](https://hondanews.com/en-US/releases/release-cccb943295af0aec9e25a7004c34c373-2005-honda-civic-sedan-specifications)
explicitly identifies GX as CVT in its transmission cell and variable-ratio
range, agreeing with EPA21527. Its mileage values share a four-speed automatic
row heading. The row retains that misleading shared heading without treating
the transmission table as a conflicting GX identity. The [2005 CR-V sheet](https://hondanews.com/en-US/honda-automobiles/releases/release-199c5b5152258254520134004c34c33a-2005-honda-cr-v-specifications)
separately lists the manual4WD EX. The [2025 Civic sedan](https://hondanews.com/en-US/honda-automobiles/releases/release-c28e8d1efb94e520fef21ff3f800cb30-2025-honda-civic-sedan-specifications-features)
and [2025 CR-V](https://hondanews.com/en-US/honda-automobiles/releases/2025-honda-cr-v-specifications-and-features)
sheets distinguish gasoline CVT and hybrid powertrains. Their scope does not
cover every EPA configuration, and an e-CVT label does not establish a belt CVT
or access to CANCVT. Independent short summaries, original snapshot hashes and
publication timestamps are retained; original pages are not redistributed.

`diagnostic_honda_configuration(dataset,year,epa_id?,offset?)` returns ten rows
per page and an exact checkpoint; source ID selection must belong to that
checkpoint. `python3 -m diagnostics.honda_recipes Honda-Civic 2000` provides the
same preparation. Reference indexing adds checkpoint/configuration/read-recipe
records; coverage cards pin every preparation input and expose EPA-set drift.

## Read and response boundaries

| Route | Exact supplied read/response | Hardware and unresolved prerequisites |
|---|---|---|
| proprietary9600 | `20050010CB`, `20051010BB`, `20052010AB`, `200530109B`; reply `00 13` +16 data bytes + additive checksum, all bytes sum to0 mod256 | Dedicated custom K-line translator in the source. Source initialization bytes and waits are claims, not a live client. No row or ECU echo verifies association. |
| Private ELM emulator | `21AA/22AA/24AA` with private `60/address/value` semantics | Translator host API, not Honda vehicle services. No generic-dongle substitution or native execution. |
| HDS VCAN | `22 DIDhi DIDlo` → `62 DIDhi DIDlo data`; related `7F22 NRC` | Exact CAN bitrate, 11/29-bit routes, module identity, ISO-TP flow control and complete response assembly must be established separately. ELM protocols 6..9 are input family gates. |
| HDS VKWP | `21 LID` → `61 LID data`; related `7F21 NRC` | K-line transceiver, correct target/tester addressing and fast/5-baud ISO14230 initialization. ELM protocols 4/5 are input family gates. No Civic/CR-V checkpoint assignment. |
| HDS HONDA/DIAG-H | No reviewed numeric read/response recipe | Separate protocol/session/framing and module evidence required. Source signal-part inventory has no HONDA rows; K-line wiring is insufficient. |

The [ELM327 manufacturer datasheet](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327DS.pdf)
describes CAN/ISO-TP headers, receive filtering, flow control, ISO14230 fast and
5-baud initialization, `ATSH` and `ATIIA`. These capabilities must exist in the
chosen adapter, with the vehicle's physical interface and exact module route.
Neither an ELM version banner nor UART9600 establishes them. The pinned HDS
`transport/elm_kline.rs` explicitly marks its KWP path simulator-only and calls
out unanswered initialization/checksum questions. Its HONDA/DIAG-H exclusion is
separate from Arduino's proprietary9600 reader; equal baud does not prove equal
framing. GarageAid's advanced standard-emissions reader does not send these
OEM reads. A generic emissions response never proves CVT access.

The two redistributable selected examples are CANFI/9744/6258 (`ECT`), request
`222610`, 54 data bytes, byte11; and CANCVT/8961/3667 (`TATF`), request`222301`,
36 data bytes, byte26. Both selected converters are `x-40 degC`. They have no
transmit/receive route or checkpoint assignment. The native HDS implementation
supports the full reviewed exact-selector numeric path; these two examples do
not define its coverage.

## Native interpretation and owner captures

`diagnostics.honda_read` requires seven fields. In supplied mode use
`capture_id=null`, exact `recipe_id`, complete `request_hex` and `reply_hex`.
For `proprietary9600:0/16/32/48`, choose `rpm_variant=source_obd1/source_obd2`
and set `protocol` and `converter_id` null. Native exact decimal integer
operations preserve the source trim-division bug, quantization and polynomial
truncation. Fractional output uses f64. AVR word/reciprocal overflow and missing
units stay held. This is not AVR floating-point/compiler equivalence. The
bundled legacy review is compiled evidence; ignored upstream originals are not
opened at runtime.

For HDS use `recipe_id=SYSTEM:identifier:signal`, `rpm_variant=null`, an explicit
protocol and nullable `converter_id`. Discover selectors with the separate
local MCP `diagnostic_honda_signals` search. The native interpreter rechecks all
pinned source/license hashes and metadata, opens only the checked main SQLite
image with immutable mode (ignoring unpinned WAL/journal sidecars),
checks exact echo and ordered masks, then selects a numeric converter. Exact
packet length is checked only where source metadata exists. All 3,287 reviewed
VKWP selectors lack packet-size rows; those paths check required offsets,
while complete application-payload extent remains unverified and
`source_packet_sizes=[]` stays visible. A numeric prefix candidate does not
qualify extra trailing bytes as a complete source packet.
Linear, reciprocal, two-input and right-sided piecewise map equations are
implemented independently. State text, missing/default/ambiguous conversions,
unknown equations, invalid masks/parts, wide inputs and out-of-domain values
remain held. No OEM descriptions or state strings are exported.

The authenticated `POST /v1/diagnostics/honda-captures` endpoint accepts schema1
with UUID`id`, RFC3339`observed_at`, `origin=generated/owner_supplied_unverified`,
`vehicle_claim` (`reference,dataset,year,engine,controller,transmission`) and
`reading` (`recipe_id,request_hex,reply_hex,rpm_variant,protocol,converter_id`).
A client must obtain explicit consent before uploading. This PR adds backend
support; no Android Honda acquisition/upload UI is claimed. A generated frame
and owner labels are unverified evidence. Values, source/decoder hashes,
association limits and holds accompany the retained raw bytes.

The data root uses a private owner-keyed SQLite store with digest checks,
immutable IDs, exact idempotent retries and conflict rejection. GET the same
path plus`/{id}` for an owner-scoped interpretation using the current compiled
decoder. It does not overwrite the raw evidence. To read it through AI, set
`capture_id` to the UUID and every other tool field null. AI tools cannot retain
captures, and the tool is unavailable in initial setup. Selected installed
value and health remain null. Retained HDS captures need the original pinned
source facts available for reinterpretation; unavailable sources fail closed.

## Verification and remaining issue acceptance

Generated native tests cover exact frames, all 256 temperature/trim byte inputs,
RPM variants, overflow, source states/defaults, map duplicate steps/domains,
KWP/CAN separation, packet lengths, negative responses, source hash/symlink
rejection and owner integrity/isolation. The authenticated helper/API test has
a 30-second local bound and fixture cleanup on failures.

The retained-source oracle compares101, 499 native/Python cases across every
18, 461 HDS selector using0/127/255 bytes and nullable/explicit source converters:
50, 351 produce numeric source candidates and 51, 148 retain holds. It compares
status, hold reasons, raw integers and numeric units/values. This is an
independent GarageAid interpreter comparison, not Honda DLL equivalence or
physical validation. Run it separately from the generated suite:

```sh
python3 -m diagnostics.honda_native_oracle --root /path/to/retained/catalog > /tmp/honda-oracle.jsonl
GARAGEAID_HONDA_SOURCE_ROOT=/path/to/retained/catalog GARAGEAID_HONDA_ORACLE=/tmp/honda-oracle.jsonl cargo test --locked --manifest-path backend/Cargo.toml native_retained_honda_suite_matches_python_oracle -- --ignored --nocapture
```

The issue still requires per-configuration engine code, ECU/calibration,
transmission/CVT code and protocol/module identity joined to exact read recipes;
HONDA/DIAG-H engine/CVT source numeric layouts and response/session framing;
complete VKWP response-extent evidence for the 3,287 selectors without packet
metadata; and configuration-specific transmission/CVT, ABS/ESC, SRS, body and
applicable hybrid/fuel-cell module recipes. Generic emissions, other-year platform hints,
P2T/P30 reports and prepared numeric counts satisfy none of these missing joins.
