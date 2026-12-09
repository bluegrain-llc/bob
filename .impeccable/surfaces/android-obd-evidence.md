---
version: 1
slug: "android-obd-evidence"
primary_target: "android/app/src/main/java/com/bluegrain/garageaid/ObdEvidence.kt"
related_targets: ["android/app/src/main/java/com/bluegrain/garageaid/ObdDataView.kt", "android/app/src/main/java/com/bluegrain/garageaid/ObdSettings.kt", "android/app/src/main/java/com/bluegrain/garageaid/VehiclesScreen.kt"]
---

# Native OBD evidence

Mode: Operate. Extend the existing Android Material 3 cobalt/slate system.
Authority: approved code-led browser drafts in design/obd-data, translated into
native Compose rather than browser styling. Equal owner and mechanic emphasis.

Vehicle selection belongs to the preceding Vehicles workspace. Every OBD entry
requires an account-scoped working vehicle. OBD receives that context and shows
its identity read-only: no picker, registration form, or change-car action.
Sessions retain their original vehicle snapshot. Legacy sessions stay unbound.

Seven evidence lenses: overview, faults, signals, readiness, comparison, costs,
coverage. Use real retained evidence only. Explain unavailable source/acquisition
paths; never ship synthetic values, health scores or unsupported repair claims.
Graph/table share samples, timestamps, gaps and selection. Keep the focused lens,
audience and sample available to AI. Monitoring remains independent of navigation
and voice; Stop remains accessible. Upload/review actions retain existing consent.

Material typography, semantic colors, 48dp touch targets, a native evidence-view menu on
phones, bounded readable width on tablets; support dark theme and enlarged text.
Verify native emulator renders and domain tests. Browser artifacts remain a
simulation, not proof of native acquisition or vehicle fitment.

Finish: independent full review returned ship for the supplied browser/native
surfaces. All 20 required captures valid; no material findings. Phone, dark
font1.3 and tablet navigation, shared-sample/recreation and finite acquisition
checks passed. Physical vehicle validation remains outside this evidence.
Existing DESIGN.md and design registry were preserved as an ordinary extension.

## Direction contract: car knowledge

THESIS: Vehicles presents one downloadable knowledge package per selected car;
shared engine and transmission storage remains an implementation detail.
OWN-WORLD: inherit native Material 3 cobalt/slate roles, Roboto, quiet rows,
24dp page insets and 48dp actions. No new visual identity or raster assets.
STORY: select a car, see whether knowledge is saved, download/update or remove
it, and prepare a private package issue without needing an adapter capture.
FIRST VIEWPORT: retain the vehicle picker and Open OBD action. Place knowledge
availability and package actions immediately below the selected vehicle's work
actions; expand issue drafting inline with review before explicit submission.
FORM: seed: none (pinned), “for user car info is a single package”. Async state
changes use native progress indicators; errors keep saved packages and drafts.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

Car knowledge finish evidence: twelve native captures cover missing, downloaded,
issue review and removal on phone, tablet and dark phone at font scale 1.3.
The full finish review requested bounded tablet reading width and readable,
concise update status. Its verdict pass scored both fixes resolved and returned
ship at that scope, with no observed fix-batch regressions. All three native
download/offline reuse/report/removal scenarios passed after the fixes.
Existing DESIGN.md matches the inherited Material system and remains unchanged.
No raster assets or native design detector were used. Synthetic fixtures prove
software behavior only; physical vehicle fitment remains unverified.
