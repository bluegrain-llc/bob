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

Vehicle selection is optional and recommended when starting OBD work. Adapter
setup, finite reads and monitoring work without a car. A separate Cars workspace
owns selection, registration and edits; a car icon in the conversation action strip
opens it. Sessions retain their original vehicle snapshot, including no-car state.
Changes to car profiles or selection apply only to future work.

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
FIRST VIEWPORT: retain the separate car list. Place knowledge
availability and package actions behind an explicit Car knowledge action; expand issue drafting inline with review before explicit submission.
FORM: seed: none (pinned), “for user car info is a single package”. Async state
changes use native progress indicators; errors keep saved packages and drafts.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

Independent-cars verification (2026-12-09): a fresh independent finish reviewer
validated 21 native captures across phone, dark phone at font scale 1.3 and tablet,
returning ship with no material design fixes. The unavailable specialized role
was replaced by a fresh default reviewer using the supplied finish instructions.
The review fixes passed 179 JVM tests, Android lint and debug/instrumentation APK
builds. Four native car UI tests passed; a final focused rerun passed the stronger
historical-capture identity assertion and car-knowledge download/offline/report/
removal plus bundled-definition acquisition and intentional Stop. The saved capture
render retains its original model/year after profile editing. Native fixtures use
synthetic data; TalkBack and physical vehicle/adapter compatibility were not checked.

Car knowledge finish evidence: twelve native captures cover missing, downloaded,
issue review and removal on phone, tablet and dark phone at font scale 1.3.
The full finish review requested bounded tablet reading width and readable,
concise update status. Its verdict pass scored both fixes resolved and returned
ship at that scope, with no observed fix-batch regressions. All three native
download/offline reuse/report/removal scenarios passed after the fixes.
Existing DESIGN.md matches the inherited Material system and remains unchanged.
No raster assets or native design detector were used. Synthetic fixtures prove
software behavior only; physical vehicle fitment remains unverified.


## Direction contract: independent cars and OBD

THESIS: a car is optional context for diagnostic work; managing a car never
requires an adapter and configuring an adapter never requires a car.
OWN-WORLD: extend cobalt/slate Material 3, native type, quiet rows, 24dp insets,
48dp actions and a bounded 640dp reading width. Workshop light follows the system
light/dark scheme. No raster imagery or new visual identity.
STORY: open Cars from the bottom conversation action strip, choose no car or a
saved car, add or edit Make, Model, Year, VIN and Notes, then return to work.
Manual VIN entry works; camera/photo scan controls explicitly say unavailable.
FIRST VIEWPORT: Cars title and close/back, selected-context explanation, an Add
car action, No car selection and flat car rows with independent edit actions.
The editor presents the five fields, VIN tools beside VIN and a clear Save car.
OBD configuration shows no car identity; reading entry recommends an optional
car with a separate-screen action and leaves read actions available.
FORM: seed: none (pinned), “split them completely” and “picking a car is done in a
separate UI”. Native navigation is the signature interaction: return to the exact
entry surface without launching any acquisition. Native focus and progress
feedback respect Remove animations and preserve drafts through recreation.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Direction contract: VIN entry

THESIS: acquire VIN text beside the Cars VIN field, then review it before changing
an existing draft. Camera, local dictation and paste share this confirmation.
OWN-WORLD: preserve native Material 3 cobalt/slate roles, 24dp page insets,
48dp actions and bounded tablet reading width. No new imagery or identity.
STORY: choose an input, understand processing/permissions, acquire text, correct
uncertain characters, explicitly use it in the draft, then Save car separately.
FIRST VIEWPORT: Scan VIN title/back, local-processing explanation, shared camera
label, framed live preview, image guidance and deliberate Start scanning action.
FORM: seed: none (pinned), “ability for AI to call that scanner” and “dictate VIN
number or paste it on the screen”. Detection advances once to editable review;
no decorative motion. Cancel and interruption preserve the car draft.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.
