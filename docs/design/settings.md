# Settings as ordinary app pages

Status: implemented in native Android, with an interactive browser design draft
in `design/workbench/`. The browser preview extends the existing workbench
prototype and simulates device behavior; native rollout details follow below.
The owner requested all settings as a regular part of the UI and confirmed
GarageAid’s existing Android style.

## Browser draft navigation and visual treatment

Settings opens from the normal GarageAid app bar. The app bar, Talk control,
main navigation, semantic cobalt/slate palette, system typography and 48-pixel
minimum controls match the surrounding browser draft. Preferences use grouped
rows, clear current-value summaries and normal detail pages. There are no
settings dialogs or assistant panels. Wide layouts add an in-app category list;
compact layouts open one detail page at a time.

Search filters setting names, current values and related terms. An empty result
offers Clear search. Save accepts edits and updates the row summaries. Cancel
discards that page’s edits. Unsaved form drafts survive navigation within the
open tab and AI availability changes; accepted choices persist in browser storage.
Appearance and text-size controls are proposed preferences for this design.

## Screen coverage

| Group | Screen | Controls and related pages |
| --- | --- | --- |
| Your workspace | App view | Personal or Workshop; saved data retained |
| Your workspace | Appearance | Device, light or dark theme; standard or larger text |
| Voice & capture | Voice & helper | Automatic Gemini/Vosk or local-only mode; local playback rate |
| Voice & capture | Helper name | Validated editor, suggestions and wake-phrase preview |
| Voice & capture | Check voice | Microphone recovery, playback explanation and sample local command |
| Voice & capture | Camera | One default for photos and video; unavailable USB source disabled |
| Voice & capture | Recover camera | Access, available sources and source-selection explanation |
| Voice & capture | Recording limits | Duration 5–120 seconds; file size 5–200 MB |
| Devices & access | OBD adapter | Classic SPP, supported OBDLink CX BLE, Wi-Fi TCP and FTDI USB draft controls |
| Devices & access | Permissions | Microphone, camera, nearby devices and notification states; simulated consent |
| Devices & access | Connection status | Separate server, AI, camera and adapter checks |
| Storage & app | Storage & saved work | Example storage, Library link and working-file review |
| Storage & app | Advanced | Entry points for speech recognition and server access |
| Storage & app | Speech recognition | Vosk, Android on-device and backend OpenAI transcription |
| Storage & app | Server access | Built-in server address and local access token editing |
| Storage & app | Help & about | Local recovery and existing setup-guide entry |

The overview plus these sixteen detail pages make seventeen screens. The existing
workbench tasks remain accessible through the app’s normal navigation.

## Product constraints

The binding rules in [onboarding.md](onboarding.md) remain authoritative. This is
post-setup settings UI. Initial setup still uses the existing guide and never
asks for a provider or server credential. Automatic assistance prefers Gemini,
with bundled Vosk local commands when unavailable; Vosk is not offline AI.
Availability changes preserve pending edits and do not replay accepted actions.

Photos and video share one default camera. The draft explains the 120-second
successful-use rule, explicit selection precedence and recording pin. It does
not exercise native timing or real camera inventory. The USB source is shown as
unavailable, not as a connected camera. Permission decisions remain explicit;
this draft simulates them without requesting browser access.

OBD pairing, vehicle testing, reading and sending remain separate actions. A
saved car is optional. Custom server controls are advanced and optional; normal
installations use preconfigured access. The draft validates example connection
input without connecting anywhere or persisting an access token. AI provider
keys remain backend-managed.

## Preview

Run from the repository root:

```sh
python3 -m http.server 19090 --bind 0.0.0.0 --directory design/workbench
```

On the same network, open:

`http://<workstation-LAN-IP>:19090/?view=personal&screen=settings`

Detail links use `screen=settings-voice`, `settings-camera`, `settings-recording`,
`settings-permissions`, `settings-obd`, etc. Use Preview options for all main
categories, availability, plan and appearance. `&theme=dark&large` demonstrates
dark surfaces and enlarged text. Only the public prototype directory is served.
No real microphone, camera, storage, Bluetooth device, vehicle or AI service is
accessed. Browser samples and connection checks are labeled outside the app.

## Verification

JavaScript syntax checks and `git diff --check` pass. Browser interaction checks
cover search and empty results; helper-name validation; accepted preference
persistence; shared camera selection; permission denial; Wi-Fi adapter fields;
server-address and token validation without token persistence; Android English
availability gating; view switching; draft retention through fallback and
navigation; and Cancel.

Overflow checks pass for all seventeen screens at 320, 390, 768 and 1440 pixels,
plus all seventeen screens in dark theme with larger text. First-viewport checks
pass for the overview’s automatic-voice status and working navigation action at
390 and 1440 pixels. Visual evidence includes overview, voice, camera, recording
limits, and dark/larger-text permissions at phone/tablet/desktop sizes.

