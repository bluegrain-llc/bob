# Task-focused workbench draft

The [app-view specification](app-views.md) defines which tasks are available.

## Native implementation

- First launch asks for Personal or Workshop before the existing illustrated
  setup guide. Settings → App view changes the account-scoped preference without
  deleting cars, clients, jobs, work entries, drafts, media or conversation history.
- Home links to Cars, Diagnostics, Capture media, Library
  and Settings. Workshop adds Clients and uses Worklog for jobs. Settings is a
  regular Home row after Library in both views. The shared toolbar keeps the
  current title, Back, Talk/Stop and Pin UI. Bottom navigation and the larger-window rail have been removed.
  Both views use the existing native colors,
  system fonts, standard fields and system light/dark themes.
- Clients, car/client links, jobs and typed work entries use an account-private
  atomic document on this phone. Unfinished drafts have separate entity keys.
  These workshop records are local; existing car-profile sync does not sync them.
- Car forms, local validation and revisioned editor storage are shared with paid
  assistant actions. Prior explicit add/edit/save intent authorizes a later save
  once required fields are known. Stale draft revisions are rejected. Existing
  authenticated action receipts prevent accepted actions from being replayed.
- Listing cars and querying workshop records do not navigate. Editing and
  diagnostic pages are protected from unsolicited navigation. Stay here also
  pins the screen; an explicit navigation request overrides protection. Background
  work preserves ordinary task UI. Talk/Stop occupies the app bar; conversations
  are opened from Library. No assistant dock or action-hint popup is rendered.
- Native metrics and evidence render within the same task shell. Adapter setup,
  pairing, finite captures, monitoring, saved ECU identity and metric controls
  retain the existing acquisition and consent contracts.
- Read VIN from image opens Android’s document picker directly, runs the bundled
  local OCR and requires VIN review before applying it to the same car draft.
  Picker cancellation preserves the draft. The action neither saves the car nor
  uploads the selected image. Camera scanning remains a separate explicit action.

### Account access and rollout

The backend exposes authenticated `GET /v1/access` with `ai` and `plan`.
Server-side account access guards AI questions, turn creation (including socket
turns) and transcription. Native UI caches the last verified account capability;
server enforcement remains authoritative if access is revoked while offline.
Free accounts retain touch tools, local Vosk commands and readable history.
Gemini remains the automatic paid voice preference, with Vosk fallback.

Deploy the backend change before distributing the native client. The existing
configured deployment identity retains AI access during database migration;
other identities default to free. Operators manage `account_access(owner, ai)` in
the existing private SQLite database. Explicit zero values survive restarts.
There is no client-side subscription switch, checkout or billing integration.

### Native verification for 0.11.0

The native workbench device checks pass on a 411dp phone, the same phone in dark
mode at 130% text, and a 1280×800dp tablet with navigation rail. They exercise real
Personal/Workshop switching, retained car drafts, client/job/work-entry saves,
protected background car actions, explicit navigation, stale and repeated save
rejection, free readable history and paid continuation. A synthetic interrupted
atomic-file write restores the workshop backup, and another account sees no
records. The direct image-picker/OCR/review/cancellation check and latest compact
metrics interaction check pass on the phone. These are isolated emulator fixtures,
not physical vehicle or camera qualification.

Debug app and instrumentation builds, all 247 Android JVM tests, Android lint,
the pinned OBD SDK check, backend formatting and Clippy pass. Backend tests report
137 unit and 107 integration passes; 21 existing optional tests remain ignored.
Release metadata checks pass for
0.11.0 with Android version code 34. Live paid speech, physical OCR accuracy and
TalkBack have not been qualified by this change’s emulator checks.

The native finish review identified three corrections: nested job editors opened
from Home now publish their task/protection state to the shared focus context;
compact navigation bounds each label, allows two lines and grows with system text
size; empty client Cars and Work history sections explain the next action. The
new nested-editor device check verifies blocked unsolicited navigation, explicit
navigation override and retained job draft. Native colors, typography roles,
ordinary task forms and fixed car-save controls remain unchanged.

## Native screen focus cleanup (2026-12-10)

The owner requested one purpose per page and removal of redundant app chrome.
This native refinement supersedes the earlier bottom-navigation/Tools layout;
the current native Android behavior is described below.

- Home is the task directory. Remove the GarageAid app-bar title, greetings,
  introductory copy, active-job list and New job shortcut. Worklog remains the
  job list and creation entry; client details can start a job for that client.
  Remove empty contact placeholders and unrelated task links from job details.
- Remove persistent bottom navigation and the tablet rail. Keep task links and
  Settings on Home, and one shared top-bar Back control. Legacy
  Tools navigation opens Configuration. Configuration includes App view in its
  scrollable settings and owns local voice activation. The view chooser can be
  cancelled with Back while retaining the current view.
