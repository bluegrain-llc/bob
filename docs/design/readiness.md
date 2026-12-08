# Task readiness and recovery

Status: native implementation with an interactive design reference.
`design/readiness/` remains a browser simulation, separate from native functionality. All device names, observations, storage values,
system prompts and AI responses in the preview are illustrative. No real device,
permission, recording, network check or upload is performed.

## Scope and direction contract

Operate mode. Extend the current native conversation, device settings and media
surfaces for English-speaking mechanics. The approved preview and specification cover all nine improvements; the native
implementation extends the existing Android workflows.

THESIS: Put the next useful action beside the blocked task, with the mechanic's
conversation and accepted work still present.

OWN-WORLD: Inherit GarageAid cobalt, white/slate surfaces, semantic dark colors,
system sans-serif, 48dp targets and quiet Material rows. English copy follows
PRODUCT.md and the binding onboarding rules; older Russian copy in DESIGN.md is
pre-existing documentation drift, not the authority for this extension.

STORY: Request a task, see the observed blocker, grant access deliberately, return
to the same task and see what became available. Reading and sending stay separate.

FIRST VIEWPORT: A short conversation leads directly into one outlined recovery
card, with task identity, observed state, explanation and a full-width primary
action. The existing voice hint and tools remain below the conversation.

FORM: seed: none (pinned), “design UI changes for all these features”; extend the
existing conversation and contextual settings. Signature interaction: a recovery
card updates in place after a simulated system return, retaining task context.
Brief transitions honor reduced motion. Review controls remain outside the app.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Shared behavior

Use one native TaskReadiness model for touch controls, conversation cards and AI
context. It contains task ID, task kind, selected target, observation time,
capability, permission, service state, blocker, permitted next actions and retained
progress references. Treat missing, stale or inaccessible observations as unknown.
Recheck on foreground return and relevant OS/device changes. Never infer power,
pairing, compatibility or a live connection from a saved address or device name.

Passive checks may inspect permitted local state. Scan, pair, connect, read,
capture, microphone tests and upload are explicit actions. AI can request the same
native recovery UI but cannot manufacture an enabled button, select an unconfirmed
target or approve Android consent. Validate target and state again at activation.
Pending system requests bind to a task/target; ignore stale results after target
change. Disable duplicate submissions while pending. A cancelled prompt returns
to the task with its choices intact and a usable alternative.

Cards show title, plain-language state, one short consequence and one primary
action. Secondary actions use text buttons. Technical evidence lives in Details.
Resolved cards remain a compact historical receipt with checked time, not a claim
that hardware remains connected forever. No permanent management toolbar is added.

## Feature and state specifications

### 1. Bluetooth readiness

Entry: selecting Classic/BLE, opening configured Bluetooth setup, requesting a
dongle task by voice/text, or returning from Android settings. Only Bluetooth
tasks surface Bluetooth prompts; Wi-Fi/USB tasks do not.

| Observed state | Copy | Primary action |
| --- | --- | --- |
| No Bluetooth hardware | Bluetooth is unavailable on this phone. | Choose connection type |
| Permission not granted | Allow access to connect your dongle. | Allow Nearby devices |
| Denied, can ask again | Bluetooth access wasn't allowed. Your choice is saved. | Try permission again |
| Prompt unavailable | Allow Nearby devices in GarageAid permissions. | Open app settings |
| Power off | Bluetooth is off. Turn it on to find your dongle. | Enable Bluetooth |
| Turning on | Waiting for Android to enable Bluetooth… | Disabled pending button |
| No adapter selected | Bluetooth is on. Choose your dongle next. | Find my dongle |
| Selected, not paired | Pair your selected adapter with this phone. | Pair selected adapter |
| Pairing uncertain | Android pairing wasn't confirmed. Check its status first. | Check pairing status |
| Paired | Adapter paired. Vehicle communication has not been tested. | Review vehicle test |

Native integration uses ACTION_REQUEST_ENABLE with BLUETOOTH_CONNECT where
required; Bluetooth settings is a fallback. Recheck actual state rather than
trusting activity result alone. A successful enable action never starts scanning.
Pairing uses the existing authenticated at-most-once selected-adapter action.
No PIN guessing and no automatic pair retry after an uncertain outcome.

### 2. Assistant action cards

