# Lightweight OBD setup draft

`design/dongle-light/` is the approved browser reference for the lightweight
native Android OBD guide. In that browser reference, all devices, Android prompts,
discovery, pairing, service checks and assistant replies are simulated. Nothing
is sent to AI or vehicle hardware by the browser. Root `DESIGN.md` remains the
native system authority.

## Preview

The review server serves only the public `design/` directory:

```sh
python3 -m http.server 19081 --bind 0.0.0.0 --directory design
```

Open `http://192.168.0.100:19081/dongle-light/` on the same LAN. The workstation
also has `192.168.0.101`. Addresses can change when the network changes.

Preview controls follow the app on a phone and sit beside it on a desktop.
They offer screen navigation, empty discovery, uncertain pairing, unavailable AI,
dark theme, double text and restart. Browser storage retains the current draft.
Restart clears it. The previous prototype remains at `/dongle/`.

Direct review examples:

- `?screen=type`: connection choice.
- `?screen=pair&type=ble`: selected OBDLink CX before connecting.
- `?screen=endpoint&type=wifi`: documented address and port entry.
- `?screen=serial&type=usb`: explicit serial-speed confirmation.
- `?screen=review&theme=dark`: review with illustrative settings in dark theme.
- `?screen=type&text=large`: enlarged-text layout.
- `?screen=access&prompt=1`: open the simulated permission prompt.

These links load synthetic review fixtures. They are never evidence of actual
phone access, pairing, attached hardware or vehicle communication.

## What changes

The incumbent guide stacks instructional paragraphs, status notices, technical
disclosures, help controls and actions. The draft gives each page a short task,
one primary footer action and one Help entry in the app bar. Back remains in the
app bar; extra explanations expand in place.

| Existing information or action | Lightweight placement |
| --- | --- |
| Connection profiles | Four flat selection rows; Bluetooth first |
| Physical preparation | One diagram and contextual instructions |
| Permission explanation | Access page; Android prompt remains explicit |
| Missing access | Same page with a recovery action and retained choices |
| Discovery and selection | Explicit scan, then exact device identity |
| Unsupported profiles and pairing instructions | Contextual disclosures and local Help |
| Known Bluetooth address | Disclosure within adapter selection |
| Pairing / CX service check | Selected identity and one explicit action |
| Uncertain pairing outcome | Status reconciliation before continuing |
| Wi-Fi network and TCP address | Separate network selection and address steps |
| USB rate | Explicit confirmation of the documented rate |
| Save | Review, then Save connection settings |
| AI help and its sharing explanation | Help sheet, opened only on request |
| Vehicle connection test | Separate handoff after saving |

Bluetooth Classic SPP, OBDLink CX BLE, Wi-Fi TCP and supported FTDI USB remain
visible. Address entry starts blank; port 35000 and USB speed 115200 reflect
existing defaults and require review against the adapter manual. The guide
does not guess a PIN or imply that pairing establishes vehicle communication.
Vehicle registration, ECU acquisition and sending evidence remain separate tasks.

## Implementation handoff

Keep the existing native controller, live OS observations and bounded AI guide
operations. Adapt presentation without replacing the permission, exact-device,
unknown-outcome, confirmation and no-replay guards. Historical paired devices
and scan results must retain their source labels when rendered from the native
inventory; the browser uses one illustrative scan identity. Native USB selection
must retain exact attachment identities and supported-profile filtering.

Use native Material 3 roles and dp/sp dimensions rather than browser pixels.
Help must retain local instructions when Gemini is unavailable. A real AI reply
may propose a bounded action; any device operation or Save still needs visible
local confirmation. This draft uses scripted explanations and does not implement
the native AI tool path. Preserve the onboarding provider, consent and camera
contract in `onboarding.md`.

## Verification

Browser interaction checks pass for all four connection paths, permission denial
and recovery, uncertain pairing with reload, explicit save and restored progress,
the separate vehicle handoff, empty discovery, manual-address entry availability,
scripted help, unavailable-AI local help and keyboard radio navigation.
Horizontal-overflow and action-reachability checks pass at 320, 390, 768 and 1440
pixels with normal and doubled app text and dark theme.

