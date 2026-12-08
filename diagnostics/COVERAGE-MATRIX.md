Current release: ten must-have nameplates and 73 cards, including all US
Mitsubishi Montero years 2000–2006 and Chevrolet Traverse years 2009–2026.
The [focused data bundle](../docs/obd-priority-release.md) distributes their available source evidence.
See [the cutoff guide](../docs/obd-cutoff.md) for current scope and limits.
The detailed research milestones below retain their original counts.

# Concrete US source coverage matrix

Older Toyota cards now also expose six selected engine-labelled ToCOM US
module claims and a separate 2005 Corolla author report with unknown market
and engine. These appear under `reader_source_vehicle_claims`, with scope and
source defects preserved. They add no executable metric, installed-module
binding or completed configuration. See [the plan](COVERAGE-PLAN.md).

These are named planning/source cards, not confirmed vehicle compatibility.
The original eight nameplates have 48 explicit year checkpoints and 407 retained
EPA configuration rows. The older-first MY2000/MY2005 batch has 16 cards and
130 rows. Intervening years and unlisted production variants are not inferred.
Physical validation is deferred to live connections and user reports. There is
no percentage completion target.

## Configuration inventory

Numbers below are EPA configuration-row counts, not supported ECU counts.
Displacement/cylinder/transmission labels do not establish ECU/ROM identity.

| Nameplate | 2000 | 2005 | 2010 | 2015 | 2020 | 2025 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Ford-F-150 | 12 | 6 | 6 | 8 | 17 | 11 |
| Chevrolet-Silverado | 12 | 19 | 11 | 14 | 27 | 33 |
| Ford-Explorer | 9 | 8 | 8 | 6 | 6 | 6 |
| Toyota-Camry | 11 | 8 | 4 | 4 | 10 | 5 |
| Toyota-Corolla | 3 | 3 | 4 | 6 | 10 | 12 |
| Toyota-RAV4 | 9 | 4 | 4 | 4 | 7 | 7 |
| Honda-Civic | 8 | 12 | 5 | 7 | 16 | 7 |
| Honda-CR-V | 3 | 3 | 2 | 2 | 3 | 5 |

## Shared core formula audit

The six older Toyota cards now link selected vehicle/install/category/route
source examples and a native AI/helper/MCP discovery tool. The underlying
10,789 regional vehicle records include2,864 NA variants; IDs have no established
year/engine meaning. Unresolved transport-controller fields remain distinct
from physical CAN/ELM addresses. No new installed-ECU binding is counted.
These six cards now also link the VIN11 candidate inventory and native/MCP
tools. Of 7,437 rules, 6,160 target source type0 and only 678 rows have exact
regional vehicle/category/route chains. Candidate matching preserves missing
targets and ambiguity; it assigns no rule or vehicle type to a model-year card.

The two Honda MY2000 cards also link selected older proprietary reader facts:
17 source channel definitions,18 private emulator bit layouts and explicit
arithmetic/framing issues. The pre2002 author claim does not assign a request
to a US Civic/CR-V engine/ECU. MY2005 cards inherit no claim. Numeric supplied
reply interpretation is MCP-only; native AI/helper reads compiled reference
facts. Generic ELM access and complete vehicle coverage remain unestablished.

All cards reference the same 24 standard formula audits. Twenty pass formula
preparation checks; four retain source-review flags. These are 24 formula
definitions, not 1,152 independently validated car/sensor combinations. ECU
advertisement, successful replies and exact configuration applicability remain
separate. Request-level source-year candidate counts appear on each card.

Native owner-scoped `diagnostics.phone_analysis` now reassembles retained phone
replies and interprets these24 Service01 quantities after source/hash checks.
Selection requires earlier same-address/protocol advertisement and an
unambiguous complete reply. Android conditionally acquires the 24 quantities
using one explicitly selected ECU response address and its own support chain.
This implementation milestone establishes no new vehicle binding.

