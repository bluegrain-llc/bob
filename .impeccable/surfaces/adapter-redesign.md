---
version: 1
slug: "adapter-redesign"
primary_target: "design/adapter/index.html"
related_targets: ["design/adapter/app.js", "design/adapter/styles.css"]
---

# Adapter flow draft

Mode: Operate. Owner requested the complete Adapter flow with simpler screens,
after removing redundant Saved readings copy. This is a browser proposal only.

## Direction contract

THESIS: One decision per screen, with a useful Adapter overview between visits.
Remove repeated explanations and administrative status copy from routine pages.
The overview has no passive access/vehicle-reply status block or generic
connection-needs-attention notice. Specific failures belong to their controls.

OWN-WORLD: Inherit GarageAid's cobalt/slate Material language, system type,
flat destination rows, semantic light/dark colors and 48px preview action targets.
Keep the Back, Talk, Configuration and Pin arrangement. No new visual identity.

STORY: Choose a transport, connect the hardware, select the exact device,
and establish access. Settings take effect on selection or valid entry, without
an unsaved state, connection review or Save/Apply action. Separately test vehicle communication, choose
a reported ECU, review the finite read plan and explicitly save a local snapshot.
The owner's later correction removes the direct-read shortcut from this draft.

FIRST VIEWPORT: Desktop screen index beside a phone-width working canvas;
mobile puts preview navigation above the canvas. The overview leads with the
selected adapter, then connection and vehicle-test rows. No read-action block.

FORM: Local extension/recomposition of the existing Adapter flow; code-led.
Signature interaction: changing connection details invalidates test evidence
while Back, permission denial and AI unavailability retain established settings. Short
state transitions respect reduced motion. Setup remains separate from first-run
onboarding. All Android prompts, devices, AI text and readings are simulations.

FINISH: Exercise all four transports, denied/unknown/empty/interrupted states,
keyboard navigation, dark mode, 320px/200% text and tablet widths. Review rendered
evidence independently and publish the self-contained draft with show-to-human.
Preserve the incumbent native design authority and Android Adapter code.

## Verification

The initial version's four setup/save/test/ECU/read paths passed browser checks. Denial,
unknown pairing, empty discovery, cancellation, background completion, local
help without AI and keyboard choices pass. Fifty-four dark/200%-text screen
checks at 320, 390 and 840px have no horizontal overflow. Captures cover desktop,
phone, tablet, first use and denied access under `.impeccable/review/adapter-draft/`.

A fresh general reviewer substituted for the unavailable specialized finish
reviewer. Its Classic-only shortcut scope and redundant-copy findings were
corrected together. The final verdict scored both fixes resolved, disposition
**ship** at that correction scope. This is browser evidence, not native device,
physical adapter or TalkBack certification. Existing native tokens, system type,
flat rows, shared action geometry and light/dark roles remain authoritative.

The owner's later correction supersedes that version's connection-save model
and Classic shortcut: settings apply directly, the connection-review page is
removed, and the overview has no direct-read action. Earlier verification is
historical evidence for the earlier version, not approval of this revision.

Current browser checks pass all four direct-setting setup/test/ECU/read paths.
They verify that values apply before Done, invalid partial text preserves the
last valid value, and Back retains applied settings. Fifteen dark/200%-text
checks at 320, 390 and 840px pass for the changed overview and settings screens.
Current captures are in `.impeccable/review/adapter-direct-settings/`.

## Native implementation scope

The owner approved implementation. Preserve the incumbent Material system and
apply the approved overview and direct settings to Android, including all four
connection branches and the separate test/ECU/read-plan flow. Workshop adds
named persistent Adapters and selection; Personal keeps the single Adapter
flow. The binding capability matrix is `docs/design/app-views.md`. Personal
has no Clients, Worklog or renamed Maintenance history. Android captures are
real emulator output with synthetic registered devices and socket replies;
never present these as physical adapter validation.

## Direction contract for the Diagnostics draft

THESIS: Diagnostics is the entry point. A Workshop mechanic can distinguish
the adapter in use from the other registered units before opening a connection.

OWN-WORLD: GarageAid's Material shape, light and dark roles, and native-sized
actions. A tinted identity block uses the transport icon and a short hardware
identifier. Routine destinations are divided rows on the page surface.

STORY: Diagnostics leads to one Adapter in Personal and a registry in Workshop.
The registry leads to a shared adapter overview. Connection settings apply
directly and vehicle communication starts with a deliberate test.

FIRST VIEWPORT: The review controls sit beside the Android canvas at wide
widths and above it on phones. In Workshop the canvas starts with the active
registration, then other available adapters and Register adapter.

FORM: Code-led redesign of the existing Adapter preview. Changing the active
registration visibly moves its identity to the top and requires new test
evidence. In-progress operations keep the source with which they started.

FINISH: Run all transports, both app views, registration and switching,
recovery, keyboard access, dark mode and scaled text. Android navigation and
browser simulations have separate verification.

Chrome checks for this draft exercised the four transports, direct setting
application, Workshop registration and switching, Personal isolation, the
vehicle-test and snapshot sequence, permission recovery, unknown pairing,
empty discovery, interrupted reads, local help and keyboard choices. Layout
checks covered 36 dark-mode and 200% text combinations at 320, 390 and 840px.
The published browser viewer was exercised in both app views.
