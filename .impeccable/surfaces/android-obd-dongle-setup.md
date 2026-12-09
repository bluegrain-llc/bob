---
version: 1
slug: android-obd-dongle-setup
primary_target: android/app/src/main/java/com/bluegrain/garageaid/ObdDongleSetup.kt
related_targets: [android/app/src/main/java/com/bluegrain/garageaid/ObdSettings.kt, android/app/src/main/java/com/bluegrain/garageaid/ObdGuide.kt, android/app/src/main/java/com/bluegrain/garageaid/ObdSetupHelp.kt]
---

# Native dongle guide

Mode: Operate. Ordinary extension of GarageAid's Compose Material 3 system. The owner approved the browser flow and requested native implementation. Preserve root DESIGN.md and .impeccable/design.json; compare finished screens against their native cobalt/slate colors, type, semantic surfaces and app bars.

THESIS: One page for each physical or Android action, followed by separate vehicle testing, a bounded read plan and retained evidence. Bluetooth is priority #1; Bluetooth LE (CX), Wi-Fi TCP and supported FTDI USB remain directly visible.
OWN-WORLD: Native Material 3 components, existing semantic palette and system type, 24dp page padding, 48dp minimum controls, labeled geometric connection diagram, existing RecoveryPage window/insets behavior. Dark and enlarged text use the same semantic system.
STORY: Pick connection, prepare hardware, allow contextual access, explicitly scan/select/pair or configure, review and save. Then select a vehicle, test ECU support, choose an ECU, review the read plan, save on phone, optionally upload. Recovery checks unknown outcomes and preserves evidence.
FIRST VIEWPORT: App bar and a short guide introduction followed by four settings rows, Bluetooth first. No advanced serial/profile terms on this entry page.
FORM: seed: none (pinned); “looks great, create it.” Build the approved browser reference in native Compose, adapting controls and geometry to Android. Code-led Operate build, not a raster comp build.
FINISH: Native implementation, phone/tablet/dark/large-text renders, Back/recreation, four-branch instrumentation and Android checks are recorded in docs/design/dongle-setup.md. The earlier baseline finish verdict was ship. Active AI control received its own review: the initial fix verdict is resolved, and the fresh ship verdict covers the two pairing/foreground-ownership corrections and retained 16-frame visual approval. Final native checks and the 320dp/font-2 touch reachability rerun pass. No detector applies to native Compose. No generated raster assets.

The browser remains a simulated reference. Native permission/pairing and connector code must use real OS observations. Never restore live access or ECU support from a saved receipt; do not auto replay scans, pairing, permission prompts, diagnostic reads or uploads. AI guidance can navigate and edit the visible draft one page per question, with explicit confirmation for device controls and saving; no provider selection or credentials in the flow. Camera and voice defaults remain governed by docs/design/onboarding.md.


## Delivered native surface

`ObdDongleSetup.kt` provides the Bluetooth-first overview and transport-specific
physical, access, selection, pairing/service, endpoint/rate, review and recovery
pages. `ObdSettings.kt` keeps vehicle selection/local add, explicit metadata sync,
ECU test/results, bounded read-plan review, local capture and separate upload in
the vehicle workspace. Draft edits apply only at Save; one preferences commit
writes saved connection fields and the account-keyed draft/receipt. Current OS
access and live ECU support are reobserved, not restored from a saved receipt.
Reads require saved-current settings. Opening/restoring never starts dependent
operations. Pending Bluetooth/USB targets must be explicitly reconciled before
another prompt; Classic voice pairing shares the guard and CX voice requests
redirect to the in-guide service check. Unknown uploads check the existing request
ID before any explicit retry. Local help works without AI. The foreground guide exposes its actual page and allowed operations to AI; it never authorizes device effects or saving merely by proposing them.

## Comparison with the incumbent system

Compared root DESIGN.md and `.impeccable/design.json` with the native source and
captured phone, tablet, dark and enlarged-text screens. Both authorities are
preserved. Native Material 3 app bars, buttons, outlined fields/cards, radio
selection and progress retain semantic cobalt/slate light/dark roles and existing
Android system type. The guide uses 24dp page padding, 48dp action targets and the
existing `RecoveryPage` system/IME insets with content bounded to 640dp. At font
scale ≥1.4 the footer scrolls with content and the diagram uses one wrapping text
legend. Canvas diagrams and native vectors introduce no raster assets.

Pre-existing Russian-first prose in the shared records conflicts with the newer
English-first product/setup direction; this surface follows the binding product
rules without refreshing those records. Browser pixel dimensions and its slightly
darker divider do not redefine native tokens.

## Verification boundary

JDK-17 Android app/instrumentation builds, 134 JVM tests and lint pass (zero lint
errors; 93 warnings, none in new dongle files). Native Android-36 emulator cases cover all four
entries, hardware guides, draft persistence, Back/recreation, real OS access denial
and no-replay recovery. The local native ELM socket fixture covers explicit ECU
test/read and upload-ID reconciliation without automatic backend requests.
Phone, dark/font-1.3 and tablet cases pass. Evidence lives under
`.impeccable/review/dongle/native/`; eleven executed emulator cases pass: eight phone/dark/tablet/narrow cases
(including 320dp/font-2 reachability) and three integration/recovery regressions. The baseline independent review returned `disposition: ship` for the
inspected source and 17 required device captures plus the approved entry reference;
its 200% assessment covers readable visible content, while separate native
instrumentation confirms full narrow-screen guide reachability.
Neither browser nor emulator evidence certifies physical adapters or TalkBack.
The complete source/state/research contract is in
[the delivery record](../../docs/design/dongle-setup.md).

## AI guide extension direction