| Request | Quantity | Source unit | Formula preparation |
| --- | --- | --- | --- |
| 010C | engine speed | rpm | Needs source review |
| 010D | vehicle speed | kilometersPerHour | Needs source review |
| 0105 | coolant temperature | celsius | Prepared; ECU support conditional |
| 010F | intake air temperature | celsius | Prepared; ECU support conditional |
| 0146 | ambient air temperature | celsius | Prepared; ECU support conditional |
| 0104 | calculated load | percent | Prepared; ECU support conditional |
| 0143 | absolute load | percent | Prepared; ECU support conditional |
| 0111 | throttle position | percent | Prepared; ECU support conditional |
| 0145 | relative throttle position | percent | Prepared; ECU support conditional |
| 0149 | accelerator pedal position D | percent | Prepared; ECU support conditional |
| 010B | intake manifold absolute pressure | kilopascal | Prepared; ECU support conditional |
| 0110 | mass airflow | gramsPerSecond | Prepared; ECU support conditional |
| 0133 | barometric pressure | kilopascal | Prepared; ECU support conditional |
| 0106 | short-term fuel trim bank 1 | percent | Prepared; ECU support conditional |
| 0107 | long-term fuel trim bank 1 | percent | Prepared; ECU support conditional |
| 0108 | short-term fuel trim bank 2 | percent | Prepared; ECU support conditional |
| 0109 | long-term fuel trim bank 2 | percent | Prepared; ECU support conditional |
| 010E | ignition advance | degrees | Needs source review |
| 0123 | fuel rail gauge pressure | kilopascal | Prepared; ECU support conditional |
| 0142 | control module voltage | volts | Prepared; ECU support conditional |
| 012F | fuel level | percent | Needs source review |
| 011F | engine run time | seconds | Prepared; ECU support conditional |
| 0130 | warm-ups since clearing | scalar | Prepared; ECU support conditional |
| 0121 | distance with MIL on | kilometers | Prepared; ECU support conditional |

The pinned OBDb and python-OBD arithmetic agrees for the checked non-null
values. Three edge policies differ: OBDb treats zero fuel level, 255 km/h
and the upper RPM values as null; python-OBD applies its numeric conversions
there. The selected source value stays unchanged and alternatives are labeled
unselected. Timing arithmetic agrees, but ambiguous before/after-dead-center
prose is held for review. No healthy range or timing direction is inferred.

## Workflow implementation audit

| Function | Current implementation |
| --- | --- |
| adapter_protocol | Partial |
| same_ECU_supported_PIDs | Read-only implementation present |
| VIN_and_ECU_identity | Partial |
| stored_DTCs | Read-only interpretation present |
| pending_DTCs | Read-only interpretation present |
| permanent_DTCs | Partial |
| freeze_frame | Implemented with source-review items and context gaps |
| MIL_and_readiness | Read-only implementation present |
| selected_core_measurements | Implemented with source-review items |

Stored and pending faults now have protocol-aware interpretation: CAN counts
and legacy three-slot fragments stay separate. CAN permanent faults are also
interpreted; legacy Service0A remains unreviewed. Exact42/PID/frame matching,
frame00 cause/bitmaps and 24 source-pinned core formulas are available through
`diagnostic_decode_emission_faults`. Nonzero manufacturer frames remain raw.
Owner observations expose compact per-ECU faults and frame metadata to the
native AI/helper. Direct native freeze-frame formula execution and automatic same-ECU/frame/
route support/cause/quantity joins remain work; a supplied quantity alone does
not establish stored-frame validity. Four shared source issues remain visible.
Wire VIN interpretation and observed installed-ECU binding remain incomplete. Classic SPP, the named OBDLink CX BLE profile and single-interface FTDI 0403:6001/6015 USB acquisition are simulator-tested; other USB bridges, BLE layouts and physical compatibility remain unverified. VIN11 source-candidate matching is a separate implemented research tool.
PID01 readiness is implemented; PID41/current-drive-cycle is outside its review.

Transmission, ABS/ESC, airbag/SRS and body modules have separate source and
transport tasks on every card. Standard emissions support does not establish
those module functions. Generic ELM-compatible hardware is a conditional lane;
actual PWM/VPW/ISO/KWP/CAN support must be detected or supplied. No protocol is
assigned solely from model/year. Raw/multi-bus/newer transports retain their
separate interface requirements.

## Older-card OEM reference inventory

| Nameplate | MY2000 references | MY2005 references | Source scope |
| --- | ---: | ---: | --- |
| Ford F-150 | 14 | 32 | PWM; MY2005 also retains CAN alternatives |
| Ford Explorer | 14 | 32 | PWM; MY2005 also retains CAN alternatives |
| Chevrolet Silverado | 9 | 18 | VPW; MY2005 also retains CAN alternatives |
| Toyota Camry, Corolla, RAV4 | 0 | 0 | Reviewed specific TFT page starts after these checkpoints |
| Honda Civic, CR-V | 0 | 0 | Exact TFT route/year and vendor address interpretation missing |

These are conditional source references: 50 unique recipes and 119 appearances
across six cards. Alternatives and source-held recipes count as references;
none is assigned to an EPA engine/transmission row. Detect the actual protocol
and select the source route. Allison-only and V6/V8 qualifiers remain attached.
The Ford 7.3L/6.0L engine-specific profiles are not assigned through the Ford
family name. Middle/recent-card OEM source review remains unprepared here.

GM optional request suffix `01` is retained as an unselected alternative.
GM VPW physical reply headers use independently checked tester/target reversal;
conflicting generic vendor PDF guidance remains a visible issue. Ford CAN
1E1C high-bit values yield no selected temperature while signedness conflicts
remain unresolved. Fuel-level scaling and other source holds remain explicit.

