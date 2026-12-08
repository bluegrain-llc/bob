# US vehicle preparation evidence and remaining work

[Epic #46](https://github.com/bluegrain-llc/bob/issues/46) remains open. This
2026-12-08 audit checks the source/runtime work merged through
`d21830a724719cdd1d5cfde9436adb28a0df2c71` against the linked issues' actual
acceptance criteria. All six child issues remain open. No reviewed lane yet
establishes the complete exact installed engine/transmission/controller-to-read
binding required by the epic. Merged preparation PRs do not establish completion.

## Scope and acceptance

The [plan](../diagnostics/coverage-plan.json) retains all ten must-have US
nameplates and 73 planning cards:

| Nameplates | Required years | Cards |
| --- | --- | ---: |
| Ford F-150, Explorer; Chevrolet Silverado; Toyota Camry, Corolla, RAV4; Honda Civic, CR-V | Each at 2000/2005/2010/2015/2020/2025 | 48 |
| Mitsubishi Montero | Every retained US year 2000–2006; 2000/2005 first | 7 |
| Chevrolet Traverse | Every retained US year 2009–2026; 2010/2015/2020/2025 checkpoints | 18 |

Work starts with the oldest applicable configurations. Retained EPA rows are
planning variants rather than a production census or ECU identities. Model-year
cards, source formulas, successful arithmetic replays, VIN patterns and platform
firmware hints cannot substitute for exact fitment. Montero Sport and foreign
Pajero/Shogun definitions remain separate. Traverse inherits no Silverado or
other GM controller support.

Preparation requires attributable primary or reusable licensed evidence for
each exact configuration, controller/module, transport/session, request,
response geometry and quantity. Preserve explicit unresolved/unsupported
outcomes and source-specific formula holds. Generated/source replays can verify
preparation; physical validation comes later through live connections and
consented problem reports. Missing source identity joins are preparation gaps,
not a demand for a physical vehicle before work can finish. No percentage or
candidate-count completion criterion applies.

## Evidence by child issue

The implementation links below record completed slices. The remaining column
retains requirements of the full child issue, including gaps that predate those
PRs. Source helpers and native reference/card queries expose preparation facts;
supplied-response interpretation does not perform enhanced vehicle acquisition.

| Child and merged progress | Prepared evidence | Remaining acceptance requirements |
| --- | --- | --- |
| [Ford #33](https://github.com/bluegrain-llc/bob/issues/33), [PR #71](https://github.com/bluegrain-llc/bob/pull/71) | [Twelve checkpoint preparations](../diagnostics/FORD-CHECKPOINTS.md), separate EPA variants, shared conditional core/emissions reads, selected OBDb/vendor temperature and engine recipes, original source replays and explicit module outcomes. | Every configuration's `installed_engine_PCM_ROM` remains null in [ford_recipes](../diagnostics/ford_recipes.py). No exact engine/transmission/PCM/ROM-to-metric join or per-configuration PWM/CAN assignment. Older F-150 source-year exclusions, Explorer debug holds, unresolved receive selectors and vendor formula issues remain separate. Transmission identity/DTC, ABS/ESC, SRS and body recipes are unresolved. |
| [Silverado #34](https://github.com/bluegrain-llc/bob/issues/34), [PR #72](https://github.com/bluegrain-llc/bob/pull/72) | [Six checkpoint preparations](../diagnostics/SILVERADO-CHECKPOINTS.md), exact source P01/P59 OS qualification for VPW reads, separate CAN routes, monitor namespaces, source replays and blocked RAM references. | [silverado_recipes](../diagnostics/silverado_recipes.py) keeps installed configuration identity unresolved. Literal OS cases and valid identity replies do not join retained engine/transmission variants to an installed controller or establish each metric's fitment. CAN debug/year/compact-route holds, transmission identity/DTC and ABS/ESC/SRS/body gaps remain. Monitor references are not live-data or programming recipes. |
| [Toyota #35](https://github.com/bluegrain-llc/bob/issues/35), [PR #73](https://github.com/bluegrain-llc/bob/pull/73) | [Native/Python P3/P4 supplied-response runtime](toyota-legacy-preparation.md): exact frame/request selection, P3 placement, P4 compact expansion, live-special/freeze-basic conversion and packed-time components; source parity and authenticated helper evidence. Eighteen checkpoint preparations preserve separate EPA, source graph and ECU facts. | [toyota_recipes](../diagnostics/toyota_recipes.py) leaves `installed_engine_ECU_binding` null. Need exact engine/transmission and observed ECU hardware/software/CALID joined to source vehicle/category/route/entry. Document actual acquisition transport/session and same-PID/ECU support-cache association. Dynamic/support/state/exception prerequisites remain held. VIN11 and opaque controller fields establish neither fitment nor CAN addresses. |
| [Honda #36](https://github.com/bluegrain-llc/bob/issues/36), [PR #74](https://github.com/bluegrain-llc/bob/pull/74) | [Twelve checkpoint preparations and native numeric/owner-capture paths](../diagnostics/HONDA-CHECKPOINTS.md); proprietary9600, private emulator and HDS families remain separate. Reviewed VCAN/VKWP numeric candidates preserve conversion holds and raw evidence. | Exact engine-code/ECU/calibration/transmission/CVT/protocol/module joins remain absent in [honda_recipes](../diagnostics/honda_recipes.py). HONDA/DIAG-H numeric/frame/session prerequisites remain unimplemented. VKWP required offsets are checked but complete response extent lacks source packet-size evidence. Configuration-specific transmission/CVT, ABS/ESC, SRS, body and applicable hybrid/fuel-cell recipes remain incomplete. Generic emissions and pre-2002 P2T/P30 claims supply none of those joins. |
| [Montero #50](https://github.com/bluegrain-llc/bob/issues/50), [PR #75](https://github.com/bluegrain-llc/bob/pull/75) | [Seven US year preparations](../diagnostics/montero_recipes.py), separate EPA rows, primary historical PCM/engine-ROM/A/T-ROM facts and strict supplied-label matching; attributed source-only libmut scalars and generated C-oracle evidence. | No exact engine/transmission/PCM-ROM-to-signal join, Montero-qualified enhanced engine/transmission quantity or read route. The retained historical chart lacks a 2000 Montero controller row. Libmut's Evo 8/9 source scope and OpenPort requirements establish no Montero pin/session/controller routing. Reprogramming-interface columns do not establish read requirements. ABS/SRS/body definitions are missing. Raw two-byte source replies verify no wire controller identity. |
| [Traverse #51](https://github.com/bluegrain-llc/bob/issues/51), [PR #76](https://github.com/bluegrain-llc/bob/pull/76) | [Eighteen year preparations](../diagnostics/traverse_recipes.py), pinned OBDb originals/license/pointers, separate primary GM engine/transmission facts, selected source-year supplied replies, distinct thermal routes, strict echo/protocol/route/geometry and explicit module/adapter requirements. | Installed engine/transmission/ECM/TCM/calibration joins and identity acquisition remain absent; `engine_transmission_controller_calibration_binding` stays null. Grouped manufacturer rows are not EPA or controller joins. The 2009 manufacturer label and 2026 facts are unresolved; debug/intervening-year routes, fuel-rate time basis and `22009D` trailing bytes remain held. Enhanced ABS/ESC, SRS/body and exact monitor encodings/variant bindings remain missing. |

Ford and Silverado were initially closed when their source-preparation PRs
merged. Their expected behavior still requires exact named configuration
bindings. The audit found those joins explicitly unresolved in both runtime
records and their guides; they were reopened with the
[Ford evidence](https://github.com/bluegrain-llc/bob/issues/33#issuecomment-7512511006)
and [Silverado evidence](https://github.com/bluegrain-llc/bob/issues/34#issuecomment-7512512173).
An explicit missing outcome remains useful evidence without satisfying the
separate requirement for an exact sourced binding.

## Shared integration boundary

The [Android acquisition workflow](obd-acquisition.md) supports finite standard
reads through TCP, Classic SPP, named OBDLink CX BLE and prepared FTDI USB serial.
It retains complete response addresses and one selected ECU's support chain.
The 24 shared core formulas remain conditional, with their existing source
review issues. Generic emissions success establishes no enhanced engine,
transmission/CVT or other module support. Actual protocol and addressing must
come from evidence; year, ELM banner and common DID numbers cannot select them.

The [Montero/Traverse release guide](obd-priority-release.md) distinguishes the
published baseline from fresh source-pack generation. Rebuild reference/card
indexes after source or workflow-description changes. The published baseline
is not retroactively replaced by newer checkout preparation, and that limited
pack does not deliver the other makes' OEM runtime evidence. Separately licensed
OEM catalogs and binaries remain local evidence; a research-code license grants
no OEM redistribution rights.

## Reproduce the preparation checks

These existing checks exercise packaged evidence, selectors, wrong-route and
truncated responses, source integrity, helper/reference/card parity and explicit
missing bindings. They do not prove live fitment. Install
[the fixture dependencies](../diagnostics/requirements-data.txt) before source
YAML audits.

```sh
python3 -m unittest diagnostics.test_coverage_cards diagnostics.test_ford_recipes diagnostics.test_silverado_recipes diagnostics.test_toyota_recipes diagnostics.test_honda_recipes diagnostics.test_montero_recipes diagnostics.test_traverse_recipes
python3 -m diagnostics.ford_recipes audit
python3 -m diagnostics.silverado_recipes audit
python3 -c 'import json; from diagnostics import traverse_recipes; print(json.dumps(traverse_recipes.audit()))'
```

The [Toyota source audit](toyota-legacy-preparation.md) and
[Honda source oracle](../diagnostics/HONDA-CHECKPOINTS.md#verification-and-remaining-issue-acceptance)
add checks against the pinned, separately prepared full catalog. Native runtime
and authenticated owner-flow test evidence is recorded in the child PRs; this
audit changes preparation descriptions only. It adds no vehicle IO, new binding,
permission/default change or new compatibility claim. The epic checklist stays
open until every required child behavior has source/protocol/controller/module
evidence, with unresolved outcomes preserved rather than silently promoted.
