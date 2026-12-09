# Compact Cars workspace

Mechanics choose optional car context for future readings and manage profiles
and offline knowledge. Selection never relabels saved sessions or active
readings. No car is a valid selection. VIN acquisition and review, explicit
downloads, reviewed issue submission and confirmed account sync retain their
existing contracts; a VIN does not verify the car.

## Direction

A compact roster becomes a workspace for the car being inspected. Its actions
and knowledge stay within its expandable card. The surface contract is
[Compact Cars workspace](../../.impeccable/surfaces/com-bluegrain-garageaid-vehiclesscreen-kt-47577e62.md).

The final source was checked against [DESIGN.md](../../DESIGN.md) and
`.impeccable/design.json`: semantic colors, native type and existing shape rules
are preserved within the cobalt/slate Material system.
Selected headers use `primaryContainer`, a cobalt outline and an explicit
**In use** label. Other headers use the normal surface; secondary text uses
`onSurfaceVariant`. Cards retain 16dp corners, quiet outlines and Material type.
Controls retain native targets of at least 48dp. There are no new global tokens
or shipping raster assets; controls use the existing native vector icons.
The registry's pre-existing Russian narrative and button copy differ from the
English-first product and design records; that unrelated prose drift is unchanged.

## Roster and knowledge

The Cars bar exposes **Add car** and a menu for **Sync cars**. **For new readings**
and **Saved sessions keep their original car** explain selection briefly. A tonal
**No car** row precedes tightly spaced headers showing make/model, year and the
VIN suffix when available. The header is a disclosure button with expanded or
collapsed state; opening it does not select the car. Disclosure is immediate
and preserves list position.

Expanded cards place **Use car** and **Edit** first, then the full VIN, notes and
**Car knowledge**. Knowledge state, progress and errors remain visible. The
compact **Download** or **Check updates** action has the fuller accessible label
**Download car knowledge** or **Check for knowledge updates**. Its overflow menu
keeps details, reviewed issue reporting and removal available. Existing removal
confirmation and monitoring restrictions remain in force. Sync discloses the
car details, VINs and notes being sent and requires confirmation.

## Compact editor

The editor uses a scrollable form and a separate bottom action row, keeping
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

## Verification — 2026-12-09

The final build passed 226 JVM tests, Android lint, and debug app and
instrumentation APK builds. On API 35 emulators, 14 native scenarios passed
across runs, including a focused rerun after correcting the busy-state test
selector.

Captures cover light phone (411dp, font scale 1.0), dark phone (font scale 1.3),
narrow phone (320dp, font scale 1.3) and light tablet (1280×800dp, font scale 1.0).
The local generated native screenshot manifest is
`.impeccable/review/car-workspace/final/review-packet.json`.
These use synthetic car and knowledge fixtures. They establish no physical
vehicle, physical phone or TalkBack coverage. Native screenshots are review
evidence, not new app imagery. A fresh independent default reviewer, substituting
for the unavailable specialized role, inspected all 26 required captures and
returned **ship** with no material fixes. The bounded review is local generated
evidence at `.impeccable/review/car-workspace/final/finish-review.md`.