Render trusted native action IDs against the shared readiness snapshot, not
arbitrary model-provided intents/URLs. An inline card is linked to its originating
message and task. Tap or an explicitly supported voice command invokes the same
action. Permission/system steps always retain text/touch alternatives. Denial or
AI fallback keeps the card usable locally. A resolved card becomes a receipt;
historical buttons cannot repeat an accepted side effect. Show a status check
instead when completion is uncertain.

### 3. Staged dongle guide

Replace the long settings modal with a full-height native child screen, Back to
the originating conversation or settings destination. Show one active stage and
a compact step summary: Phone access → Choose dongle → Pair if required → Vehicle
test → Ready for readings. Wi-Fi and USB omit pairing and use network/USB access
steps. Classic SPP, OBDLink CX BLE, Wi-Fi TCP and supported FTDI USB retain exact
existing limits. Unknown profiles stay explicitly unsupported.

Adapter rows show friendly name, address suffix, selected state and observed
pairing status; names never establish compatibility. Manual MAC/IP/port/baud
configuration is available in Advanced, with existing validation. Selection is
explicit; the AI cannot choose a nearby device by name alone. Car selection
precedes an explicit Discover ECUs action, which communicates with the car and
retains local evidence. ECU selection follows discovery and precedes Read and
save. A positive reply means the selected ECU
responded, not that all modules or vehicle fitment are verified. Read and save and
Send capture remain separate actions. Back preserves all accepted choices.

### 4. Scan explanations

| State | Recovery |
| --- | --- |
| Scan running | Indeterminate progress, Cancel scan; no invented percentage |
| Scan cancelled | Preserve previous results as previously found with age |
| Scan complete, zero discoveries | Explain completed scan; check adapter power/profile, then Scan again |
| Scan failed | State scan failure separately; inspect access/service before retry |
| Android 11 Location missing/off | Explain scanning requirement, request permission or Open Location settings |
| Multiple results | Explicit selection, Show other devices, no automatic pairing |
| Device no longer discoverable | Explain unknown availability; saved identity is not proof of proximity |

Distinguish already-paired inventory from discoveries in this scan; a paired row
does not establish that the adapter is powered or nearby. A retry starts a new
bounded scan only after user activation. Keep Cancel and current step visible.

### 5. Dongle network versus AI connection

Show independent Adapter and AI service rows, each with observed/unknown state
and last-check time. An adapter network with no internet may still support local
readings. Copy: “Dongle network selected. AI service is unavailable. You can save
readings locally.” Network association alone is not a tested adapter connection.
Offer Continue locally and Check AI connection. Open Wi-Fi settings only on tap.
Do not silently change networks or route traffic over mobile data. Explain that
mobile data may be needed and that switching networks may interrupt the dongle.
Gemini remains preferred; Vosk local recognition stays available automatically,
with an honest statement that it cannot provide offline AI answers.

### 6. Voice check

Entry: voice recovery card or Settings → Voice → Check voice. Show microphone
permission, Android privacy/service status when observable, input-test state and
speech-output status. Unknown or Android-muted input must not be diagnosed as a
specific other app using the microphone without evidence.

Allow microphone leads to OS consent; Test microphone asks explicitly to start a
short local test, displays listening duration/Stop and releases capture at end or
Back. Show input level and “Input detected”, never assert intelligibility from
level alone. Native implementation must arbitrate the existing single microphone
stream. Play test voice is a separate action; muted volume offers Open sound
settings/instructions, not a new AI question. Type instead opens the existing
composer with draft retained. Gemini→Vosk status changes preserve accepted work.

### 7. Camera recovery

Entry: selected source missing/access denied before a photo/video task. Show the
selected source name and observed connection/access state. Offer the specific
access action or Choose another camera. Inventory labels supported photo/video
capability and connection/permission status honestly; screen capture remains
outside the shared picker with its own consent.

Choosing a camera explicitly selects it; it does not capture. Show “Rear camera
selected. Tap Take photo when you're ready.” Photo/video share the configured
default and active override. Persist active selection for exactly 120 seconds
after last successful use; explicit selection wins until first use. Recording
retains its source through stop, and selection/inspection is blocked during it.
Never refresh the timer from opening this recovery UI or returning from settings.

### 8. Storage before recording

Check available app-volume space and conservative peak space for raw video,
temporary microphone PCM, audio encoding and finalized media before start. Show
observed free bytes and estimated required headroom as estimates; do not imply
the 200 MiB output limit equals peak space. Unknown capacity gets a recoverable
message. Low space offers Review saved media and Check space again. Review
preserves task and selects nothing automatically. Deletion identifies file/count
and requires confirmation. Never automatically delete media or start recording
after cleanup. Adequate space gives Ready to record, then explicit Start recording.