The Impeccable first-viewport check passes at 390×844 and 1440×900. Rendered
captures also cover CX connection, Wi-Fi address, USB speed, dark review and
320px doubled text. Captures and the independent finish review live under
`.impeccable/review/obd-light/`. Detector warnings concern the explicitly inherited
Roboto font; radius advisories compare browser pixels with native dp metadata.
No generated raster assets ship.

The independent finish review requested one prompt-hierarchy correction. The
updated prompt was captured and the reviewer scored that fix resolved with
`disposition: ship`. This verdict covers the scored fix and retains the earlier
seven-capture assessment; it is not native or physical-hardware approval.

These checks validate the browser reference only.

## Native Android implementation

The native guide applies the approved composition using Material 3 colors,
dp/sp dimensions, scalable text and live OS observations. New, unconfigured
drafts start with Bluetooth selected; existing saved transports and settings
are retained. Selecting a connection or listed adapter changes the draft;
Continue advances without starting discovery, pairing or vehicle communication.
The bounded AI choose/select operations retain their existing page-navigation
behavior, without opening Help as a side effect.

Each page has one primary action. Serial speed uses one menu instead of a long
radio list, with the existing supported rates of 115200, 38400 and 9600 baud.
Wi-Fi opens Android settings first, then offers explicit network
acknowledgement; an on-demand path also supports an already selected network.
Review offers recovery when access is incomplete, followed by explicit Save.
The saved-settings page offers vehicle testing separately, and keeps connection
editing and historical readings available through Connection details.

Help is a native sheet over the current step. Local topics and optional AI
questions share that step's controller; opening Help does not navigate, scan or
send a question. The AI client stays mounted through page changes. Closing Help
cancels a pending question while retaining accepted progress. Proposals must be
reviewed on the setup page before confirmation. Successful action receipts live
inside Help; actionable errors stay visible on the relevant step.

The native connection controller retains Android permission/PIN consent, exact
USB attachments, source-labeled paired/scan inventories, unknown-outcome checks,
stale-token rejection and durable action reservations. Saving stays separate
from vehicle testing, diagnostic reads and uploads. Voice and camera behavior,
provider preferences and backend configuration are unchanged.

## Native verification and review

Debug, release and instrumentation APK builds, all 228 Android JVM tests,
debug/release lint, the pinned OBD SDK check and 11 release-tool tests pass.
The combined build also passes after incorporating main's dialog-composer fix.
Eight Android 36 phone emulator cases cover permission denial, all four profiles,
Back/recreation, exact-target recovery, explicit vehicle testing/read/upload
separation, bounded AI commands, stale/duplicate rejection, confirmation,
foreground ownership and lost WebSocket replies. The all-four-profile case also
passes with dark theme at 130% text and tablet dimensions. The first tablet run
missed a Help tap after changing display dimensions; its unchanged rerun passes.

The independent Impeccable finish review opened 14 native captures: phone entry,
physical preparation, local Help, review, denied access, uncertain pairing and
empty USB; dark and tablet entry/Help/review; and a 320dp-wide entry at 200% text.
It returned `disposition: ship` with no material fixes, scoped to that captured
native surface and its sampled source. A fresh default reviewer substituted for
the unavailable specialized finish-review role. Report and capture evidence are
under `.impeccable/review/obd-light-native/`; execution logs are retained in
`artifacts/obd-light-isolated-*.log`.

Comparison with root `DESIGN.md` and `.impeccable/design.json` confirms the
existing cobalt/slate roles, Android system type, native controls, 24dp insets,
48dp minimum targets, 640dp content bound and enlarged-text scrolling footer.
The incumbent design authorities are preserved. Native Compose has no applicable
HTML/CSS detector. No raster assets ship. This review does not certify physical
adapters, live Gemini, motion or TalkBack.
