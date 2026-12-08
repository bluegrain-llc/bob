# Ford checkpoint preparation

Issue #33 adds exact source recipes and separate configuration records for the
F-150 and Explorer checkpoints below. Preparation can finish with a specific
unresolved outcome; it does not assert an installed engine/PCM/ROM binding.
Every configuration exposes the source engine, fuel, transmission, drive and
literal model fields and references its checkpoint's individual recipe outcomes.
The 103 rows are retained EPA test variants, not a production census.

| Checkpoint | F-150 EPA rows | Explorer EPA rows | Selected OBDb outcome |
| --- | ---: | ---: | --- |
| 2000 | 12 | 9 | F-150 outside source year; Explorer debug-held |
| 2005 | 6 | 8 | F-150 outside source year; Explorer debug-held |
| 2010 | 6 | 8 | F-150 ECT replayed, TFT receive selector unresolved; Explorer debug-held |
| 2015 | 8 | 6 | F-150 ECT and Explorer TFT replayed; other temperature receive selectors unresolved |
| 2020 | 17 | 6 | Same selector outcomes as 2015; separate 3.0L F-150 diesel row |
| 2025 | 11 | 6 | Same selector outcomes as 2015; no extrapolated opendbc identity |

All enhanced outcomes still lack an exact EPA engine/transmission-to-installed
PCM/ROM join. Explorer oil temperature remains debug-held at every checkpoint.
Explorer Sport Trac rows retain their literal identity. The 2000 F-150 Lightning
Pickup gasoline rows are separate from the modern battery-electric Lightning.
No 7.3L or 6.0L row occurs in this selection; their vendor TFT, oil-temperature,
injection-pressure and held VREF profiles remain separately queryable and
are never assigned to these nameplates. The 3.0L diesel is not either profile.

## Exact read geometry and source replay

The following application layouts begin after transport reassembly, including
the positive service/identifier echo. Every positive response must have exactly
five bytes; negative responses must have exactly three bytes and echo service 22.
CAN recipes require a detected 11-bit CAN protocol (ELM 6 or 8); source headers do
not establish the installed bitrate. No recipe is automatically executed.

| Source signal | Transmit / receive | Request / positive echo | Two-byte signal arithmetic |
| --- | --- | --- | --- |
| F150_TOT | 7DF / unresolved; examples 7E8,7E9,7EE,7EF | 221E1C / 621E1C | signed16 /16 °C |
| F150_ECT | 7E0 /7E8 | 22038F /62038F | signed16 /64 °C |
| EXPLORER_TOT | 7E0 /7E8 | 221E1C /621E1C | signed16 /16 °C |
| EXPLORER_ECT | 7E0 / unresolved; example 7E8 | 22038F /62038F | signed16 /64 °C |
| EXPLORER_EOT_7E0 | 7E0 /7E8, debug-held | 221310 /621310 | unsigned16 /100 −40 °C |

These five source definitions retain complete original formats, source JSON
pointers, command identities, year filters and debug filters. The source-only
interpreter accepts an explicit observed example ECU where no exact receive
selector exists; that permits arithmetic replay, not installed-ECU selection.
It returns `selected_vehicle_value: null`, including for a single response.
The 65 original selected source cases include nine F-150 multi-ECU cases whose
values can differ. Replay retains all ECU values and records which match the
upstream expected value; expected-value matching never selects the vehicle ECU.
No source oil-temperature fixture is silently replaced with a generated example.

Seventeen vendor recipe records retain their separate TXD/RXF/RXD/MTH facts,
protocol, engine qualifier and original source-review holds. The PWM research
profile is exposed for 2000; both PWM/CAN research profiles for 2005; CAN for
later checkpoints. These are research candidates, not network assignments.
Ford's 2000 gasoline monitor overview mentions J1850; the 2005 overview includes
J1850 and CAN. Neither binds a named EPA configuration to a protocol. The
reviewed later gasoline monitor summaries likewise do not identify installed
PCM firmware, enhanced selectors or bitrate. Detect the actual protocol and
retain complete headers. Do not infer PWM/CAN from calendar year.

## Function and module outcomes

Every EPA row references the existing 24 selected core requests and their
source-review issues. Core response bounds use all signals in the pinned source
command: fuel-trim 0108/0109 allow three or four application bytes while the
selected bank uses one data byte. Additional source bytes remain separate. Reads remain conditional on the selected ECU's own
support bitmap chain, preserving missing, negative and unsupported outcomes;
ECU bitmap unions cannot establish support. Emissions reads retain 03/07/0A
and 0101 selectors. Availability is conditional per ECU; legacy 0A remains
unreviewed, and legacy fragments do not establish complete DTC lists. Existing
finite acquisition/setup/raw partial retention and transport limits still apply.

Enhanced temperatures/CHT/fuel pressure remain individually prepared source
formulas or explicit source holds with unresolved installed-configuration
bindings. Vendor fuel-level quantities retain their unresolved source formula.
Transmission identity/DTC, ABS/ESC, SRS and body remain separate unresolved
functions: these evidence sources supply no configuration-specific read recipe
for them. Standard emissions DTC support does not imply those module functions.

The pinned opendbc snapshot supplies an Explorer 2020 platform hint shared with
Lincoln Aviator: 19 ABS/EPS/camera/radar firmware rows and no engine PCM. Its
F-150 2021–2023 and Lightning 2022–2023 labels are not assigned to 2020 or 2025.
No exact engine PCM/ROM join was found in the retained OBDb fixtures, reviewed
vendor facts, these opendbc Ford sources, or the six independently reviewed Ford
manufacturer summaries. The per-checkpoint manufacturer URLs, SHA-256 hashes,
revision descriptions and reviewed pages remain in
[ford-configuration-reviews.json](ford-configuration-reviews.json). These are
specific evidence gaps, not a claim that further licensed OEM data cannot exist.
Live connections and problem reports can later supply physical validation;
source examples and simulator checks do not establish healthy ranges or fitment.

## Reproduce and retrieve

The small redistribution-safe source bundle is sufficient for offline lookup
and replay; the ignored 2.9 GiB research catalog is not required. `inputs()` checks
every source file's size/hash and rejects symlinks and escaping manifest paths.
Original files and selected EPA rows are attributed in
[the source notice](NOTICE-Ford-Checkpoint-Sources.txt).

```sh
python3 -m diagnostics.ford_recipes audit
python3 -m diagnostics.ford_recipes query --dataset Ford-F-150 --year 2000 --epa-id 16100
python3 -m diagnostics.references index --root /tmp/ford-reference-index
```

`diagnostic_ford_configuration` pages ten exact EPA configurations and accepts
an optional exact `epa_id`. `diagnostic_ford_read_recipe` interprets supplied
application bytes against an explicit recipe/protocol/transmit/receive tuple;
it opens no adapter. Existing authenticated AI/app `diagnostics.query` reference
searches retrieve identical records, for example
`ford_configuration_preparation ford-checkpoint:Ford-F-150:2000:EPA:16100` and
`ford_read_recipe ford-read:obdb:Ford-F-150:F150_ECT`. Coverage cards link the
checkpoint and state whether their current EPA snapshot matches the bundle.
No percentage target or automatic enhanced polling list is introduced.
