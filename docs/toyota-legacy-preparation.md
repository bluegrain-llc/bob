# Toyota P3/P4 preparation

The native `diagnostics.toyota_legacy_read` tool and Python MCP
`diagnostic_toyota_legacy_read` interpret supplied application bytes using an
exact reviewed source region/category/entry and selector `0x6B` operation frame.
Neither tool opens an adapter. This implements the parked runtime portion of
[issue #35](https://github.com/bluegrain-llc/bob/issues/35). The exact installed
engine/ECU binding acceptance criterion remains open.

## Evidence and preparation

The [MIT research](https://github.com/kaikozlov/ghidra_rh850/blob/568392fec6746717f170e31470538b27b07bfc58/tools/techstream/gts/legacy_pid.py)
is pinned at `568392fec6746717f170e31470538b27b07bfc58`. Its seven source/license
files are hash checked; [the notice](../diagnostics/NOTICE-Toyota-Legacy-Runtime.txt)
retains attribution. The separate Toyota catalog is pinned at
`6df0e24d5e696a33d5dd3acd27234ec26e12cb56`, source release `2026.03.002.02`.
Original OEM database, help, state corpus and binaries remain ignored local
evidence with separate rights. No OEM redistribution grant follows from the
research license. Runtime executes no upstream program or DLL. Tests compare
inspected pure MIT functions and independently implemented Rust/Python paths.

After the existing Toyota catalog and DID preparation, prepare the runtime:

```sh
python3.14 -m diagnostics.toyota_legacy_read fetch --root artifacts/obd-catalog
```

Python 3.14 is needed for explicit decompression during preparation, not ordinary
lookup. `build-frames` deterministically extracts category selector membership
and operation templates from the pinned SQLite source; it checks the reviewed
output digest before writing `legacy-frame-memberships.json` locally. There are
661 source categories in this index. Operation frame IDs such as `22` and `78`,
source frame labels such as `0x27AC`, and native selector `0x6B` are separate IDs.

## Supplied read semantics

All eleven fields are explicit. The exact category selects a protocol family and
operation frame. The request must equal its source template with the selected
entry's PID patched into byte 1. The source includes both Service `01` and `21`;
a PID number alone never selects a service. For example:

```json
{"region":"NA","category_id":1,"entry_id":28,"protocol_family":"p3","frame_id":22,"conversion_context":"live_pid","request_hex":"0105","application_response_hex":"410564","support_hex":null,"vehicle_type":10042,"connection_id":715}
```

This generated example yields a source numeric candidate of `60` in the source
unit. It establishes no observation, physical route, sensor support or healthy
assessment. `selected_value` and `installed_ECU_binding` stay null.

P3 removes the complete source request length before inclusive MSB0 bit
extraction. P4 requires the two-byte source frame and caller-supplied support
bytes: each nonzero support byte consumes one compact response byte, while zero
inserts a zero byte. These are presence bytes, not masks. Unused compact bytes
remain visible. The support cache's ECU/PID/session association is unverified.

`live_pid` applies source special conversion for types 6, 7, 8, 9, 10, 11, 19 and
24. `freeze_basic` applies the separate basic integer overload to the supplied
PID payload; it does not select or acquire a freeze frame. Type 19 live output
retains the packed integer and separately reports hours/minutes text; it is not
a decimal sensor value or proven GUI `GetValueEx` equivalence. Dynamic slopes,
source support conditions, state mappings and exception selection remain held.
Negative, pending, wrong-echo and short-data results remain explicit.

Paired nullable `vehicle_type` and `connection_id` select an exact source
vehicle/install/connection/category graph. Null pairs make no graph claim.
Connection and operation communication-set fields are retained separately;
their equality or transport equivalence is not assumed. Route descriptors and
opaque controller fields are not translated into CAN addresses.

## Eighteen checkpoint preparations

The [small evidence bundle](../diagnostics/toyota-checkpoint-evidence/manifest.json)
contains 115 exact DOE/EPA configurations across Camry, Corolla and RAV4 for
2000, 2005, 2010, 2015, 2020 and 2025, ordered oldest first. Each configuration
retains its engine ID/description, cylinders, displacement, transmission, drive
and source provenance. It links the 24 shared standard quantities with their
source arithmetic and issues, conditional on the same observed ECU's support.

There are 18 concrete source recipes: P3 coolant/RPM and P4 coolant/RPM/engine
oil/transmission oil for each nameplate. Each retains exact source
vehicle/connection/category/route/entry/frame facts and a replayable generated
example. These source examples are not assigned to a model year. Source P3
vehicles `10042`, `10099`, `10245` select category 1/connection 715; P4 examples
`10601`, `10682`, `10579` select category 61/connection 56. Names and IDs do not
prove those are the installed variants in the EPA configurations.

Pinned MIT opendbc Toyota source supplies literal platform/year claims and exact
engine and other ECU address/firmware bytes where available. The historical
Toyota EG042-07 primary bulletin independently supplies 2005 Corolla 1ZZ-FE/2WD
ECM hardware rows. Its `#` part patterns and obscured VIN boundaries stay
unexpanded. Neither source bridges an EPA engine to the Toyota source category
and recipe. The unrelated 2012–2013 Camry calibration bulletin is not transferred
to a 2010 or 2015 checkpoint. ABS/ESC, SRS, body and hybrid discovery remain
separate from installed read support.

```sh
python3 -m diagnostics.toyota_recipes query --dataset Toyota-Corolla --year 2005
python3 -m diagnostics.toyota_recipes audit --root artifacts/obd-catalog
python3 -m diagnostics.references index --root artifacts/obd-catalog
```

MCP `diagnostic_toyota_configuration` pages ten exact EPA rows. Native AI and
authenticated helper `diagnostics.query` use indexed references such as
`toyota-checkpoint:Toyota-Corolla:2005`, its `:EPA:<id>` children, or
`toyota-read:Toyota-Corolla:p4:74059`. Coverage cards link each preparation and
check that their EPA row sets equal the bundle.

The remaining binding requires evidence that pairs an exact engine/transmission
and observed ECU hardware/software identity with the selected Toyota source
vehicle/category/route/entry. No reviewed source currently supplies that bridge.
VIN11 matches, platform labels, common addresses and generated examples cannot
replace it. Acquisition also needs documented transport/session routing and an
associated P4 support cache. Physical validation follows later user connections
and reports; it is not a general preparation prerequisite.

## Verification

The regular suites cover frame/entry membership, request services/geometry,
P3 placement, P4 expansion, conversion contexts, packed time, held rows, source
tamper rejection, checkpoint identities and strict helper arguments. The native
fixture compares 234 Python/Rust cases. Optional retained-source checks compare
every row in NA engine categories 1 and 61, both overloads with generated
zero/one payloads, plus all 18 source graph examples (5,658 cases):

```sh
python3 -c 'from diagnostics.test_toyota_legacy_read import build_prepared_oracle; from diagnostics.catalog import DEFAULT_ROOT; print(build_prepared_oracle(DEFAULT_ROOT))'
GARAGEAID_TOYOTA_TEST_ROOT=artifacts/obd-catalog cargo test --locked --manifest-path backend/Cargo.toml toyota_legacy -- --include-ignored --nocapture
```

Use an absolute root when the process working directory differs. These checks
are source/simulator preparation, not original DLL or physical vehicle parity.
