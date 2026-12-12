# Compact Cars workspace

Mechanics choose optional car context for future readings and manage profiles
and offline knowledge. Selection never relabels saved sessions or active
readings. No car is a valid selection. VIN acquisition and review, explicit
downloads, reviewed issue submission and confirmed account sync retain their
existing contracts; a VIN does not verify the car.

## Direction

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

## Native verification

Synthetic fixtures and emulator evidence establish no physical vehicle,
physical phone or TalkBack coverage. Native screenshots are review evidence,
not new app imagery.
