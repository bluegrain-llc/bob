# Compact Cars workspace

Mechanics choose optional car context for future readings and manage profiles
and offline knowledge. Selection never relabels saved sessions or active
readings. No car is a valid selection. VIN acquisition and review, explicit
downloads, reviewed issue submission and confirmed account sync retain their
existing contracts; a VIN does not verify the car.

## Direction

A compact roster exposes selection and two management actions per car. Profile
editing and knowledge management open separate native views. The surface contract is
[Compact Cars workspace](../../.impeccable/surfaces/com-bluegrain-garageaid-vehiclesscreen-kt-47577e62.md).

The current source was checked against [DESIGN.md](../../DESIGN.md) and
`.impeccable/design.json`: semantic colors, native type and existing shape rules
are preserved within the cobalt/slate Material system.
Selected rows use `primaryContainer`, a cobalt outline and a check. Other rows
use the normal surface; secondary text uses `onSurfaceVariant`. Cards use the
existing 12dp shape, quiet outlines and Material type.
Controls retain native targets of at least 48dp. There are no new global tokens
or shipping raster assets; controls use the existing native vector icons.
The registry's pre-existing Russian narrative and button copy differ from the
English-first product and design records; that unrelated prose drift is unchanged.

## Roster and knowledge

The Cars bar exposes **Add car** at the far right, without a sync action or overflow menu. Each nonexpandable
row has a 64dp minimum height, an identity selection toggle, a 48dp Edit icon
and a 48dp knowledge status icon. Identity shows make/model and year followed by
the full VIN when present; metadata wraps rather than truncating the VIN.
Larger text can increase row height. Selecting a car moves it first while the
remaining cars keep their order. Selecting it again clears selection. There is
no separate No car row, selected-car chip or introductory readings copy.
The main Cars destination stays open after selection; the OBD car picker still
returns to its caller. Editing and knowledge actions do not select the car.

The knowledge icon exposes saved, pending and error state through native vector
glyphs, semantic colors and accessible labels. Opening it shows the dedicated
**Car knowledge** view with the car identity, real local package state and any
errors. Downloads and update checks use the backend; opening the view alone does
not start an explicit download. The **Download** or **Check updates** action has the fuller accessible label
**Download car knowledge** or **Check for knowledge updates**. Its overflow menu
keeps details, reviewed issue reporting and removal available. Existing removal
confirmation and monitoring restrictions remain in force. An indeterminate
progress indicator and **Cancel download** accompany a running download; cancel
retains saved knowledge and readings. Download state is shared with the roster
while navigating within Cars. Sync discloses the car details, VINs and notes
being sent and requires confirmation.

## Compact editor

Add car opens the existing empty profile form; Edit opens its saved values,
including notes. The editor uses a scrollable form and a separate bottom action row, keeping
**Cancel** and **Save car** visible above the keyboard. Make, model and year are
required; VIN and notes are optional. Model and Year share a row only when the
form's available width is at least 340dp and font scale is at most 1.2; otherwise
they stack. This threshold applies to the form after its horizontal insets.
Year range guidance appears for an invalid attempted save. Validation returns
the form to the top and exposes status as a polite live region.

VIN tools use a wrapping row of **Scan**, **Paste** and **Dictate**, each with a
48dp minimum target and an explicit VIN accessible label. Scanning and pasting
still open candidate review; dictation retains its local Vosk disclosure and
character review. Saving disables acquisition actions, and active dictation
disables Save. Compact copy does not remove VIN validity guidance or the warning
that a VIN does not verify a car.

## Browser studies and native verification

The prepared [browser drafts](car-drafts.md) in `design/cars/` record the compact
row, full-VIN and separate knowledge direction. They use synthetic data and
simulated operations; their transient LAN server and browser controls are design
evidence, not shipped Android features or proof of native behavior. The native
implementation uses its own Compose controls, persistence and backend operations.

Final validation on 2026-12-09 passed 228 JVM tests with zero failures, Android
lint, and debug app/instrumentation APK builds. The repaired APK passed all 15
API 35 emulator checks: seven phone, three dark phone at 130% text, two narrow
320dp phone at 130% text, and three 1280×800dp tablet checks. The current
26-capture manifest is local generated evidence at
`.impeccable/review/compact-native/review-packet.json`; the build log is
`/tmp/garageaid-compact-final-checks.log`. Independent native finish review
returned **ship** with no material fixes after opening all 26 required captures
and confirming production source hashes match the packet. The prior download
cancellation race is resolved, with cancellation guards and a deterministic
regression test for the final installation lock. Its local generated record is
`.impeccable/review/compact-native/finish-review.md`. This verdict covers the
reviewed compact native Cars and knowledge change. Earlier expandable-workspace
results remain historical evidence only.

Synthetic fixtures and emulator evidence establish no physical vehicle,
physical phone or TalkBack coverage. Native screenshots are review evidence,
not new app imagery.