### 9. Interrupted tasks and retained work

| Outcome | Receipt and next action |
| --- | --- |
| Partial OBD read | Received replies saved locally; Review saved replies; new read separate |
| Monitoring gap | Last observation age, reconnecting state and Stop; preserve gaps |
| App/process interrupted monitoring | Monitoring stopped; no restart until explicit user action |
| Question failed before acceptance | Draft saved; Retry question explicitly |
| Question completion unknown | Completion unknown; Check request status before offering retry |
| Upload result unknown | Check upload status using retained operation ID; no resend button until reconciled |
| Camera permission restored | Access restored; explicit Take photo/Start recording remains |

Existing active monitoring may reconnect with bounded backoff as currently
implemented; finite reads, captures, uploads and pairing are never replayed by
this recovery layer. Preserve raw evidence and distinguish saved on phone from
sent to server. Reports/sharing retain separate payload review and consent.

## Layout and accessibility

Compact: full-width conversation card with 16dp padding, 16dp radius, native
body/title roles, minimum 48dp actions and 8dp between targets. The child guide
has a top Back bar, scrollable content and visible bottom primary action inside
system/IME insets. The action strip and focused English hint remain in the
conversation; child screens use Back rather than duplicating the strip.

Expanded: retain native navigation rail and readable conversation measure; the
guide can occupy an adjacent pane with the originating dialog visible. Do not
stretch forms across the tablet. TalkBack announces state transitions once,
describes selected device and checked time, and moves focus back to the invoking
action after an OS return. Icons always have text; errors never depend on color.
Text scales to 200%; controls wrap and content scrolls. Back never discards drafts
or replays tasks. Honor Remove animations and light/dark semantic roles.

## Preview operation

Run `python3 -m http.server 19081 --bind 0.0.0.0 --directory design/readiness`.
Open `http://<workstation-IP>:19081`. The public directory contains only the
simulation's HTML, CSS and JavaScript, no credentials or private device data.
Reviewer scenario/state controls, reset and theme are outside the app preview.
Simulated Android dialogs explicitly state that they do not change the phone.
Scenario choices are retained locally and Reset restores illustrative defaults.
The interactive staged guide demonstrates Classic SPP; BLE, Wi-Fi and USB
adaptations are specified above rather than presented as complete native flows.

## Native implementation and acceptance

Implement readiness observation in a dedicated module rather than scattering OS
checks into Compose and prompt strings. Compose renders structured state/actions;
MainActivity owns activity-result launches; services own actual operations. Extend
ObdAssistant.status without collapsing unsupported/off/permission/unknown states.
Keep the existing authenticated device-action and operation-ID recovery paths.

Verify permission granted/denied/permanently denied, enable accepted/cancelled,
service turning on/off while visible, Android 11 scan prerequisites, zero results,
unsupported adapters, target changes during an OS prompt, missing settings handler,
rotation/process recreation, no internet on adapter Wi-Fi, Gemini failure/recovery,
single microphone use, camera expiry boundary, USB detach, storage failure during
recording/finalization, partial captures and unknown upload outcomes. Explicitly
assert no side effects after passive return, denied consent, stale cards or provider
fallback. Hardware validation is required separately from simulator/browser checks.

## Preview verification

Browser checks cover 43 illustrative states at 320, 390 and 1440 pixels (129
state/width combinations), with no horizontal page/content overflow, app action
targets below 48 pixels or JavaScript errors. Integration checks cover permission
denial/settings return, enable cancellation/acceptance, scan cancellation/retry,
explicit adapter selection/pairing, ECU discovery, AI recovery, microphone-test
stop/timeout, typed-draft persistence, camera selection persistence, deletion
consent and upload-status reconciliation. A separate check confirms uncertain
pairing offers status reconciliation before another pairing attempt.

Desktop and phone snapshots cover the nine categories, system consent, uncertain
pairing, semantic dark theme and doubled browser app text. This is browser design
evidence; it does not establish native TalkBack, Android font scaling, actual OS
prompts, hardware compatibility or physical vehicle behavior.

