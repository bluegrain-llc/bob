# Dedicated OBD dongle setup

## Paired-dongle read shortcut — 2026-12-09

An already paired Classic adapter now offers **Read adapter-name** on the OBD
overview. The action uses the existing finite telemetry acquisition and shows
its latest readings first in the conversation. A car profile and a separate
setup receipt are not required for this shortcut. Connection settings still
open the full guide. Opening the page only observes Android inventory; reading
requires the button or an explicit assistant read request.

For an identified Classic/dual-mode dongle mistakenly saved under the compiled
OBDLink CX BLE profile, an explicit read can use Classic on that same saved
address. Actual CX names and BLE-only/unknown devices are excluded from that
correction. A different saved device or TCP/USB endpoint is never replaced by
an inventory candidate; multiple unsaved candidates still require selection.
Android permissions and unresolved pairing requests retain their existing guards.

Physical Redmi/VEEPEAK verification found two independent initialization needs:
restore-defaults (`ATD`) failed vehicle discovery, and a reset alone with
back-to-back commands also failed. A complete reset (`ATZ`) plus a 100 ms gap
before Classic writes succeeds with ISO 9141-2 protocol 3. Repeated hardware
checks also exposed intermittent automatic-search failure. Only after a complete
`UNABLE TO CONNECT` support reply, startup checks standard protocols within the
connector's supported range. It requires both a valid ECU support bitmap and
the adapter's matching protocol report. This search has a 90-second startup
deadline and at most 32 retained setup exchanges; timeouts do not trigger it,
and fault/measurement acquisition is never repeated by this recovery.
The backend validator accepts bounded protocol-selection traces and the new
reset command as well as older `ATD` captures. This backend source change does
not imply a server deployment. The shortcut does not clear fault codes or start
voice/camera.

The real shortcut completed a read with decoded RPM, coolant and load, plus
stored/pending fault replies. Unsupported voltage remained labeled unavailable.
Native captures cover the phone, dark mode at 130% text, and tablet portrait and
landscape viewport overrides on the same phone; they are not separate tablet
hardware or TalkBack certification. The native Material 3 tokens and setup guide
remain the visual authority. All 232 JVM tests, release/test builds, debug lint
and nine focused backend capture tests pass. Local diagnostic evidence stays in
`/tmp/garageaid-dongle-investigation/` and is not committed.

Status: **implemented in native Android**, 2026-12-08, including the active AI
guide extension and its reviewed pairing/foreground-ownership corrections. The
owner approved the Bluetooth-first browser design, requested native delivery, then required AI to
open the configuration guide and accompany the user page by page. `design/dongle/`
remains a simulated reference; its dialogs, adapters and ECU replies are not
native or physical-hardware evidence. This flow preserves [the binding setup
rules](onboarding.md). The initial guide delivery did not include physical dongle testing.

The dedicated guide replaces the former combined connection-and-diagnostics
form with a page for each physical or Android action. Settings, Devices and
contextual conversation recovery open the same workspace. Advanced dongle setup
remains optional during initial onboarding. Bluetooth is priority #1; all four
supported connections are directly visible. USB instructions say “USB adapter
for your phone”; host/OTG terminology appears only in technical explanations.

## Native pages and explicit actions

The overview separates saved configuration, unsaved changes and current access.
Back returns through the guide and then to its origin, preserving the conversation
and drafts. Connection details and local setup help are available separately.

| Connection | Page sequence after choosing it |
| --- | --- |
| Bluetooth Classic | Illustrated hardware guide → phone access/enable → explicit scan and selection → Android pairing → review → Save connection settings. |
| Bluetooth LE | Illustrated CX guide → phone access/enable → explicit BLE scan and selection → Connect selected CX service check → review → Save connection settings. |
| Wi-Fi | Illustrated hardware guide → open Android Wi-Fi settings → “I’ve selected the adapter network” acknowledgement → documented IPv4/TCP port → review → Save connection settings. |
| USB cable | Illustrated cable guide → choose an attached supported device → Android USB access → confirm documented serial speed → review → Save connection settings. |

