# Silverado source-qualified read preparation

Issue #34 prepares the six named US checkpoints with source-specific read
recipes. It does not establish an installed engine/transmission/controller join.
The packaged-source helpers operate offline. The existing TCP example below
communicates with an adapter; physical validation comes from later live
connections and consented problem reports.

| Checkpoint | Retained DOE/EPA rows |
| --- | ---: |
| 2000 | 12 |
| 2005 | 19 |
| 2010 | 11 |
| 2015 | 14 |
| 2020 | 27 |
| 2025 | 33 |

The 116 rows retain the original model, engine displacement/cylinders, engine
identifier, fuel, transmission and drive claims. EPA engine IDs are not ECU OS
IDs, and economy configurations are not an exhaustive production census. Hybrid,
diesel, Classic and different weight-series labels remain separate where present
in the source. No 1500/2500/3500 or later-year controller compatibility is inferred.

## Exact controller identity before VPW metrics

The packaged PCM Hammer source contains 88 literal P01 and 53 literal P59 OS
cases. A decimal prefix, service-number label or vehicle name never selects one.
The read qualifier requires observed ELM protocol 2 and one positive, CRC-checked
`3C0A` response with full `6CF010` engine/tester header, matching block echo and
24/32-bit property value. Unknown, zero, `FFFFFFFF`, unresolved source mappings,
other controller families, negative and multiple replies cannot qualify a metric.

An explicitly supplied `3C0B` reply is considered only after one positive
`3C0A=FFFFFFFF`, following the source's engine-calibration fallback. Its origin is
kept separate; it does not turn arbitrary calibration or hardware IDs into OS IDs.
Hardware ID is a source software-variable claim, not measured physical identity.

The source maps OS `12593358` to P01. OS `12587603` maps to P59, but its description
claims service number `12586243` while the assignment says `12589463`; both and the
conflict remain visible. These source cases do not bind an EPA row to a controller,
prove firmware interchangeability or authorize programming.

Five selected standard-logger recipes use fixed `6C10F0` transmit addressing,
`6CF010` response addressing and the source's trailing `01` in each request:

| Exact source parameter | Request payload | Data bytes | Selected conversion |
| --- | --- | ---: | --- |
| `EngineSpeed` | `22000C01` | 2 | raw / 4 RPM |
| `ECTSensor` | `22000501` | 1 | raw - 40 °C |
| `TransmissinonFluidTemperature` | `22194001` | 1 | raw - 40 °C |
| `TransmissionOilTemperature` | `2219F301` | 1 | Raw, no temperature conversion established |
| `TransmissionTemperatureRaw` | `2219AD01` | 1 | Raw, no temperature conversion established |

The typo in `TransmissinonFluidTemperature` is the exact upstream identifier.
The source `OS=all` applies inside its logger controller scope, not every GM
vehicle. Metric replies require CRC-8/SAE-J1850, the full header, `62`/PID echo
and exact data width. Negative, missing, mismatched and duplicate replies remain
explicit; duplicate replies select no value. Source formulas are candidates and
provide no healthy range or fault diagnosis.

The existing explicit Python TCP reader uses the same reviewed layouts:

```sh
python3 -m diagnostics.elm --host 192.168.0.10 --port 35000 \
  --gm-parameter EngineSpeed --root artifacts/obd-catalog
```

Use the actual adapter address and a prepared full reference pack for that live
CLI. It independently detects VPW and checks identity/source filters before the
single metric request. This issue adds an offline packaged-source qualifier, not
Android enhanced acquisition. No raw arbitrary PID/header, RAM/kernel, security
or write interface is added.

## Separate CAN, monitor and RAM meanings

Nine selected OBDb layouts retain the general `Chevrolet-Silverado` and separate
`Chevrolet-Silverado-1500` source namespaces. TFT on `7E0`/`7E8` and on
`7E2`/`7EA` remain distinct recipes even when both use DID `1940`. DID `280D`,
transmission input speed `1941`, EOT `005C` and VSS `000D` retain their own echo,
width, signedness and formula. The source's compact `DA18`/`2AF118` TFT route is
held: those labels are not literal full 29-bit CAN identifiers. No protocol is
chosen from a model year; 11-bit candidates require detected protocol 6 or 8.

Source debug and year-debug flags remain visible. Supplied bytes may demonstrate
a source formula even for held definitions; they never supply a selected installed
vehicle value or enable automatic polling. Six original VSS source cases from
2014, 2020 and 2021 replay separately from the six planning checkpoints. Neither
source examples nor missing examples establish adjacent-year support. No original
TFT replay is retained in these snapshots; TFT tests use generated source vectors.

GM Class2 Mode 06 uses literal TID/CID and historical table qualifiers. CAN Mode 06
uses MID/TID and its unit/scaling field. The existing `gm_monitors` and
`gm_can_monitors` tools keep those namespaces and manufacturer caveats separate;
a monitor table is not a VPW `22` live PID or a logger memory address. Their
copyrighted manufacturer PDFs remain owner-prepared optional sources; the tracked
review files contain independently expressed facts, hashes and prerequisites.
The checkpoint references identify those tools without promising unavailable
monitor support, completeness, freshness or inspection eligibility.

RAM entries keep their exact source OS/location pairs and conversions as blocked
references. No location becomes a diagnostic read. The unrooted
`Parameters.12587603.xml` fragment stays held and unparsed rather than being
silently repaired. There is no kernel upload, memory reader or programming path.

## Configuration and helper access

```sh
python3 -m diagnostics.silverado_recipes query --year 2000
python3 -m diagnostics.silverado_recipes audit
python3 -m diagnostics.references index --root artifacts/obd-catalog
```

MCP exposes `diagnostic_silverado_configuration` (ten-row pages),
`diagnostic_silverado_controller_read` and `diagnostic_silverado_can_recipe`.
The read-only native `diagnostics.query` reference lane exposes exact
`silverado-checkpoint:2000`, `silverado-checkpoint:2000:EPA:16082`,
`silverado-controller:12587603` and `silverado-vpw:EngineSpeed` keys. Rebuild the
reference/card indexes after updating sources. Cards report whether their EPA
row set equals the packaged set; a different snapshot is not silently accepted.

Every configuration retains the shared 24 conditional standard reads and
read-only emissions workflow. Same-ECU support, complete addressing and observed
protocol remain necessary; bitmaps are never unioned. Legacy fragment/checksum
and permanent-fault limits remain. Enhanced installed identity joins are
unresolved. Transmission identity/DTC, ABS/ESC, SRS and body functions each have
explicit missing outcomes; TFT alone does not establish transmission diagnostics.

## Verification and reuse

Generated tests exercise P01/P59 identity and fallback, CRC/header/echo/length,
unknown/negative/duplicate states, source service-number conflict, multiple CAN
routes, signed input speed, debug/compact-route holds, paging, tampering and helper
parity. Original VSS fixtures supply separate replay evidence. No physical vehicle
or adapter has been validated by this preparation.

The evidence manifest pins original source revisions, byte counts and SHA-256
hashes. PCM Hammer originals retain GPL-3.0-only; OBDb originals retain
CC-BY-SA-4.0; DOE/EPA facts retain attribution and snapshot provenance. See
[the source notice](NOTICE-Silverado-Checkpoint-Sources.txt). Source counts are not
vehicle support percentages, and raw owner captures or OEM binaries are not
included in this bundle.