Independent review requested three state corrections: speaker playback must not
pass microphone input, video must retain the shared selected camera, and storage
cleanup must retain coherent capacity. The preview now tracks playback separately,
carries a selected Front camera through video readiness/consent/recording, and
rechecks 86 + 184 = 270 MiB after deletion while retaining the 650 MiB block.
Regression checks cover those three cases explicitly. Review captures and browser
results are retained under `.impeccable/review/readiness/` as working evidence.
The independent verdict pass scored all three fixes resolved, with disposition
`ship` at the three-finding scope. The reviewer inspected corrected source and
five focused captures; it did not independently rerun the browser checks.

The existing DESIGN.md and native tokens are preserved. The review uses their
cobalt/light/dark colors, system type, quiet rows, 16px card geometry and 48px
action targets as preview equivalents, not replacement Android token values.
The older Russian-first prose remains pre-existing drift and is superseded for
this flow by PRODUCT.md and the binding English setup contract.

The server remains running on port 19081 at the owner's request; stop the specific
preview server process when finished.


## Native delivery

The Android implementation observes Bluetooth hardware, power, permissions,
Android 11 Location prerequisites and the selected bond through TaskReadiness.
The same observation feeds contextual conversation recovery and AI OBD status.
Android enable/permission return only refreshes observations. Scanning, adapter
selection, pairing, ECU discovery, reading and sending remain separate actions.
The child OBD guide retains the existing Classic/BLE/TCP/FTDI support boundaries;
manual connection controls remain in Advanced. Paired inventory is distinguished
from actual scan discoveries. An uncertain pairing requires a status check.

Recovery requests persist under the backend account with dialog, originating
message, target, timestamp and identity. Successful camera selection or an explicit alternative records a
compact receipt; ordinary Back and permission cancellation retain the card; it does not claim the hardware became available or replay a
blocked action. The dialog renders its own records. Up to 50 recent recovery
records are retained; saved questions, media and OBD evidence keep their existing
independent durable stores.

Voice check separates local microphone input from speech playback, uses the
service's shared input when running, and otherwise acquires the same exclusive
microphone lease for at most five seconds. Back/background cancels the test.
Type instead preserves the per-dialog draft. A stopped app starts a data-sync
foreground service for typed requests, with no microphone acquisition. Enabling
voice remains explicit. Gemini remains preferred with existing Vosk fallback;
local recognition does not provide offline AI answers.

Camera recovery selects the existing shared active camera without capturing or
changing its 120-second last-use semantics. Recording checks conservative peak
space before starting and monitors remaining headroom while receiving audio.
Storage review supports explicitly confirmed local deletion while voice is off;
return never starts recording. Adequate space exposes a separate Start recording.

Connection checks distinguish Android's observed network from adapter
communication and a bounded explicit AI-service check. Configuration availability
is labeled as configuration, not proof that a paid provider request will succeed.
Interrupted questions check their existing turn before retry. Capture uploads
persist intent before sending and use an owner-scoped backend operation ID.
A status check returns complete, unknown or not_found without resending data.
Only confirmed not_found exposes explicit retry, reusing the same operation ID
so a delayed original request cannot retain a second capture. An uncertain retry
returns to status checks. Raw evidence remains local.

The existing live-monitor reconnect segments, last-observation ages, stop controls,
partial finite-read evidence and reports remain in their established workflows.
This change adds contextual recovery rather than replacing those data paths.
The guide groups connection setup and vehicle reads into separate views; each
view scrolls on compact screens. Expanded child content is capped at 640dp.

Native validation uses an isolated API 36 emulator, pure readiness tests, Android
build/lint and backend integration tests. Physical dongles, USB reconnect behavior,
vehicle readings, OEM-specific permission screens and real low-disk finalization
require hardware verification; simulated preview states are not evidence of those
behaviors. The PR records the exact completed checks and native finish verdict.

Native finishing review checked the existing Material color roles, system type,
outlined surfaces and readable tablet measure against DESIGN.md; those governing
files remain unchanged. A fresh-context general reviewer substituted for the
unavailable dedicated Impeccable reviewer role. The full review accepted the
corrected typed alternative, dialog-linked persistence, explicit recording action,
secondary media review and operation-ID reconciliation. It requested a large-font
window-bounds correction. Compose 1.7's nondefault-width dialog measurement used
display dimensions instead of the actual visible window. Retaining native
measurement and explicitly sizing the attached window corrected it. The verdict
pass scored that single P2 finding resolved, with disposition `ship`; its scope
is the inset fix, rather than a second whole-app review. Corrected full-resolution
200% camera and storage captures show the complete timer explanation and the
return action above system navigation. Physical behavior and TalkBack remain
outside the review evidence.