Phone access provides contextual Nearby devices consent, Android settings
recovery after denial, Bluetooth enable and Android 11 Location prerequisites.
Returning from Android refreshes observations only. Scans start from an explicit
Find/Scan action. Previously paired devices are distinct from completed scan
results; neither a name nor a bond proves proximity or compatibility. Connection
details offers validated manual Bluetooth address entry without claiming a
verified identity.

Classic uses Android bonding. CX has no physical Pair button: its separate action
opens and checks the supported GATT service without ELM or vehicle commands,
then closes that temporary connection. Android may request pairing during the
service connection. A bond alone never substitutes for the CX service check.
Wi-Fi acknowledgement records the user's network choice, not a verified network
association or adapter reply. The IPv4 address and port must come from the manual;
35000 is an initial port value, not a detected endpoint.

After Save, **Vehicle & readings** is a separate workspace:

1. Choose a locally saved vehicle or add its name, catalog-style model identifier
   and year (2000–2099). Save vehicle on phone is local and account-scoped.
2. Optional **Sync vehicles and model catalog** explicitly registers local vehicles
   and downloads the server vehicle list/catalog. Opening the guide does not sync.
3. Review the preparation page and press **Test vehicle connection**. This opens a
   fresh connection and requests ECU support; cancel retains received evidence.
4. Review the reported protocol and choose an ECU from actual support replies.
   Restored or invalidated results require a fresh explicit test.
5. Review the bounded read plan, including fault-code status, stored/pending
   codes, identification/calibration, supported freeze-frame data and listed
   parameters. **Read and save on phone** saves replies and incomplete outcomes
   locally; it neither clears fault codes nor uploads.
6. Review the local capture. **Send capture to GarageAid** is a separate action;
   it can register the capture's local vehicle before sending. The local copy stays.

Opening/restoring any page loads local records and observes current device state;
it starts no scan, pairing/permission prompt, CX probe, ECU discovery, read, sync,
upload, microphone or camera. The saved capture page reads local upload status
without an automatic backend request.

## Configuration, access and recovery

Draft fields, page/back stack and saved receipt are persisted under the account
key. Existing saved connection preferences seed an account's missing draft.
Saved connection preferences remain device settings; Save commits the explained
connection fields and the account's draft/receipt together in one preferences
transaction. Editing drafts does not apply them. Diagnostics require both current
access and a receipt matching the current draft; serial-rate confirmation cannot
grant USB permission. Vehicles, captures and upload reconciliation records use
the account's local store. Account changes stop applying stale work.

Saved receipts are configuration records, not proof of current attachment,
permission, bond, CX service or ECU support. USB selection includes Android
attachment identity, not VID/PID alone. Recreation re-enumerates devices and
requires deliberate USB reselection/access checking; detach clears live selection
and invalidates test readiness while retaining saved settings and evidence.
Transport, address, rate, attachment or vehicle changes invalidate live ECU
support. The CX service receipt is live session state and is not restored.

An unresolved Android request retains its exact pending target before the effect
starts. **Check pairing status** observes the original Bluetooth address even if
the user has since selected another dongle; no second pair/CX request occurs until
that outcome is reconciled. The voice Classic pairing path shares the pending
request guard. Voice CX pairing redirects to **Connect selected CX** in the guide.
USB uncertainty likewise requires **Check USB access** for the original attachment
before another prompt. Changing pages, Back, cancellation, Android return,
recreation and provider fallback never replay an accepted or uncertain action.
Cancel stops waiting; Android's remaining prompt may still need dismissal.

