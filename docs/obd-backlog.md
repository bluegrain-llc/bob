# OBD work after the test cutoff

The [VIN test cutoff](obd-cutoff.md) remains a historical snapshot. The 80%
target is retired. Physical validation comes from live user connections and
reports; it does not gate source preparation. The Android acquisition epic
is implemented; its [completion audit](obd-acquisition.md) records current
software evidence, supported profiles and remaining physical checks.

## Epics and order

| Priority | Epic | Status | Child issues |
| --- | --- | --- | --- |
| P1 | [Make live OBD acquisition usable on Android](https://github.com/bluegrain-llc/bob/issues/45) | Software preparation complete; [audit](obd-acquisition.md) | [#29](https://github.com/bluegrain-llc/bob/issues/29), [#30](https://github.com/bluegrain-llc/bob/issues/30), [#31](https://github.com/bluegrain-llc/bob/issues/31), [#32](https://github.com/bluegrain-llc/bob/issues/32) |
| P1 | [Prepare concrete US vehicle coverage from model year 2000](https://github.com/bluegrain-llc/bob/issues/46) | Open; [evidence and remaining requirements](obd-vehicle-preparation.md) | [#33](https://github.com/bluegrain-llc/bob/issues/33), [#34](https://github.com/bluegrain-llc/bob/issues/34), [#35](https://github.com/bluegrain-llc/bob/issues/35), [#36](https://github.com/bluegrain-llc/bob/issues/36), [#50](https://github.com/bluegrain-llc/bob/issues/50), [#51](https://github.com/bluegrain-llc/bob/issues/51) |
| P2 | [Complete evidence-based AI diagnostics and observation history](https://github.com/bluegrain-llc/bob/issues/47) | Open | [#37](https://github.com/bluegrain-llc/bob/issues/37), [#38](https://github.com/bluegrain-llc/bob/issues/38), [#39](https://github.com/bluegrain-llc/bob/issues/39), [#40](https://github.com/bluegrain-llc/bob/issues/40) |
| P2/P3 | [Deliver reproducible source packs and scoped advanced OBD functions](https://github.com/bluegrain-llc/bob/issues/48) | Implemented; [scope and integration evidence](advanced-obd-delivery.md) | [#41](https://github.com/bluegrain-llc/bob/issues/41), [#42](https://github.com/bluegrain-llc/bob/issues/42), [#43](https://github.com/bluegrain-llc/bob/issues/43), [#44](https://github.com/bluegrain-llc/bob/issues/44) |

## Implementation slices

### Make live OBD acquisition usable on Android

Implemented: users can select a prepared adapter profile, collect supported
standard data for one reported ECU, retain received evidence and explicitly
submit a private problem report. See [the current workflow and acceptance
evidence](obd-acquisition.md). Physical compatibility remains unverified.

- [x] [Acquire supported core readings from a selected ECU](https://github.com/bluegrain-llc/bob/issues/29) — merged in [#65](https://github.com/bluegrain-llc/bob/pull/65).
- [x] [Add Android Bluetooth Classic and BLE OBD transports](https://github.com/bluegrain-llc/bob/issues/30) — merged in [#67](https://github.com/bluegrain-llc/bob/pull/67).
- [x] [Add Android USB OBD adapter acquisition](https://github.com/bluegrain-llc/bob/issues/31) — merged in [#68](https://github.com/bluegrain-llc/bob/pull/68).
- [x] [Turn live OBD failures into reproducible user problem reports](https://github.com/bluegrain-llc/bob/issues/32) — merged in [#69](https://github.com/bluegrain-llc/bob/pull/69).

### Prepare concrete US vehicle coverage from model year 2000

Prepare named engine/ECU/module read recipes for the ten must-have US nameplates at applicable checkpoints from 2000/2005/2010/2015/2020/2025, older cars first, then expand the US cohort using explicit source evidence.

All six child issues remain open for exact preparation requirements. The
[current audit](obd-vehicle-preparation.md) separates merged source/runtime
progress from installed configuration bindings and module gaps. Ford and
Silverado were reopened after their closed states were checked against their
unchanged exact-binding requirements.

- [Bind Ford F-150 and Explorer recipes to named US configurations](https://github.com/bluegrain-llc/bob/issues/33) — P1.
- [Bind Chevrolet Silverado recipes to named US controller configurations](https://github.com/bluegrain-llc/bob/issues/34) — P1.
- [Finish Toyota P3/P4 interpretation and exact Camry/Corolla/RAV4 bindings](https://github.com/bluegrain-llc/bob/issues/35) — P1.
- [Prepare exact Honda Civic and CR-V engine/CVT diagnostic recipes](https://github.com/bluegrain-llc/bob/issues/36) — P1. [Twelve checkpoint preparations and native supplied-response/owner-capture progress](../diagnostics/HONDA-CHECKPOINTS.md); exact engine/controller/transmission/protocol joins and HONDA/DIAG-H/module recipes remain open.

- [Prepare Mitsubishi Montero US engine and ECU diagnostic recipes](https://github.com/bluegrain-llc/bob/issues/50) — P1; US 2000–2006, first checkpoints 2000/2005.
- [Bind Chevrolet Traverse definitions to exact US engine and ECU configurations](https://github.com/bluegrain-llc/bob/issues/51) — P1; US 2009 onward, checkpoints 2010/2015/2020/2025.

### Complete evidence-based AI diagnostics and observation history

AI and helper tools can explain retained diagnostics with selected ECU, support, frame, source version and uncertainty intact, and use live feedback to improve support.

- [Interpret retained VIN and ECU identity in native AI/helper tools](https://github.com/bluegrain-llc/bob/issues/37) — P1.
- [Add native freeze-frame formula execution with same-ECU/frame joins](https://github.com/bluegrain-llc/bob/issues/38) — P1.
- [Expose retained faults and readiness through the native phone-analysis workflow](https://github.com/bluegrain-llc/bob/issues/39) — P2.
- [Persist versioned derived OBD observations and user outcomes](https://github.com/bluegrain-llc/bob/issues/40) — P2.

### Deliver reproducible source packs and scoped advanced OBD functions

Implemented within the [delivered scope and evidence](advanced-obd-delivery.md): reproducible public packs, named supplied-reply module functions, sourced app capability/export gaps and one exact-family recoverable owner programming workflow. Physical validation and broader installed-vehicle coverage remain separate.

- [x] [Make diagnostic source packs reproducible from a fresh checkout](https://github.com/bluegrain-llc/bob/issues/41) — P1.
- [x] [Prepare named transmission, ABS/SRS and body-module read functions](https://github.com/bluegrain-llc/bob/issues/42) — P2.
- [x] [Close DiagZone package and Apple-store capability gaps](https://github.com/bluegrain-llc/bob/issues/43) — P2.
- [x] [Build a gated recoverable programming workflow for one exact ECU family](https://github.com/bluegrain-llc/bob/issues/44) — P3.

## Dependencies and acceptance

Selected-ECU acquisition (#29), Bluetooth/USB (#30–31) and live reports (#32)
now share the finite acquisition contract. Continue source-pack reproducibility
(#41) and older configuration recipes (#33–36). Identity (#37) and native
freeze/fault analysis (#38–39) feed versioned observations (#40). Broader
modules (#42) and app research (#43) supply additional recipes. Programming
(#44) remains a separate dry-run-first, explicitly authorized controller workflow.

Each issue contains observable acceptance criteria. The vehicle epic covers F-150, Explorer, Silverado, Camry, Corolla, RAV4, Civic and CR-V at 2000/2005/2010/2015/2020/2025, with 2000/2005 first. Montero and Traverse are also must-have, with their applicable years and source gaps defined in #50/#51. Prepare exact source/engine/ECU/function evidence; record unresolved or unsupported cases without converting source inventories into vehicle coverage. Expand to adjacent years and additional popular US nameplates through the source-pack issue.

Toyota P3/P4 supplied-response interpretation is now implemented in native
AI/helper and Python MCP paths. [Its current preparation guide](toyota-legacy-preparation.md)
records the remaining exact engine/ECU/source-route join and acquisition
prerequisites in #35. The [cutoff guide](obd-cutoff.md) preserves the earlier
parked prototype as historical evidence.
