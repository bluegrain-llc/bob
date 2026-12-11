# Lightweight OBD setup rollout

This records the earlier native guide. Follow the current [Adapter flow](adapter-redesign.md) for direct settings and vehicle testing.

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
inventory. Native USB selection
must retain exact attachment identities and supported-profile filtering.

Use native Material 3 roles and dp/sp dimensions.
Help must retain local instructions when Gemini is unavailable. A real AI reply
may propose a bounded action; any device operation or Save still needs visible
local confirmation. Preserve the onboarding provider, consent and camera
contract in `onboarding.md`.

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

Comparison with root `DESIGN.md` confirms the
existing cobalt/slate roles, Android system type, native controls, 24dp insets,
48dp minimum targets, 640dp content bound and enlarged-text scrolling footer.
The incumbent design authorities are preserved. Native Compose has no applicable
HTML/CSS detector. No raster assets ship. This review does not certify physical
adapters, live Gemini, motion or TalkBack.