The detector reports inherited Roboto typography and radius advisories against
the native design metadata. Roboto is the requested Android system face; browser
pixel radii follow the incumbent workbench, while native dimensions remain dp.
No raster assets were introduced. Existing `DESIGN.md` and its sidecar remain the
system authority and are preserved. Real Android permissions, hardware, native
camera timing and assistive-technology behavior require native verification.

Independent finish-review disposition: **ship** at browser-prototype scope. A
fresh standard reviewer substituted for the unavailable specialized impeccable
finish-reviewer agent. It inspected the visual evidence and found one keyboard
focus issue. The correction restores selected-radio focus during recognition
changes and focuses the heading when opening a settings detail page. The reviewer
independently scored both corrections resolved; the complete interaction and
overflow checks passed again. No native functionality is claimed by this verdict.

## Native Android rollout

The settings design is now implemented in Compose in `SettingsUi.kt` and the
existing activity. Settings uses ordinary task pages within the shared native
toolbar; helper name, voice assistance, recognition, server access, recording
limits and the shared camera no longer use preference dialogs. Wide windows add
a category pane. The established native app navigation remains authoritative;
the browser preview’s outer review controls and sample data are not installed.

The overview searches setting names, summaries and related words. Current helper
name, camera default, limits, view and appearance come from real preferences.
Camera enumeration, permission state, storage headroom, connection checking and
OBD setup use the existing native integrations. Camera recovery changes the
active camera, while the Camera page configures the single shared default.
Successful-use timing and recording pin logic remain unchanged.

Appearance has system/light/dark modes. Text size opens Android display settings
and follows native font scaling rather than substituting browser sizing.
Permission requests are explicit, with Android Settings recovery. No app permission
is granted during installation or merely by opening these pages. First-run setup
remains the illustrated assistant guide; server access and provider controls are
post-setup advanced preferences.

The native form state uses saveable page state for interruption and recreation.
Cancel resets the editor’s draft generation without invalidating unrelated task
pages. Access tokens are not put into saveable UI state. Name validation and the
safe stop-before-server/recognition changes retain existing implementations.
Selecting automatic assistance remains possible when Gemini is unavailable, so
bundled Vosk can provide the required local fallback.
Speech recognition explains that the engine choice applies to Local commands;
Automatic assistance uses Gemini and bundled Vosk fallback independently of that
choice. Recognition uses full-size native radio rows with separated touch targets.

Native verification includes an opt-in isolated-account device integration test
for rotation, Cancel, provider-draft isolation, theme persistence, permission
inspection and camera inspection without automatic activity. JVM tests, Android
lint, debug/release builds and configured-backend checks pass. Real adapters,
vehicle reads and a complete first-run regression were not exercised by this
settings UI test. Native screenshot review and phone installation are recorded
below.

The native screenshot matrix contains seventeen routes at 1080×2400/420dpi,
the same compact viewport with dark theme and 1.3× Android font scaling, and
1600×2560/240dpi tablet. Capture tests use an isolated local account and restore
the original emulator preferences. PNGs are decoded before accepting evidence;
the initial invalid tablet OBD capture was replaced. These are real Compose
screens, not browser renders. TalkBack traversal remains unverified.

The release update uses the phone's existing production signing certificate and
an in-place install, preserving its application data. The actual installed phone
was checked for the native settings screen and retained Workshop view, helper
name, shared camera and recording limits. No permissions were silently granted.
The signed APK and local installation receipt are in `artifacts/`.

Independent native finish-review disposition: **ship at correction scope**. A
fresh standard reviewer substituted for the unavailable specialized impeccable
finish reviewer. Its initial review requested larger recognition choice targets
and accurate Local commands/Automatic audio-routing copy. After one correction
batch, rebuilding and recapturing, it independently scored both findings
**resolved**. The original review assessed the required compact, dark/large-text,
tablet and installed-phone evidence; the verdict pass closes those two findings.
The established `DESIGN.md` palette, typography and native component system are
preserved. No raster assets were introduced.

The owner's subsequent toolbar refinement moves the current task title into the
shared top bar and removes the duplicate page heading. Nested task titles restore
on Back; page-specific actions and subtitles remain available. The microphone is
an icon-only 48dp control with its Talk/Stop accessibility label. Targeted device
checks cover title position, absence of a duplicate Settings heading, microphone
label, title restoration after Cancel and activity recreation. Updated toolbar
captures are stored separately from the original finish-review evidence.

The final branch also integrates native UI discovery from current `main`.
Appearance, permissions, voice/helper, advanced and help pages have discoverable
addresses, and the generated source index includes the new settings components.
The bridge's view-switching test selects a draft and explicitly saves it, matching
the ordinary UI. Settings pages remain protected from unsolicited background
navigation. This integration changes no backend API or deployment requirement.
After integration, debug/release and instrumentation builds, lint, all 247 JVM
tests, all 28 Python tooling tests, native catalog regeneration and the pinned
OBD SDK check pass. The four real UI bridge tests and the settings-page test pass
together on the phone-sized API 36 emulator (five tests, 40.775 seconds).