| Observation | Recovery |
| --- | --- |
| Missing/unsupported USB device or identical bridges | Inspect the stated profile reason; check cable/phone support, explicitly refresh and select the intended attachment. Unplug for identification only when no read is active. |
| USB denied, detached or uncertain | Reconnect/reselect if needed; reconcile any old prompt, check current access, then explicitly request access for this attachment. |
| Unknown USB rate | Consult the adapter documentation; never cycle rates automatically. |
| Bluetooth denied/off or Android 11 Location off | Use the contextual Android setting; return preserves choices and observes readiness without scanning. |
| Empty/failed scan | Check power, model-specific pairing mode and profile, then explicitly scan again. Earlier results are historical. |
| Pairing uncertain or pending for another target | Check the original target's Android bond state before a new request. |
| Unsupported/unchecked CX service | Check the selected CX/profile and explicitly reconnect its service; no vehicle compatibility claim. |
| Dongle Wi-Fi lacks internet | Continue local setup or deliberately review networks; no automatic network/mobile-data change. |
| No complete ECU reply, busy interface or interrupted read | Check power, documented profile/rate and other OBD apps; retain partial evidence and explicitly retry when ready. A timeout does not establish vehicle incompatibility. |

Uploads reserve a durable request ID before sending. An unknown upload offers
**Check upload status**, which GETs that existing ID and does not POST the capture
again. A confirmed receipt completes the local record; only an explicit retry
after a `not_found` result can resend using the original request ID. A failed
explanation or provider fallback cannot replay capture acquisition or upload.

Local illustrated instructions and touch controls remain usable without AI.
Configuration questions send the question and adapter settings to AI and can
control the foreground guide as described below. First-run setup and the
separate vehicle-help context remain read-only. AI cannot grant consent, choose
an unidentified adapter, invent a PIN or save settings without local confirmation.
Gemini preference, automatic Vosk fallback, baked-in server access,
backend-only AI keys and the shared-camera/120-second use-based memory contract
remain governed by [onboarding.md](onboarding.md).

## Active AI guide extension

Exact local commands `obd`, `obd setup`, `connect obd dongle`, `connect my dongle`,
`connect to dongle`, `connect to the dongle` and `connect dongle` open configuration
and expand its assistant. They follow the existing awake-command rules and accept
the selected helper-name prefix. The model's `obd.setup` opens the same guide;
when the app is not foreground, it asks the person to open it. A connection request
from **Vehicle & readings** returns to configuration. Opening starts no scan,
pairing, permission prompt, read or upload.

The main assistant and the in-guide question field share the actual foreground
controller. Its context includes the current page and explanation, allowed
operations, requestable controls, draft, readiness, inventory identities and a
state token. Bluetooth identities distinguish `android_paired_inventory` from
`historical_scan_result`; neither verifies proximity. USB selection uses the exact
supported attachment identity. Guide-only questions do not enumerate cameras and
have no capture, vehicle-read, upload or other configuration authority.

`obd.guide` allows status plus at most one non-status operation per user question.
Navigation, connection choice, exact listed-device selection, documented endpoint,
manual address and baud edits affect the draft. `edit_settings` opens the relevant
connection, endpoint, address, baud or access page. Next on Review routes unfinished
access to its required page instead of bypassing it. AI follows the person's
stated choice and waits after each operation.

Device and OS controls are proposals: access/enable, scan, pairing/CX service
check, USB access, status reconciliation, opening Android Wi-Fi settings, network
acknowledgement, baud confirmation and Save require the visible **Confirm** action.
The proposal explains its effect and offers **Dismiss suggestion**; it replaces
the normal footer action until confirmed or dismissed. Android permission and
PIN responses remain the person's responsibility. Network acknowledgement is the
person's statement, not verified association. Saving applies the displayed
configuration and grants no read or upload authority.

Only a resumed foreground configuration guide accepts commands for its account.
Closed/backgrounded guides and account changes reject delayed commands. Tokens
bind the page, draft/identity and observed live state; changed context requires
fresh status. Pausing, detaching or replacing the foreground guide invalidates
its revision and removes any pending proposal without changing the persisted
draft/page. Resuming the same Activity therefore cannot revive an earlier token
or confirmation. Accepted action IDs are durably reserved before draft changes,
and a confirmation proposal is consumed before its effect. Recreation discards that
pending UI proposal while retaining draft/page and unresolved hardware intents.
The in-guide question and reply are session UI state; the complete AI transcript
is not promised across process death. Reply loss, cancellation and provider
failure never retry an accepted step; local instructions and controls remain.

