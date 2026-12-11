# Phone activity status bar — design draft

Proposed Android phone UI only. This document and `design/phone-status-bar/`
are a review draft, not shipped native functionality. The browser uses synthetic
OBD, Bluetooth, video and time values. No hardware, recording or permission APIs
are invoked. Existing native colors, typography, top bar and task pages remain
the design authority. Visitor mode: Operate, for a mechanic checking and controlling
ongoing work without losing the current task.

## Placement and appearance

Add a compact activity strip to the shared phone task shell, immediately above
the Android navigation/gesture inset. This is conditional status UI, not a new
destination navigation bar. It appears in both Personal and Workshop. It is
absent from onboarding, Android system screens and expanded/tablet layouts.
Do not change those layouts as part of this feature.

Reserve the strip's height in the layout; never cover task actions, media or
fields. Snackbars appear above it. With the keyboard open it sits above the IME;
focused fields remain scrollable into view. When the last status expires, the
whole strip collapses and returns its space to content, without resetting scroll
or form state. Keep the existing top-bar Back, Talk and Pin behavior.

Use the native surface-container role, a quiet divider and native vector icons.
Each item is an accessible button with a minimum 48dp touch target, at least 8dp
between targets, a 24dp icon and a short visible state label. Text can wrap and
increase strip height at large font sizes. Never rely on color, blinking or an
unexplained icon alone. A red record icon means actively recording; the stopped
state uses an outlined stop/check icon and neutral text. Bluetooth uses cobalt
when connected and a slashed icon with explicit text when disconnected.

The initial scope has three stable slots: OBD data, Video, Bluetooth. Omit empty
slots; preserve relative order. Typically one or two are present. Three fit a
compact phone with two-line labels. At extreme text scaling, use two items and a
labeled More button to a full Activity list, never inaccessible clipped icons.
The Video slot keeps its camera icon through Recording, Saving and Saved. The
browser draft opens on the video viewfinder with all three slots visible.
Do not add every configured capability to the strip. Later activities must have
a real running state, a control destination and a defined terminal event.

## Visibility and retention

Default **Keep stopped statuses: 10 minutes**. One shared, phone-local preference
under Home → Settings → Appearance → Activity status bar controls all stopped
items. Offer 1, 5, 10, 30 and 60 minutes, plus a custom whole number from 1–60.
Use an explicit Save changes action; Back/Cancel discards the draft. Explain:
“After an activity stops or Bluetooth disconnects, keep its status here briefly.
This does not keep recording or Bluetooth running.”

An activity that never ran has no item. Each actual terminal event has its own
timestamp. Hide that item at `terminal time + configured delay`, including the
exact boundary. The browser's time controls demonstrate this without waiting.

| Item | Visible active states | Visible recent states | Opens |
| --- | --- | --- | --- |
| OBD data | Reading, Monitoring, Recording, Stopping, Saving | Stopped, Saved, Interrupted, Failed | Existing Diagnostics → Read and monitor workspace, focused on its current/last session |
| Video | Recording, Stopping, Saving | Saved, Stopped, Interrupted, Save failed | Existing Capture → Video screen, focused on its current/last capture |
| Bluetooth | Connecting, Connected, Disconnecting | Disconnected, Connection failed; Access needed/Unknown after loss of verification | Existing Settings → OBD adapter connection screen |

A connected Bluetooth session is active even when no data is being recorded, so
it stays visible. Radio enabled, permission granted and pairing alone do not
count as a verified app connection. Track the selected GarageAid OBD adapter,
not an unrelated headset. Disconnected Bluetooth disappears after the same idle
window, as requested; it is not a permanent warning. A fresh install with no
relevant use has no disconnected icon.

Saving/stopping remain visible until completion; never expire work in progress.
Retention starts from a verified terminal outcome. A subsequent error update
must not keep extending it. A failed save is labeled honestly and remains
available for recovery in the regular Capture/Library route after expiry.
On Bluetooth loss, immediately replace Connected with Disconnected and end the
data recording as Interrupted once its service confirms that outcome. Keep the
two statuses independent. Monitoring recovery must not imply recording restarted.
Reconnection never automatically starts a new recording.

Reactivation replaces the same item immediately; no duplicates or stale expiry.
Navigation, tapping a status, wake/sleep, provider fallback, rotation and opening
a control page never extend retention. Preserve terminal times across process
recreation and backgrounding; reconcile against service/device truth on return.
Never restore a stale Running state from a saved UI snapshot. Across a device
reboot use durable event time conservatively and refresh unknown device state;
wall-clock changes must not resurrect expired items. Apply a saved delay change
to existing terminal times: shortening may hide items immediately, lengthening
may show a still-retained recent event. Keep the most recent terminal event for
each activity for at most the supported 60-minute window, without creating a
new activity history database. This status timer is entirely separate from the
binding 120-second shared-camera memory rule.

## Tap and regular navigation

