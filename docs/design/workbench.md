# Task-focused workbench draft

Status: interactive browser design proposal, not shipped native functionality.

Run from the repository root:

```sh
python3 -m http.server 19086 --bind 0.0.0.0 --directory design/workbench
```

Only the public prototype directory is served. No dependencies or external assets
are needed. Review controls switch Free/Paid, AI availability, dark theme,
enlarged text and empty data. On phones, open **Preview options** to find them.

## Proposed experience

Home offers optional car context, resume work, task entry points and recent work.
Cars, Diagnostics and Library have independent navigation. Conversations are a
Library section. Touch controls and local fixed commands are available to free
users. Paid assistance adds Talk to the same shell. Prior requests authorize
ordinary car saves; the assistant clarifies missing details instead of asking
again. Voice assistance does not add any panel, popup, transcript or task-specific chrome.
The same ordinary task UI is used regardless of who navigated there. Talk only
changes to Stop while active. Conversation text appears only when explicitly
opening a conversation in Library. Browser-only speech simulation inputs and
spoken-answer representations live outside the app preview.

Try the four scenario buttons beside/below the app. Manual add/edit persists
locally, including unfinished form drafts across reload. The assisted example
asks for the year of a Honda Civic and saves it once supplied. The pin scenario
keeps readings visible while listing cars or saving a complete car request in
the background. Explicit requests such as “Open Cars” override screen protection.
Saved conversations can be read in either tier and continued with paid assistance.

## Implementation boundaries for native work

- Share car drafts, validation and save operations between UI and AI. Keep domain
  actions independent of navigation; listing cars must not imply opening Cars.
- Track screen, entity, visible evidence/sample, draft ownership and protection
  state. Preserve explicit intent and completed action receipts across navigation
  and provider failure. Never replay an uncertain accepted action.
- Keep inferred protection for editing and evidence inspection, plus Stay here.
  Prioritize explicit navigation over protection. Keep monitoring independent of
  assistant listening, navigation and conversation selection.
- Add real server-enforced entitlements separately. Losing paid access preserves
  local tools, drafts, media and readable history. Gemini remains automatic for
  paid AI; local Vosk commands remain useful when unavailable. Setup keeps its
  illustrated local controls and contextual consent, without a provider choice.
- Preserve existing camera selection, 120-second use-based memory, Android consent,
  device inventories and explicit upload authorization.

## Simulation limits

No live microphone, camera, AI, subscriptions, adapter or vehicle is used.
The VIN-from-image screen can preview an image explicitly chosen from your phone;
it stays in browser memory and is never uploaded. Recognition remains simulated.
Speech is represented by typed requests and example buttons. The parser supports
only the displayed scenarios and named car examples; it is not language reasoning.
Adapter access, reads, monitoring, media captures and VIN tools are explanatory
simulations. No actual image or video file is created. The existing native setup
and VIN implementations are not replaced by these simplified browser controls.
Diagnostic values are illustrative, not repair guidance or verified live data.
Local browser storage is convenience persistence, not account synchronization.
No pricing, payment flow or backend API is introduced.

## Verification

Browser checks cover manual add/edit without duplication, draft reload recovery,
AI missing-year clarification and save, pinned background lookup, assistant-stop
independence from monitoring, unavailable-AI feedback, free controls, history and
horizontal overflow at 320, 390, 768 and 1440 pixels. Impeccable first-viewport
checks pass for the main workbench action at phone and desktop widths. Captures
include assisted editing and dark enlarged-text readings. These are browser
checks only; native accessibility, physical hardware and production entitlement
behavior remain separate work.

The incumbent DESIGN.md remains authoritative for native typography and colors.
This prototype extends its identity; no native design tokens were rewritten.