While a foreground draft guide is active, the native legacy pairing path rejects
requests before reserving an intent or starting hardware work. It directs the
person to review and confirm the guide's current selection, preventing a saved
adapter from being paired while a different draft adapter is displayed. The
backend also hides legacy `obd.pair` and rejects it at runtime with
`guide_pairing_required` when guide context is present. Outside the foreground
guide, legacy Classic pairing retains its saved-target and unresolved-request
guards; CX still redirects to its in-guide service check.

These pairing and foreground-ownership corrections address the first extension
finish review. Final native regressions pass, and the fresh bounded review returns
`disposition: ship` for those two corrections, retaining the earlier 16-frame
visual approval. The earlier native ship verdict predates this extension.

This extension needs the matching backend `obd.guide` schema, capability filtering,
turn limits and authenticated action plumbing. Installing the APK against an older
server does not enable those tools. No backend deployment was performed here.

## Supported profiles and defaults

The owner's subsequent installed-scanner investigation adds a shared driver
factory, versioned data profiles and an assistant basic-read shortcut. An
explicit read can use one recognized, already-paired Classic candidate when no
endpoint is saved; ambiguity and Android access still require local setup.
Standard live readings and emissions fault replies need no vehicle registration.
The illustrated configuration/registered-capture workspace remains the path for
manual selection and labeled captures. Remote profile activation and broader
BLE/USB engine support remain delivery work. See
[the investigation and validation record](../obd-driver-investigation.md) for
the inspected apps, implementation, source boundaries and physical-test limits.

- ELM-compatible Bluetooth Classic SPP; a name or bond alone establishes no support.
- OBDLink CX BLE FFF0 service, FFF1 notifications and FFF2 writes. Other BLE layouts
  and J1850 remain unsupported.
- ELM Wi-Fi TCP with a documented IPv4 endpoint and port.
- USB FTDI 0403:6001 or 0403:6015 with one vendor serial interface and matching
  64-byte bulk endpoints. USB cameras, composite layouts and other serial chips
  remain unsupported; VID/PID alone is insufficient.
- USB uses 8N1, no flow control and the existing 115200/38400/9600 choices.
  115200 is the initial app value, explicitly labeled as not detected from
  hardware. The user confirms the documented rate; no probing or default change.

## What physically happens

There are three independent milestones: the phone sees a device, GarageAid has
access to that selected device, and a vehicle ECU replies. None implies the next.
The mechanic needs the adapter instructions, a parked vehicle and, for USB,
a host-capable phone and suitable data cable/host adapter.

| Connection | What the mechanic physically does | What happens on the phone |
| --- | --- | --- |
| USB serial OBD | Locate the OBD port, connect the diagnostic adapter, prepare vehicle power/ignition as its manual requires, then connect its USB lead through a data-capable host/OTG adapter to the phone. | Choose the exact attached device, allow Android USB access and confirm its documented UART speed. No Bluetooth pairing. |
| Bluetooth Classic SPP | Power the adapter. If that model requires pairing mode, enter it using its own instructions; keep the phone nearby. | Allow required access, enable Bluetooth, explicitly scan/select, request pairing and respond to Android. Use the model’s PIN/confirmation instructions. |
| OBDLink CX BLE | Plug in and power the CX; keep the phone nearby. There is no physical Pair button. | Scan/select inside the app, connect GATT and discover the CX service. Subscription/write may prompt Android pairing. A prior system bond is not a universal prerequisite. |
| Wi-Fi TCP | Power the adapter and find its network credentials and TCP settings in its manual. | Join its network in Android, return, enter IPv4/port, then separately test communication. Association alone is not an adapter reply. |