Tapping opens the exact same full task page used by normal navigation, focused
on the activity/session represented. It never starts, stops, connects or grants
access on its own. System Back and top-bar Back return to the originating page
with scroll, field drafts and selected record preserved. Pin blocks unsolicited
AI navigation; a deliberate status tap is explicit user navigation.

- **OBD:** Home → Diagnostics → Read and monitor. Show actual adapter, current
  recording/monitor state, elapsed time and current/last session. Use explicit
  Start recording / Stop recording and the existing monitoring controls. Start
  is unavailable without a verified connection. Stopping a recording need not
  disconnect the adapter. Saved readings remain a regular destination.
- **Bluetooth:** Home → Settings → OBD adapter. Reuse its connection UI. Show
  phone radio state, selected adapter, connection state and last verification.
  Connect/Disconnect changes the selected connection. If it carries a recording,
  confirm “Stop recording and disconnect?” before a user-requested disconnect.
  Offer Cancel; never silently discard the recording. Android retains pairing
  and permission consent. Use exactly one stateful Bluetooth access button:
  Configured / Access needed / Cannot verify access, opening the relevant Android
  consent/settings screen. No separate Check/Allow/Settings access buttons.
- **Video:** Home → Capture → Video. Use existing explicit Start/Stop and
  finalization behavior, one shared camera and recording limits. The recording
  screen shows the viewfinder with elapsed time and one Stop recording button.
  The Video item in the bottom strip carries the recording state. The top bar
  shows Back and the page title. Opening a
  recent status opens the last result and its saved-file/recovery action;
  beginning another capture requires an explicit action. Preserve the current
  native rule that leaving/backgrounding the video viewfinder stops and saves
  once. This status proposal does not introduce background video capture.
- **Retention:** Home → Settings → Appearance → Activity status bar. This page
  remains available even when the strip has no visible items.

## Feedback and accessibility

Connection/device observation may return Unknown; do not equate it with
Disconnected or Connected. Refresh passively on app resume and Android return.
Opening the bar or a page must never trigger a permission prompt, recording or
connection attempt. Preserve accepted work through AI fallback without replay.

TalkBack labels include activity, source, state and destination, for example
“OBD data, recording through OBDLink CX. Open Read and monitor.” Announce meaningful
state transitions once, not every elapsed-time tick. Do not steal focus when an
item appears or expires. Honor Remove animations; otherwise use a short Material
size/fade transition. Use semantic light/dark roles and text scaling.

The strip complements Android ongoing-activity/recording notifications and
system privacy indicators; it never substitutes for them.

## Acceptance scenarios for a later implementation

- Idle app: no strip; Diagnostics, Capture, adapter controls and timeout setting
  remain reachable through normal UI.
- OBD recording with verified Bluetooth: separate Record and Connected buttons;
  either opens its existing control page without changing the activity.
- Stop OBD: Stopped/Saved appears immediately; Bluetooth remains Connected;
  the OBD item hides at 10 minutes by default. Reopening it does not reset expiry.
- Lose Bluetooth: show Disconnected and verified Interrupted recording state;
  hide both independently after their own deadlines. Saved partial data remains
  discoverable through Diagnostics. No automatic recording restart on reconnect.
- Record video: existing capture-only lifecycle and single-save guarantees hold;
  Saving cannot expire; a saved/recent status links back to its result.
- Restart process or wait in background: no extended grace period or false
  running state; Android access denial returns to the retained draft.
- Save a different timeout: recalculate from actual terminal times; Cancel does
  not change it. Font scaling, dark mode, keyboard, snackbars and compact phones
  retain legible labels, 48dp targets and unobscured task controls.

Native implementation, physical Bluetooth/camera verification, Android consent,
TalkBack and native layout validation remain future work. The interactive
browser draft demonstrates the proposed states and navigation only.

## Draft verification

Browser checks passed for idle-window expiry, normal navigation with the strip
hidden, timeout Save/Cancel, disconnect confirmation, reconnect without recording
restart, saving without expiry, and video save when leaving Capture. All eight
sample states and the four control destinations were checked for horizontal
overflow at 320, 390 and 1440px review widths. Rendered light and dark previews
were inspected. These are browser mockup checks, not Android device validation.

## Android implementation

The phone shell uses the existing Diagnostics → Metrics workspace for OBD data.
Diagnostics → Adapter → Connection → Bluetooth connection controls the selected adapter.
In Workshop, open a registration from Diagnostics → Adapters first. The Bluetooth
item appears inside Diagnostics and follows GarageAid's actual link. A paired device alone does
not show Connected. The adapter page can open an idle link without requesting
vehicle data. Diagnostic reads take ownership of the transport and release it
when the read ends. A phone Bluetooth recording interrupted after its link opens
keeps partial readings and requires a new explicit start.

Capture → Record video opens the focused viewfinder. The same bottom bar also
shows video started through the assistant and opens its Stop control or saved
file. Temporary activity status expires independently from saved files and
readings. Preferences and recent terminal events are local. A device reboot
clears recent statuses because the previous boot's monotonic clock cannot
reliably prove their age.