The owner requires a request to connect a dongle to open this guide and let AI
accompany the person page by page. Exact local OBD/connect commands and model
`obd.setup` open and expand configuration; a request from Vehicle & readings
returns to configuration. The main assistant and in-guide questions share the
foreground controller, actual page, allowed operations, draft and state token.
Bluetooth inventory distinguishes paired Android devices from historical scan
results, without claiming proximity. USB choices carry exact attachment IDs.

At most one non-status `obd.guide` operation runs per user question. Navigation,
listed-device selection and documented field edits affect the draft. `edit_settings`
opens the appropriate page; Next on Review routes unfinished access. Device/OS
controls, scanning, pairing/CX service, network acknowledgement, baud confirmation
and Save become proposals with visible Confirm and Dismiss controls. Android
permission/PIN responses remain local. The guide grants no vehicle-read, upload
or camera authority, and guide-only questions do not enumerate cameras.

Tokens bind page, identity and live state; account changes, absent foreground
hosts and durable accepted IDs reject stale/repeated commands. Pause, detach and
host replacement invalidate the guide revision and remove pending proposals,
preserving the persisted draft/page. Resuming the same Activity cannot revive
an old token or confirmation. Native legacy pairing is blocked before reserving
an intent or starting hardware while the foreground guide owns the draft;
the backend also hides that tool and enforces `guide_pairing_required` at runtime.
The visible guide retains selected-device confirmation. Final native verification
passes, and fresh review resolves both identified corrections. A proposal is
consumed before its effect. Recreation retains draft/page and unknown hardware
intents, discards the pending UI proposal,
and does not promise the entire AI transcript. Reply loss/provider failure never
retries an accepted step. Local controls remain useful; first-run and vehicle help
remain read-only. Initial provider/camera/default rules are unchanged.

Eight extension emulator executions pass (two cases × phone, dark/font 1.3,
tablet and narrow/font 2). They cover all profiles, page/draft editing, stale and
duplicate IDs, confirmation, recreation, hidden-guide rejection and entry from
readings. Real BackendClient WebSocket delivery against fake AI verifies that
lost replies do not repeat accepted navigation. Backend evidence includes 119
Rust unit tests (13 ignored), three new guide pipeline cases, six existing OBD
cases and one first-run read-only regression. Matching backend deployment is
required for the tools; none was performed.

The all-four-connections UI regression and four final native cases also pass,
bringing the extension to 13 successful emulator executions. They cover legacy
pending-target/CX handoff, TCP vehicle test/read/capture and existing upload-ID
GET reconciliation, real WebSocket delivery/lost reply, and the new ownership
regression. The latter proves saved A cannot pair while draft B is shown, then
uses Home/resume on the same Activity to verify old-token rejection, proposal
removal and retained persisted draft/page. Fixture precondition and held-I/O
screenshot issues were corrected before the final passes; product timeouts and
test assertions were unchanged.

The 16 extension PNGs and XML captures are under
`.impeccable/review/dongle/ai-guide/{phone,dark-130,tablet,narrow-200}/`, with
`confirm-network`, `confirm-save`, `ai-reply` and `ai-unavailable` states. Phone
is 1080×2400/420dpi/font 1, dark uses font 1.3, tablet is 1600×2560/240dpi,
and narrow is 840×1800/420dpi/font 2 (320dp). At font ≥1.4 the footer scrolls
with content, preserving reachable wrapped controls. The initial narrow helper
had insufficient scroll range; bounded real touch scrolling passes. The narrow
network-confirmation PNG and XML reflect different scroll positions; the PNG and
touch result show Confirm. The fresh review returns `disposition: ship` after
inspecting both fixes and their passing focused logs; it did not rerun the tests.
This is a bounded two-fix verdict with retained 16-frame visual approval. No
layout or paint changed, so no recapture was required. It is not whole-app,
physical-hardware or deployment approval. The report is
`.impeccable/review/dongle/ai-guide/finish-review.md`. No physical adapter, real
Gemini or TalkBack certification is established by these fixtures.

## Approved lightweight implementation

Mode: Operate. The owner approved design/dongle-light/ and requested native implementation and PR merge.

THESIS: One task and one primary action per setup page; details and assistant help open on demand.
OWN-WORLD: Preserve native Material 3 cobalt/slate colors, system type, 24dp insets and 48dp targets. Use flat tonal radio rows and the approved geometric connection diagram.
STORY: Choose connection, prepare, allow contextual Android access, select an exact adapter, pair/check, review, save, then deliberately enter vehicle testing. Local help and existing recovery remain available without AI.
FIRST VIEWPORT: Quiet OBD app bar with Help, thin progress, short question, four connection rows and one Continue footer. Footer joins scrolling content at enlarged text. A Help sheet explains the current underlying page without changing its AI authority.
FORM: seed: none (pinned); owner: “perfect implement it create pr and merge it when done”, approving the lightweight browser draft. Native code-led build adapts the approved composition to Android dp/sp and live observations.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.


Lightweight delivery: the approved composition is implemented in native Compose
and documented in docs/design/obd-lightweight-setup.md. Existing DESIGN.md and
design tokens are preserved and were compared against 14 phone, dark, tablet
and 320dp/font-2 captures. The fresh independent finish reviewer returned
`disposition: ship` for the captured native surface and bounded OBD source, with
no material fixes; a default reviewer substituted for the unavailable specialized
role. Eight phone regressions and the dark/tablet profile cases pass, as do the
228 JVM tests, debug/release lint and app/instrumentation builds. Evidence is in
.impeccable/review/obd-light-native/ and artifacts/obd-light-isolated-*.log.
Physical adapters, live Gemini, motion and TalkBack remain outside the verdict.
No native detector applies and no raster assets ship.