UltraGauge adds 11 selected device/scope facts, including Toyota preset
corrections and a held Honda CVT control string. Device TCTRL/RCTRL fields
are not generic ELM commands. Its product restrictions do not establish a
universal restriction on other adapters. Original vendor documents remain
local evidence. See [source terms](NOTICE-Vendor-Reader-Facts.txt).

Current proof: 340 Python tests, 14 backend checks and 148 MCP calls; 97
ScanGauge/comparison documents, four vendor-scope documents, 26 card inputs,
371 readiness inputs and 3,402 context records checked. See
[oem-cohort-verification.json](../artifacts/obd-catalog/oem-cohort-verification.json).

## Source-year enhanced-data audit

`source_replayed_OEM_data` is separate from the conditional vendor references
in `OEM_live_data`. Across these checkpoints, 2,555 enhanced source-year metric
candidates are audited against original definitions/licenses; 2,526 pass the
preparation policy and 29 retain data-review gates. Counts describe retained
read candidates and do not establish engine/ECU/transmission compatibility.

The reviewed transmission-temperature selection exposes 24 metric/year entries
using 15 existing signal IDs on 17 cards:

| Nameplate | Exact checkpoints with selected temperature candidates |
| --- | --- |
| Ford F-150 | 2010, 2015, 2020, 2025 |
| Ford Explorer | 2015, 2020, 2025 |
| Honda CR-V | 2010 ATF |
| Honda Civic | 2010 ATF; 2020/2025 CVT |
| Toyota Camry | 2015; two source routes for 2020 |
| Toyota Corolla | four entries for 2020; three for 2025, including pan/converter alternatives |
| Toyota RAV4 | 2015; two source routes for 2020 |

No selected OBDb temperature entry is inferred for the other checkpoints.
Different routes, quantities and source units remain separate. For example,
Honda's selected ATF request uses 18DA1DF1/18DAF11D, while the selected Civic
CVT request uses 18DA1EF1/18DAF11E. Their byte offsets apply after removing
the positive service/PID echo. Protocol alternatives 7/9 do not establish bus
bitrate. Source unit and null policies are retained without vendor substitution.

Each selected entry includes an exact selector, request/filter, format,
preparation gates, source URL/hash/pointer/license, compiled example counts
and explicit runtime gaps. Native AI/helper card lookup exposes these entries.
The separate MCP `diagnostic_plan_metric` checks original source/license and
compiled formula, route and echo before interpreting supplied application
bytes. Native card lookup does not execute that decoder or recheck build inputs.

All 24 selected entries were checked against expected values from original
retained upstream captures with fixture/manifest hashes and exact source
pointers verified. They are source-year probes, not independent car tests.
Current verification: 352 Python tests, 14 backend checks and 185 MCP calls;
58 card inputs, 371 readiness inputs and 3,402 context records checked.
[Proof](../artifacts/obd-catalog/plan-metric-verification.json),
[source terms](NOTICE-OBDb-Selected-Measurements.txt).

## Query and reproduce

The older Toyota cards also link ELMScan's 1998–2010 build-year feature claims
and initialization requirements. These are additional source leads, with no
recovered portable PID definitions or exact US engine/ECU binding. Generic
adapter initialization timing remains a separate question from app licensing.
The new owner `adapter_parameter_observation` preserves supplied PPS timing
candidates, disabled/missing slots and malformed reports. Its presence does
not prove command or electrical support. Native AI/helper observations expose
that distinction. Current follow-up proof is
[elm-parameter-verification.json](../artifacts/obd-catalog/elm-parameter-verification.json):
345 Python tests, 14 backend checks and 161 MCP calls, including 28 card inputs.

```sh
python3 -m diagnostics.references index
python3 -m diagnostics.coverage_cards build
python3 -m diagnostics.coverage_cards query Ford-F-150 2000
python3 -m diagnostics.standard_core decode --request 010C --application-response 410C1AF8
```

The last command interprets synthetic bytes as 1,726 rpm with source-policy
warnings preserved. It opens no car connection. MCP tools are
`diagnostic_coverage_card` and `diagnostic_core_metric`. The native authenticated
helper/AI query uses `diagnostics.query` with operation `coverage_card`, exact
dataset/year and an empty query. Native lookup reads compiled cards and does
not recheck the build inputs at query time. Source/issue references remain
available through the existing reference search.

The retained original sources are [OBDb SAEJ1979](https://github.com/OBDb/SAEJ1979/tree/1abdef6ae0c1b9134c8f2a10911a9daa1354649d)
and [python-OBD](https://github.com/brendan-w/python-OBD/tree/a378bdd81d58c67d08050e4244173a9a7dbda73d).
Attribution and source terms are in [NOTICE-Standard-Core.txt](NOTICE-Standard-Core.txt).
See [coverage-card-verification.json](../artifacts/obd-catalog/coverage-card-verification.json)
for the software/source checks. No empirical vehicle validation is claimed.