Android USB host hardware support varies by phone; the platform’s USB host API
requires user permission before device communication. A USB permission is tied to
the connection and must be checked again after detach. The guide therefore uses
“Allow USB access,” never “Pair USB.” See [Android USB host overview](https://developer.android.com/develop/connectivity/usb/host)
and [host versus accessory mode](https://developer.android.com/develop/connectivity/usb).

OBDLink documents an OTG cable for SX/EX Android connections. This establishes the
physical cable pattern, **not** that every SX/EX revision matches GarageAid’s USB
driver. [OBDLink Android USB note](https://support.obdlink.com/support/solutions/articles/43000733076-troubleshoot-obdlink-issues-after-using-other-obd-apps).

For Classic, LX is an example of a device with a physical Pair button. That step
must never be generalized to all dongles. For CX, manufacturer instructions
separate BLE scan/connect/service discovery from pairing triggered by the
characteristics. [OBDLink connection instructions](https://support.obdlink.com/support/solutions/articles/43000715570),
[CX developer notes](https://support.obdlink.com/support/solutions/articles/43000746707-obdlink-cx-adapter-notes).

Manufacturer quick-start revisions differ on ignition preparation: the SX guide
shows key on/engine off, while the current CX guide says to start the engine.
The generic guide must defer to the specific vehicle and adapter manual; never
instruct every owner to start an engine or use a universal push-button sequence.
LED colors and PINs are similarly model-specific. [SX quick start](https://www.obdlink.com/wp-content/uploads/2020/02/qsg_sx_20200220.pdf),
[CX quick start](https://www.obdlink.com/download/pdf-cx-qsg/).

Do not ask for USB debugging, Android Developer options, a Windows driver, an AI
key or server credentials. Do not label a charge-only/power USB port as a serial
OBD transport. These are design consequences of the app’s Android host driver
and supported profiles, not additional platform setup requirements.

## Native visual system and accessibility

The implementation extends [DESIGN.md](../../DESIGN.md) and the existing
`.impeccable/design.json` rather than replacing either authority. It uses native
Material 3 buttons, outlined fields/cards, radio selection, app bars and progress
components, with the existing system sans type and inherited sp-based roles.
Semantic `MaterialTheme.colorScheme` roles retain cobalt focus, pale selected
surfaces and slate text in light and dark themes; no browser hex values become
new Android tokens. Quiet rows and restrained tonal containers preserve the
incumbent hierarchy. New control artwork is native vector/Canvas geometry with
text equivalents; no generated raster assets are introduced.

Pages use 24dp horizontal padding and 48dp minimum action targets. The existing
`RecoveryPage` handles system-bar and IME insets and bounds content to 640dp
inside the available window. At font scale ≥1.4 the footer joins the
scrolling content, and diagram labels become one wrapping left-to-right legend.
At normal scale the footer has its own inset-aware area. Errors include recovery
text, device rows show distinguishing identity, and selection is not color-only.
These source accommodations and emulator checks are not TalkBack certification.

Comparison found pre-existing Russian-first language in root DESIGN.md and its
sidecar, superseded for this flow by the English-first product/setup rules. Their
general source-verification limitations also predate this surface. Both files
are preserved. The browser's light divider differs from the native outline token;
that preview value remains browser-only and does not alter the native palette.

## Native verification and limits

With JDK 17, `assembleDebug`, `assembleDebugAndroidTest`, `testDebugUnitTest` and
`lintDebug` pass. The current 134 JVM tests pass. Lint reports zero errors and 93
warnings, with none in the new dongle files; the MainActivity warning is on an
unchanged `stopService` line. The normal configured debug
build uses baked-in server access; its APK is `artifacts/garageaid-debug.apk`.
Credentials and their values are not part of this design record.

Android 36 emulator instrumentation in `ObdSetupDeviceTest` exercises all four
Bluetooth-first entries and physical pages, Back/recreation, unsaved drafts,
real Android Nearby-device denial/recovery, unresolved Bluetooth/USB requests
without replay and USB rate confirmation without current access. A native socket
fixture exercises an explicit connection test and read against a local ELM test
endpoint, verifies no automatic backend request, and checks that unknown upload
reconciliation only GETs the original request ID. This is real native application
execution against test fixtures, not a physical vehicle/dongle compatibility test.
`ObdSetupStateTest` covers persisted draft/readiness contracts.

Three normal-phone cases, two dark-theme/font-1.3 cases, two tablet cases and
one narrow-screen/font-2 case pass. Three additional integration/recovery cases
also pass, for eleven executed emulator cases. These include the voice pairing
guard/CX handoff and existing recovery navigation/upload-receipt checks.
Captures and reports are under `.impeccable/review/dongle/native/`, in `phone`,
`dark-130`, `tablet` and `narrow-200`. The narrow 320dp/font-2 reachability rerun
after the wrapping-legend fix passes across all four connection guides, draft
restoration and uncertain-request recovery.

The earlier independent native finish review returned `disposition: ship` for the
inspected implementation and 17 required device captures plus the approved entry
reference. Its 200% assessment covers readable visible content; the separate native
instrumentation result also confirms narrow-screen interactive reachability. Physical dongle, workshop conditions and
TalkBack certification remain outside that scoped verdict.

### AI guide extension evidence

The subsequent extension passes 119 Rust unit tests (13 ignored), three new guide
pipeline tests, six existing OBD pipeline tests and the first-run read-only
regression. Eight AI emulator executions pass: two cases in each of four screen
configurations. They cover all four profiles, exact page/draft changes, stale and
duplicate action IDs, network and Save confirmation, recreation, unavailable
control while hidden, and a connection request from readings. Real `BackendClient`
WebSocket transport runs against a fake AI server; an accepted page change survives
a lost reply without repeating it. This establishes transport/action behavior,
not real Gemini reasoning or physical dongle operation.

The final native source also passes the all-four-connections UI regression and
four focused cases: legacy pending-target/CX handoff, explicit TCP vehicle
test/read/local capture and existing upload-ID GET reconciliation, actual
WebSocket guide delivery/lost-reply behavior, and foreground ownership. This
brings the extension record to 13 successful emulator executions. The ownership
case uses distinct saved/displayed Bluetooth addresses and proves legacy pairing
is rejected before an intent is reserved. It backgrounds and resumes the same
Activity, then checks that the old token fails, the proposal is gone and the
persisted draft/page are unchanged.

An initial ownership-test run attempted a Bluetooth address edit from a TCP draft;
explicitly selecting Classic corrected that fixture precondition. An earlier
vehicle run timed out while a screenshot held the fake adapter's reply; removing
the screenshot from the held-I/O interval made the final case pass. Product
timeouts and test assertions were unchanged. The final app/instrumentation build,
134 JVM tests and lint checks pass with the counts recorded above.

The 16 required PNG frames are under
`.impeccable/review/dongle/ai-guide/{phone,dark-130,tablet,narrow-200}/`, each with
`confirm-network`, `confirm-save`, `ai-reply` and `ai-unavailable` states and XML
captures. Phone is 1080×2400 at 420dpi/font 1; dark uses font 1.3; tablet is
1600×2560 at 240dpi; narrow is 840×1800 at 420dpi/font 2 (320dp wide).
The frames retain the incumbent native color, type, field, app-bar and tonal-note
system. At font scale ≥1.4 the confirmation footer scrolls with content, with no
overlapping pinned control. Narrow titles may ellipsize; their page content and
controls remain reachable. The first narrow test helper stopped scrolling too
early; a rerun using bounded real touch scrolling passes. Compose has no applicable
browser detector, and this extension introduces no raster assets.

The first extension finish verdict was **fix**. After the two corrections, the
fresh review returns **ship**: both identified source issues are resolved against
the inspected code and passing focused regression logs. The reviewer inspected
the logs rather than rerunning the tests. This final pass covers the pairing and
foreground-ownership fixes plus the retained approval of the 16 native frames;
no layout or paint changed, so no visual recapture was required. It is not
whole-app, physical-hardware or deployment approval. The report is
`.impeccable/review/dongle/ai-guide/finish-review.md`.

Physical adapters, workshop conditions, real Gemini and TalkBack certification
remain unverified. The narrow network-confirmation PNG/XML scroll-position
mismatch reflects capture timing; the PNG and passing touch test show the
reachable Confirm control.

## Saved snapshot failure recovery

An owner-phone check of main `b81a189` used a Bluetooth Classic VEEPEAK with a
2002 Mitsubishi Montero Limited. ECU discovery returned protocol 3 and address
486B00. A following snapshot retained successful adapter setup replies, then
`0100` returned `SEARCHING... / UNABLE TO CONNECT` and `ATDPN` returned `A0`.
The former UI reduced this to an unidentified-protocol error and displayed the
previously selected protocol beside it. This evidence does not establish the
cause of the vehicle connection failure or general adapter compatibility.

The saved-capture screen derives its explanation and local recovery from retained
setup evidence, including after reopening or recreation. It distinguishes the
previously selected ECU/protocol from protocol confirmation during that attempt.
A summary replaces the initial list of unattempted parameters; explicit capture
details retain every setup reply, reader error and parameter outcome.

**Retry snapshot** is explicit. A private, account-scoped sidecar binds the exact
capture to the saved adapter endpoint and USB attachment identity when applicable.
The vehicle and selected ECU must still match, current adapter access/settings
must be valid, and the reader rechecks protocol and a complete support reply from
that ECU before continuing. A changed protocol, missing ECU, changed target or
older capture without a retry binding requires a new explicit vehicle test.
The retained selection is historical context, never restored live ECU support.
Opening, restoring and requesting help do not start reads or uploads. Prior raw
captures and upload identities are preserved; the upload schema is unchanged.

Local help shows the actual failure and recovery without AI. An explicitly sent
AI question includes bounded diagnostic facts about the saved attempt, including
its adapter response status and prior selection. This summary excludes raw vehicle
replies, raw setup text and VIN. The prompt remains read-only; AI cannot retry,
change configuration or upload a capture from this help page.

Recovery verification: debug/instrumentation APK builds, 139 JVM tests and lint
passed (0 errors, 93 existing warnings). A native TCP fixture reproduced the
failure after successful discovery, verified raw details and contextual local
help, restored the saved error without effects, completed a manual retry with
the same ECU, retained the original failed capture and checked the original
upload request ID. Separate recovery executions passed at 320dp width with dark
200% text and in tablet landscape, including local help and rejection of a
changed adapter target. Rendered captures are retained under
`artifacts/obd-snapshot-recovery/`. The changed UI was not installed or retested
against the physical vehicle; the vehicle communication failure remains unresolved.

## Browser reference and historical review

The browser proposal addressed an earlier combined `ObdSettings.kt`: driver
details, access, rate, vehicle registration and diagnostics shared one scrolling
form. Its approved response was the separate guide above. Statements in the
proposal about a future native change are now superseded by this implementation;
physical research remains bounded by the cited profiles and manuals.

Serve only its public prototype files:

```sh
python3 -m http.server 19082 --bind 0.0.0.0 --directory design/dongle
```

Open `http://localhost:19082/`, or the workstation's reachable LAN address on
another device. Reviewer tabs/page index select every transport and stage;
Recovery states exposes error variants. Dark theme, doubled app text and AI
unavailability are simulated reviewer controls. `?profile=usb&page=prepare`
opens the USB physical guide; `?profile=classic&page=pair&state=unknown` opens
uncertain-pairing recovery. All identities, vehicles, Android dialogs, scan results
and ECU replies are synthetic. Local storage holds preview choices only. There
is no real device API, backend call, microphone, camera, recording or upload.

The browser pass covered four transport paths, manual-address/endpoint validation,
USB denial/grant/rate/save/detach, unknown pairing reconciliation, local vehicles,
explicit discovery, persistence and AI fallback. Its 123 route/width layouts at
320, 390 and 1440px recorded no JavaScript errors, horizontal overflow or targets
below 48px. Revised Bluetooth-first entry checks verified each visible connection
opens its branch at all three widths. Seven configured-state recovery scenarios
checked retained blockers and saved configuration independent of live readiness,
including Back → Review → USB access before another prompt. These recorded checks
and the independent `disposition: ship` concern the browser proposal only.

Browser working captures/reports remain under `.impeccable/review/dongle/`,
including `browser-results.json`, outside the public preview directory. The
review accepted native-target system typography, indeterminate progress and
preview radii as contextual detector differences. None of those checks establishes
native permissions, accessibility or physical hardware support.
