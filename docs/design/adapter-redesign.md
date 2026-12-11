# Adapter flow

Owner scope: the complete Adapter flow with simpler screens. The interactive
proposal is in `design/adapter/`. All devices, Android dialogs, AI text and ECU
readings are synthetic. The browser remains a simulation; the native implementation is described below.

Start in Diagnostics. Workshop shows the adapter in use above other registered
adapters and offers Register adapter. Personal opens its single Adapter directly.
The overview shows the selected adapter, Connection and Test vehicle connection.
There is no “Read once” action or snapshot-save explanation. All transports lead to
vehicle preparation, an explicit support test, reported ECU selection and a
read-plan review before collecting a snapshot.
It omits the passive access/vehicle-reply summary and the generic connection
warning. Access state stays on its single access control; specific failures
appear with the relevant operation and recovery.

All four connection paths have separate hardware and device/access screens.
Connection settings take effect on selection or valid entry. There is no
unsaved-change state, change summary, connection-review page or Save/Apply step.
Invalid partial input does not replace a valid setting; Back keeps settings
already established. Connection details and supported profiles remain available.
Bluetooth and the selected USB attachment each have one stateful access button.
Wi-Fi acknowledgement does not claim a verified association. The serial-speed
choices follow the native FTDI implementation. A saved car remains optional.

Preview controls expose denied access, no devices, uncertain pairing, missing
vehicle replies, interrupted reads, unavailable AI, dark mode and 200% text.
Returning from a simulated Android screen does not trigger another operation.
Navigation preserves an ongoing sample operation; Stop retains received replies.
The local instructions remain usable without AI.

The earlier browser checks exercised all four connection/save/test/ECU/read paths,
recovery, keyboard choices and 54 screen/width combinations at 200% text. They
precede the owner's direct-setting and no-shortcut correction. Captures cover
desktop, phone, tablet and 320px layouts. These checks do not establish native
Android, physical-adapter or TalkBack behavior. The inherited native tokens and
components remain authoritative in root `DESIGN.md` and its existing sidecar.

After the correction, browser checks pass all four direct-setting setup/test/
ECU/read paths, validation of partial input, retention on Back and 15 dark/200%
layout checks for the changed screens. The mandatory first-run onboarding review
remains separate and unchanged.

## App-view scope

Personal keeps this single Adapter flow. Workshop adds the reusable Adapters
registry and switching behavior specified in [app-views.md](app-views.md).

## Native implementation

Android implements the Diagnostics layout with a single assistant UI path,
`/diagnostics/adapter`. Workshop groups the adapter in use above the other
registrations and opens their connection settings from the same registry.
Personal opens its own Adapter directly. The vehicle-test page shows the
preparation diagram and keeps saved evidence and reports within reach. The overview contains the current
adapter identity, Connection and Test vehicle connection. Valid settings persist
as they are entered or selected; incomplete input stays in the field and does
not replace the last valid active value. Serial speed applies on selection.
There is no connection review, Save/Apply action or direct read shortcut.
AI access suggestions use the same stateful Bluetooth or selected-USB access
button; they never add a second access-confirmation button. First-run onboarding
retains its separate mandatory review.

Workshop adds an Adapters destination with named registrations. Personal keeps
one Adapter and independent settings. Registration and selection persist on the
phone per account. Selecting a registration restores its connection settings,
requires fresh Wi-Fi acknowledgement or exact USB attachment/access where
applicable, and starts no hardware operation. A running or starting recording
blocks adapter and view switching. Unresolved USB access must be reconciled
before switching; unknown Bluetooth pairing remains reserved across selections.

Legacy active connection values migrate without applying an old unsaved draft.
Historical captures remain available. Adapter identity is part of Workshop test
and retry context, so another registration cannot reuse a test or retry plan.
Backend guide instructions now describe directly applied settings; deploy the
backend instruction update with the Android change. No external AI keys move to
the phone. Physical adapter compatibility and TalkBack operation require device
validation beyond emulator and socket-fixture checks.