- Clients and Worklog retain their list, search/filter and create/edit actions.
  Worklog and Personal maintenance history use the compact outlined Cars card
  layout. The card body opens the record and its pencil opens the existing form.
  Status filtering opens a dialog with Apply and Cancel, alongside New job or
  New record at the far right. Cards show assignment, status and work-entry count.
  Client, job and entry forms retain saved drafts and validation. Their repeated
  introductions and draft-retention footnote are removed.
- Diagnostics retains optional car context, one Read and monitor entry, saved
  evidence and adapter setup. Remove its duplicate metrics entry, capture link
  and generic introductory/footer text. Saved evidence has its own route, so Back
  returns to the referring workspace without a duplicate app-bar back arrow.
- Library retains files and conversations. Saved readings are available through
  Diagnostics. Capture retains the shared
  camera, capture controls and contextual access/recovery. Remove Library's generic
  footer and Capture's unrelated voice-start control. Both have a fixed page title
  above bounded, scrollable content, as do Diagnostics and Devices.
- Cars, car files, knowledge, VIN scan/review, diagnostic readings/metrics, dongle
  setup, setup guidance and recovery pages keep task-specific controls and consent
  or source explanations. Device setup no longer links to the live metrics task.
  The optional car recommendation is reduced to its action and session effect.
  Remove the readings' unrelated voice/conversation
  subtitle. Technical package details remain behind the existing details action.

No provider default, consent, camera lifetime, capture, upload or action-replay
behavior is changed. Startup and recovery guidance retain their product contract.

The top bar now owns the Pin UI toggle on every workspace, including Configuration.
Its selected appearance and Unpin UI accessibility label expose the active state.
The old page-specific Stay here/Staying here widgets are removed. Pinning blocks
unsolicited assistant navigation; explicit user navigation still overrides it,
and editing/evidence pages retain their automatic protection when unpinned.

Cleanup verification: Android debug and instrumentation builds, lint and all 247
JVM tests pass. Eight workbench emulator tests pass on a 411dp phone, including
Home reachability, nested Back navigation, view-switch cancellation, retained
forms, pin/unpin, protected background navigation, explicit navigation override,
shared-toolbar placement, nested Back behavior and setup progress.
The conversation-creation regression also passes across listening and activity
states. The navigation/pin checks also pass on the same emulator in dark mode at 130%
text and at 1280×800dp tablet size. Native screenshots were inspected for content,
clipping, control sizing and redundant chrome; no material visual issue remained
in this pass. Captures are in the local `artifacts/ui-cleanup/` review directory.
These checks use isolated synthetic fixtures; physical hardware and TalkBack were
not qualified by this UI cleanup. Emulator display settings were restored.

Owner correction: Back now occupies the left side of the shared top bar; Pin UI
is the rightmost control, after Talk and Configuration. Page headers retain only
their title, optional subtitle and task actions. Their existing Back callbacks
register Android Back handlers so the toolbar and system Back use each editor,
VIN view, guide or recovery step’s own navigation and preserve unfinished drafts. App-view selection, the setup
guide and standalone recovery windows use the same shared toolbar component.
Configuration opens recovery checks inside the task shell so the shared Back
control remains available. No extra page-level Back icon is rendered.

### Direct native media capture

Capture media opens with full-width Take photo and Record video buttons, followed
by one Camera row for the shared source. Browse saved files from Library.
Photo and video open local camera viewfinders. Explicit Capture photo and
Start/Stop recording controls save to the existing
private Library. Touch capture does not route through assistant commands, AI
turns, transcription or uploads. Video includes local microphone audio, elapsed
time and the configured limits; leaving, backgrounding or recreating the screen
stops and saves a started recording once. Returning only opens a preview.

Camera access is requested in the viewfinder, and microphone access only when
starting video. Denial provides local retry and Android settings access. An idle
voice session pauses to free the camera and microphone; an ongoing assistant
action must finish first. Shared camera configuration, explicit selection
precedence and the 120-second retention from successful use remain in force.
The recording camera stays pinned through finalization. Screen capture remains
an assistant capability with its separate Android consent, outside this camera UI.

Local capture verification uses an isolated emulator account and an access-only
fixture server. It checks permission denial/recovery without automatic capture,
real JPEG saving, MP4 audio/video tracks, local Stop, duration limits, save on
Back, one save across activity recreation, opening Android Files, and absence of
assistant requests. Render checks cover a 411dp phone, dark mode at 130% text,
and a 1280×800dp tablet. The emulator camera scene is synthetic; physical USB
camera qualification is outside these checks.

The opt-in device suite uses `garageaidLocalCaptureE2E=true`. Run its camera
permission-denial case after revoking CAMERA and clearing its permission flags
before starting instrumentation; the remaining fixtures grant their required
permissions. Use an isolated emulator for these permission checks.
