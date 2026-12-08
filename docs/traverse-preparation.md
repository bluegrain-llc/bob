# Traverse manufacturer facts and source layouts

This preparation adds manufacturer fact selectors and a reviewed source-response
path for US Traverse years 2009–2026. It preserves the existing release's eighteen
cards, 40 EPA rows, 130-command/133-signal pinned OBDb snapshot and source-year
read plans. It does not establish installed engine/transmission/controller or
calibration bindings. Issue [#51](https://github.com/bluegrain-llc/bob/issues/51)
remains open for those requirements.

`diagnostic_traverse_configuration` accepts an exact year and optional `epa_id`
and `fact_id`. It returns independent EPA rows, manufacturer matrix facts,
module outcomes, monitor references and source-recipe states. Selecting both
identifiers does not join them. The manufacturer's grouped certification rows
remain grouped; their transmission lists are not assigned to every model.

| Checkpoint | Retained manufacturer fact | Binding limit |
| --- | --- | --- |
| 2010 | LLT 3.6L; A-6 / AWD-Auto - 6; group 10OBDG02 | The matrix says VIN8 V. Preserve this source discrepancy without using it as a Traverse VIN decoder. |
| 2015 | LLT 3.6L; M7V / M7X; group 15OBDG06 | Acadia/Enclave/Traverse combined row; no controller/calibration assignment. |
| 2020 | LFY 3.6L; M3W / M3V; group 20OBDG03A | Enclave/Traverse combined row; no one-to-one transmission join. |
| 2025 | LK0 2.5L; MF8; group 25OBDG03A | Traverse-specific row establishes manufacturer identifiers, without a diagnostic ECU/DID binding. |

Eighteen individually sourced matrix facts cover 2010–2025. Separate 2018 and
2019 LTGg 2.0L rows stay distinct from LFY 3.6L. The 2024 LK0 row is retained
without extending older definitions to it. The 2009 matrix uses `GMT-561 BrandND`
where a literal Traverse mapping would be needed; that alias join remains absent.
No 2026 manufacturer matrix is retained. Each fact includes the primary GM URL,
PDF SHA-256 and one-based reviewed page in
`diagnostics/traverse-evidence/manufacturer-facts.json`.

The selected source review covers 22 quantities, including eight distinct
thermal routes. `221940` at 7E0/7E8, 7E1/7E9, 7E2/7EA and 7E4/7EC is four
separate definitions. `22280D` at 7E1/7E9, 7E2/7EA and 7E3/7EB is three more;
filtered `22295A` at 7E2/7EA is separate. No route inherits Silverado support.

`diagnostic_traverse_source_response` takes an exact recipe, source year,
observed ELM protocol 6 or 8, transmit/response ECU and already reassembled
application bytes. For example, `traverse-source:TRAVERSE_ATF_T`, year 2012,
protocol 6, 7E2/7EA and `6219407D` yields the source formula value 85 Celsius.
It never returns a selected vehicle value or opens an adapter. Wrong ECU,
protocol, echo and exact payload length are rejected. Debug, explicit upstream
unsupported, missing source-year replies and quantity-review states hold
interpretation. Timeout, no-data, explicit unsupported and valid negative replies
remain separate outcomes. Adapter requirements describe capabilities and full
header/ISO-TP handling; a model year or ELM version cannot select the bitrate.

Runtime tools consume checked JSON qualification and use only the Python standard
library. The explicit `traverse_recipes.audit()` regenerates that qualification
from the original YAML with optional PyYAML and checks exact equality.

The original selected fixtures produce 105 exact-route/geometry/value matches,
five rejected fuel payload geometries and two rejected oil-temperature expected
values. Multi-ECU TFT captures are evaluated only at the selected definition's
response ECU. `22009D` examples have four data bytes while the definition covers
two; these examples are held without guessing the trailing quantity. Fuel-rate
`22005E` retains its source `liters` unit with an unresolved time basis. Cylinder
1 and cylinder 2 injection scaling stays separate. Oil-life source ranges do not
become maintenance or healthy-limit advice. Synthetic formula tests establish
arithmetic only, independently of year or controller fitment.

GM monitor documents are family/group references. The 2020 document includes a
T87A 9-speed FWD section; this does not bind a Traverse ECU part/calibration.
The 2015 document's retained example page is labeled MYA Common, which does not
assign MYA to M7V/M7X. These DTC strategy summaries do not define Service06
MID/TID response layouts or healthy limits. Existing GM CAN monitor references
retain their exact source scope and historical VIN-code caveats. Standard reads
still require one selected ECU's supported-PID chain and matching replies;
ABS/ESC, SRS and body enhanced reads remain explicit missing-module outcomes.

AI and helper `diagnostics.query` reference searches expose
`traverse_checkpoint_preparation`, `traverse_manufacturer_fact` and
`traverse_source_read_recipe` through the compiled reference index. Reference
queries use empty dataset/year fields. Every Traverse card includes preparation
selectors and the installed-binding gap. The priority pack retains the checked
Traverse evidence and attribution alongside its original source lock.

Validation commands:

```bash
python3 -m unittest diagnostics.test_traverse_recipes
python3 -m diagnostics.vehicle_pack build --source PINNED_CATALOG --output NEW_CATALOG
```

The notice in `diagnostics/NOTICE-Traverse.txt` preserves OBDb attribution,
CC-BY-SA-4.0 and the request to contact support@clutch.engineering before launch.
Copyrighted GM PDFs are retained locally for research and are not redistributed;
only selected identifiers, independently summarized facts and source hashes ship.

Remaining preparation work is an exact US EPA/engine/transmission/ECM/TCM
hardware and calibration join, reviewed identity acquisition and source-specific
read bindings for every promised variant and module. Missing 2009/2026 and
intervening-year evidence cannot be filled by nameplate, generic GM compatibility
or adjacent-year interpolation. Physical validation stays deferred to consented
live reports and does not gate this preparation.