Independent finish review: **ship the interactive browser draft**. A fresh standard
reviewer substituted for the unavailable specialized Impeccable reviewer. It
verified all six required captures plus full-page companions, independently
retested mixed manual/assistant draft completion, and scored the earlier compact pinned
answer, desktop containment and 48px control corrections resolved. That review
preceded the owner’s correction removing the assistant dock entirely. No material
findings remained at that reviewed browser scope. Assistive technology and native
speech/hardware behavior were not verified.

## Personal and Workshop views

The binding [app-view specification](app-views.md) supersedes earlier Personal
maintenance-history descriptions below. Personal has no clients or worklog;
Workshop adds reusable Adapters alongside cars, clients and Worklog.

On first launch the draft offers Personal or Workshop. Settings → App view opens
the same full-screen choice later; switching preserves cars, clients, jobs,
work entries, media, conversations and unfinished drafts in browser storage.
View selection is separate from Free/Paid: both views have usable manual tools.

Personal navigation remains Home, Cars, Diagnostics and Library, with maintenance
history available from Home and car details. Workshop navigation is Home, Clients,
Cars, Worklog and Tools. Tools links to diagnostics, capture, library and settings.
Client details link contact information, cars and work history. A job can start
without an assigned car or client, then record inspection, work, parts and notes,
optional hours and Open/In progress/Completed status. This is a workshop UI draft,
not production customer storage, invoicing, appointments or staff management.

The external **Screen** selector in Preview options exposes all 32 screen entries:
view choice, setup, personal/workshop home, cars and editor/details/files/knowledge,
clients and client editor/details, worklog, job editor/details, entry editor,
workshop tools, diagnostics, adapter setup, read plan, readings, VIN scan/review,
capture, library, conversation list/detail, settings and local commands. The setup
guide has six navigable steps. Reused screens have the same ordinary task UI for
manual and assisted navigation, with no assistant panel or popup.

Workshop acceptance check: add client → add linked car → new job → save work entry
→ complete job → switch Personal/Workshop in Settings → reload. The record and
links survive. All 32 catalog entries passed content/overflow checks on 390px and
1440px layouts in dark theme with enlarged text. Focus and text selection survive
background replies, and app-bar Talk/Stop does not cover form controls.

Final correction/extension verdict: **ship the browser draft at the reviewed
scope**. Independent re-review confirmed the assistant panel is removed, focused
field selection survives background replies, and reserved app-bar Talk leaves
form controls accessible. Unfinished job drafts survive view switches; work-entry
text, type and hours belong to their individual job and survive reload. Saving
one entry preserves other jobs’ drafts. Refreshed Personal/Workshop layouts had
no material issues in that review. A standard fresh reviewer substituted for the
unavailable specialized Impeccable reviewer. Native implementation and real
speech, hardware, subscriptions and customer-data handling remain outside scope.

VIN image draft: Add/Edit car offers Scan VIN and Read VIN from image. Paste and
Dictate buttons were removed. Choosing an image previews it locally, then the
explicitly labeled Preview VIN review uses a sample VIN. The review supports
correction, cancellation without overwriting the old VIN, and explicit application
to the preserved car draft. Browser tests pass in Personal and Workshop with no
uploads. Native local photo recognition already exists separately.

VIN image finish verdict: independent bounded review returned ship for the
browser draft. The ordinary full-page flow, explicit simulated-recognition label,
cancellation preserving the car draft, corrected VIN application and no-upload
behavior passed. The full catalog now has 32 entries; all 64 phone/desktop
content and overflow checks pass. Real OCR remains outside the browser prototype.

## Native implementation

The Android application now uses this task structure. The browser files remain
simulated review material; they never seed native customer records.

- First launch asks for Personal or Workshop before the existing illustrated
  setup guide. Settings → App view changes the account-scoped preference without
  deleting cars, clients, jobs, work entries, drafts, media or conversation history.
- Home links to Cars, Diagnostics, Capture media, Maintenance history, Library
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
Never expose provider keys or the private database through the preview server.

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
Browser no-popup checks pass at 390px and 1440px. Release metadata checks pass for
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
the browser prototype remains an earlier simulated design reference.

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
