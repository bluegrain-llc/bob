---
name: GarageAid Android
description: English-first native Personal and Workshop task views with cobalt actions.
colors:
  primary: "#2458D5"
  on-primary: "#FFFFFF"
  primary-container: "#E8EFFF"
  on-primary-container: "#15376F"
  surface: "#FFFFFF"
  on-surface: "#192941"
  on-surface-variant: "#59677B"
  surface-container: "#F2F5FA"
  surface-container-low: "#F8FAFF"
  outline-variant: "#E4E9F0"
  error: "#A52C3C"
  media-viewer: "#121B27"
  dark-primary: "#AFC6FF"
  dark-on-primary: "#082D78"
  dark-primary-container: "#25457C"
  dark-on-primary-container: "#DFE9FF"
  dark-surface: "#111821"
  dark-on-surface: "#E2E8F3"
  dark-on-surface-variant: "#B7C3D7"
  dark-surface-container: "#202A38"
  dark-surface-container-low: "#18212E"
  dark-outline-variant: "#3D495C"
  dark-error: "#FFB3BC"
typography:
  title-large:
    fontFamily: "Roboto, sans-serif"
  title-medium:
    fontFamily: "Roboto, sans-serif"
  body-large:
    fontFamily: "Roboto, sans-serif"
  body-medium:
    fontFamily: "Roboto, sans-serif"
  body-small:
    fontFamily: "Roboto, sans-serif"
  label-large:
    fontFamily: "Roboto, sans-serif"
  label-medium:
    fontFamily: "Roboto, sans-serif"
  label-small:
    fontFamily: "Roboto, sans-serif"
rounded:
  bubble-tail: "4dp"
  thumbnail: "12dp"
  container: "16dp"
  composer: "28dp"
spacing:
  detail: "4dp"
  compact: "8dp"
  control: "12dp"
  content: "16dp"
  page: "24dp"
  group: "32dp"
components:
  action-focused:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    size: "88dp"
  action-neighbor:
    backgroundColor: "{colors.surface-container}"
    textColor: "{colors.on-surface-variant}"
    size: "56dp"
  icon-button:
    size: "48dp"
  task-action:
    size: "48dp"
  task-action-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    size: "48dp"
  task-action-icon:
    size: "24dp"
  setting-row:
    height: "80dp"
  choice-row:
    height: "80dp"
  record-card:
    height: "88dp"
    radius: "12dp"
  composer:
    backgroundColor: "{colors.surface-container}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.composer}"
  dialog-selected:
    backgroundColor: "{colors.primary-container}"
    rounded: "{rounded.container}"
    padding: "12dp"
  search-field:
    backgroundColor: "{colors.surface-container}"
    rounded: "{rounded.composer}"
  primary-button:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    rounded: "{rounded.container}"
  media-thumbnail:
    backgroundColor: "{colors.surface-container}"
    rounded: "{rounded.thumbnail}"
---

# Design System: GarageAid Android

Native assistant discovery and interaction use the [UI filesystem contract](docs/design/ui-filesystem.md).
Pointing draws two non-intercepting pulses around the current widget, or a static
outline when Android disables animations; it never activates the widget.

## Overview

**Creative North Star: "On the go"**

The owner selected this direction as «На ходу» in the original Russian-language prototype on 2026-12-06. That name records historical provenance; the owner changed the product to English-first on 2026-12-07.

GarageAid places English task views on a quiet native Android canvas. Cobalt identifies primary actions and selection; white space, readable rows and restrained tonal containers keep records and choices clear. Personal and Workshop share focused pages, a stable top bar and consistent icon actions.

The native device families in `android/app/src/main/java/com/bluegrain/garageaid/ui/phone` and `ui/tablet` own their Compose designs. The Android host selects the family by smallest screen width. Each family follows the GarageAid design rules below.

**Key Characteristics:**
- One task per page, with readable information and explicit actions.
- Cobalt focus with pale tonal selection.
- Shared circular task actions with English accessible names and contextual hints.
- Native app bars, dialogs, menus and form controls.
- Real local media with explicit attachment and sending actions.

## Colors

A single cobalt accent sits against white and blue-gray neutral surfaces. The frontmatter records explicit source values; use the matching native semantic role at runtime.

### Primary

Cobalt (`primary`) fills the focused action and primary buttons; `on-primary` supplies their content. Pale cobalt (`primary-container`) marks the current dialog and user messages, with `on-primary-container` available for contrasting content. Material secondary and secondary-container roles intentionally reuse this same accent family rather than introducing another hue.

### Neutral

Paper (`surface`) supplies the background and surface roles. Ink (`on-surface`) carries primary content; muted slate (`on-surface-variant`) carries metadata and secondary hints. Cool containers (`surface-container`, `surface-container-low`) and `outline-variant` provide restrained grouping. Error color is reserved for errors; confirmation and recording banners currently inherit Material 3 error-container defaults.

The `dark-*` entries are the explicit dark scheme selected by the app appearance preference; System follows `isSystemInDarkTheme()`, while Light and Dark override it. Background and surface share the same value in each scheme. Material roles not explicitly assigned in `GarageAidLight` or `GarageAidDark`, including error containers, remain library defaults; they are not independently specified here.

**The Semantic Color Rule.** Use `MaterialTheme.colorScheme` roles so both source schemes remain connected to the same components.

## UI copy — binding owner rule

Routine task screens show the content and actions needed for the task. Do not
add redundant record totals, captions for a fixed default sort, boilerplate
footers that repeat visible metadata, or an explanatory sentence when the title
and content already establish the purpose. Show helper text only when it helps
the user decide, act or recover.

Do not add passive status-summary blocks for conditions that require no action
on the current screen. The Adapter overview has no “Adapter access / Needs
attention” or “Vehicle replies / Not tested this visit” block and no generic
“Connection needs attention. Your saved settings are kept.” notice. Put specific
failures and their recovery beside the affected control or operation. The
required state on the single device-access button remains visible.

Adapter settings take effect on selection or valid entry. There is no pending
connection-change model, unsaved-changes notice, review of connection settings
or separate Save/Apply step. Invalid partial text does not replace the last
valid setting. Back retains settings already established. The Adapter overview
contains Connection and Test vehicle connection; it has no direct “Read once”
action or “Save a snapshot on this phone” explanation. A running operation can
still expose its resume control. Android consent, pairing, tests and reads
remain explicit; the mandatory first-run onboarding review is unchanged.

Omit absent optional metadata from list summaries, including missing collection
times, without substituting a fabricated value or leaving empty separators or
headings. Keep available timestamps and original source labels. Preserve
diagnostic unknown/incomplete states, actionable errors, consent, consequences
and the mandatory illustrated setup explanations.

Saved readings starts with filters when applied and the grouped records. It has
no record-count row, “Newest first” caption, “Time not recorded” list heading or
row placeholder, or “Each record keeps…” footer. Records without timestamps
remain visible after dated records, without a date heading.

## Typography

**Display Font:** No custom display face.
**Body Font:** Android system sans-serif, normally Roboto.
**Label/Mono Font:** The same native sans-serif family.

The application calls `MaterialTheme` without a custom `Typography`, inheriting the Material 3 default type scale. The frontmatter names observed roles and the Android family convention; it does not freeze inherited font metrics or Android font substitution into an app-owned scale.

### Hierarchy

- **Title large:** Page bars and asset titles. Page bars explicitly use semibold (`600`); asset titles retain the inherited weight.
- **Title medium:** Empty states and form section titles where used.
- **Body large:** Conversation, setting names, dialog titles, composer and focused action phrase. Setting names, dialog titles and action phrases explicitly use medium (`500`).
- **Body medium / small:** Previews, explanatory text and compact recovery messages.
- **Label large / medium / small:** Section titles, filters through native defaults, status, timestamps and attachment information.

**The Native Type Rule.** Extend the inherited Material 3 roles; retain sp-based scaling and English-first text rather than adding a decorative type hierarchy.

## Layout

The app fills the available window inside system-bar and IME insets. Main content normally uses the page spacing token for horizontal insets. Conversation messages have page-sized gaps; configuration groups use the group token. Rows expose labels and current values in one vertical hierarchy.

The following conversation-layout details record the earlier shell; the current Personal and Workshop task shell is described below. Phones request fixed portrait orientation in `MainActivity.onCreate` through the default orientation resource. The `sw600dp` resource restores unspecified orientation for larger screens; see [Android’s orientation guidance](https://developer.android.com/develop/adaptive-apps/cookbook/orientation-restriction). Turning a phone does not switch its app layout. At widths of at least `840dp`, `MainActivity` adds a Material `NavigationRail`. Smaller widths use the right-side navigation menu and the conversation's tools-only scrolling action strip. Management pages and asset detail provide Back in the page bar. The edge handle remains available on expanded screens for activity and Stop/Start access.

The conversation uses a lazy vertical list with automatic scrolling to recent content. User bubbles cap their width at `320dp`; assistant answers use the content width. File management uses Android Files. The conversation shows staged filenames as removable Material InputChips above its composer or action strip.

The current `WorkspaceTopBar` has a `56dp` minimum content height, plus existing system insets; standalone `PageBar` retains its `72dp` minimum. Task actions use the frontmatter task-action and task-action-icon sizes; settings, access and shared choice rows have the frontmatter row minimums and can grow with content. Task content is bounded to `720dp` with page insets. Record lists use `16dp` horizontal insets and `8dp` gaps.

## Elevation & Depth

Content is flat and grouped by space and tonal color. Custom conversation, setting and library surfaces add no app-defined shadows. Compose Material menus, dialogs, chips, buttons and navigation retain their native component defaults; no custom shadow vocabulary is specified.

## Shapes

Circular icon actions are the signature; primary task actions use the native filled variant. The retained, unused legacy `ActionRail` focuses an `88dp` circle between `56dp` neighbors, with an `80dp` slot in a `104dp` row. Its action-focused and action-neighbor tokens describe that legacy component, not current task actions. The composer and search field use the composer radius. Selected dialogs and explicitly shaped primary controls use the container radius; media thumbnails use the thumbnail radius. User bubbles use `16dp` on three corners and the bubble-tail radius on the lower trailing corner.

Icons are authored vector drawables in `android/app/src/main/res/drawable/ui_*.xml`, with rounded strokes from the approved prototype vocabulary. `GarageAidIcon` has a `24dp` default. Use the native drawable set consistently.

## Components

### Buttons

Regular icon actions use `TaskAction`, with the shared target and native vector size from the frontmatter. Primary icon actions use `FilledIconButton`. Secondary icon actions use the native `IconButton`. Wrapper space can be larger without enlarging the icon button. Availability follows runtime locks.

Focused record editors use one bottom row of labeled Material buttons, with at least a 48dp touch target per button. Place the filled primary action at the trailing edge and outline Cancel beside it. When an editor offers deletion, place the outlined error-colored Delete action at the leading edge and open its confirmation before deleting. Use concise visible labels and keep entity-specific accessible names. Keep full-page action rows visible while form fields scroll. Note dialogs use the same button styles.

`TooltipBox` supplies the action hint; the icon carries the same accessible action name. Hover, keyboard focus and touch long press explain the control; a long press must not also execute it. Focus and AI pointing never activate an action. Use precise names such as “Save job status” and “Capture photo”.

Keep navigation, choice rows, fields, filters, units, sources, status, consent and consequences readable. Hints supplement this information. Onboarding retains its own explanatory Continue / Finish controls and illustrated guide. The primary-button token remains for retained explicitly shaped controls and does not size `TaskAction`.

**The Shared Action Rule.** Use the shared action component and dimensions for a task operation; do not invent a page-specific button size or replace decision text with an unexplained icon.

Check voice uses labeled Material buttons at the shared 48dp minimum. The
microphone test shows its countdown, sound level, and Stop action together.
Speech playback has a separate action and reports its own result. Microphone
access uses the shared stateful control. Type instead stays reachable below the
scrolling test content.

Capture media uses full-width labeled Material buttons at the same minimum
height to open the photo and video viewfinders. The shared Camera row follows
the buttons and shows the configured source once. Saved files are in Library.

### Focused task destinations

Configuration and Cars supply the shared row and record language. `SettingRow`, `PreferenceChoice` and device-access rows retain readable titles, current values and supporting text, with content growth for native text scaling. Compact Cars keeps its full identity, selected-first behavior and distinct select/edit actions.

Client contact details, linked cars and client work history have separate destinations. Jobs keep their work entries together and open a separate status editor with a choice and explicit save. Help owns guidance and recovery; About owns version/platform information. Voice assistance owns AI preference and availability, while Local playback owns Android voice speed/settings. These destinations retain the existing data and drafts; opening them does not apply a change.

The ordinary `WorkspaceTopBar` keeps its current title, Back, Talk/Stop and Pin behavior. Settings is a regular Home section in both app views. Native recording-limit and playback editors use labeled sliders.

### Onboarding is a separate flow — binding owner rule

Keep the initial illustrated assistant-led guide separate from regular UI.
Onboarding owns its explanations, explicit consent steps, progress, review and
resumable choices. Regular Configuration, Voice, Camera, Permissions and recovery
own daily configuration and repair. Shared component sizes and access-button
behavior do not merge these contexts. Do not remove an onboarding step solely
because a regular settings page exposes the same capability. Entering the guide
from Help is an explicit transition into onboarding, with its own header and
navigation. Design reviews must list onboarding separately from regular UI.

### Device access — binding owner rule

The owner established this interaction rule on 2026-12-10. Apply it to every
microphone, camera, selected USB device and Bluetooth access surface, including
setup, settings, device pickers and recovery:

- Use **one stateful access button per capability or selected device**. It both
  communicates access state and opens the relevant Android settings or system
  consent screen. Do not add separate Check permissions, Allow access and Open
  settings buttons for the same access requirement.
- Inspect access passively on entry and on return from the system screen when
  Android exposes a reliable query. Show **Configured**, **Access needed** or
  **Cannot verify access**. Never infer configured access from a saved choice,
  a device name, a previous request, an uncertain result or unsupported queries.
- Keep the button at the shared 48dp target / 24dp icon size. Use a check for
  verified configured access, a settings icon when action is needed and an
  information icon when access cannot be verified. Keep the capability and
  status readable beside it; provide an accessible action name and matching
  focus/hover/long-press hint. Long press explains without activating.
- Use that same button after denial or revocation; preserve the current draft
  and return to the same task. Android retains permission and device consent.
  For USB, use the selected device's Android consent prompt where app settings
  cannot grant access; a grant is per attachment and must be rechecked after
  disconnect/reconnect. Bluetooth permission, radio availability, pairing and
  vehicle communication are distinct states, not one "connected" claim.
- Reading status or opening the page never prompts, starts listening/capture,
  pairs, reads a vehicle or uploads. OS consent controls and separate deliberate
  task actions are not additional app access buttons. Preserve the current top
  bar and the existing shared-camera, recording-lock and fallback contracts.

Native `DeviceAccessRow`, `PermissionAccessRow`, `CameraAccessRow` and
`BluetoothAccessRow` now implement this shared pattern across configuration,
setup and recovery. Missing or unqueryable device access stays unknown. A selected
USB camera needs both app camera permission and consent for that attachment;
there is no app-wide USB grant. A settings return refreshes observed status and
retains the current draft; a grant never starts listening, capture or vehicle reads.
Capture and access changes stay locked during recording/finalization as applicable.
These source behaviors do not establish physical-device permission or hardware
qualification.

### Chips

Material `FilterChip` controls provide dialog open/completed filters. They inherit theme colors, shape and selection treatment. Filters affect the local list and do not initiate capture or sending.

### Cards / Containers

Assistant messages sit directly on the surface. User text receives a pale accent bubble with content-sized padding. Current dialogs receive a tonal rounded background; other dialog rows remain on the surface. File rows and previews belong to Android Files and the selected viewer app.

### Inputs / Fields

The composer is a tonal pill holding a multiline `BasicTextField`, followed by a separate circular send button. The cursor is white in dark mode and uses on-surface in light mode. Android Back hides the keyboard, then returns to voice actions. It persists the current dialog draft and sends only when the app is awake and the text is nonblank. Dialog search uses a rounded `OutlinedTextField`, a tonal resting fill, a transparent resting border and cobalt focused border. Setting and naming dialogs use native outlined fields. No custom focus-ring, hover or error geometry is defined.

### Navigation

Current Personal/Workshop navigation uses the shared top bar, task directory and full-width destination rows; each page owns one task. Onboarding remains an explicit separate guide destination.

The current task shell is specified in “Personal and Workshop task shell” below. The following conversation-first navigation records the earlier implementation for context; it is superseded by that shell.

The conversation fills the screen without a title bar or overflow button. Swiping left across its message area opens a right-side modal navigation menu; a 48×64dp edge target with a quiet handle provides a tap and accessibility alternative on compact screens. The menu contains conversation, dialogs, Files, vehicles, devices and configuration, followed by current activity and Stop/Start. A right swipe, outside tap, close button or Android Back dismisses it. Menu selection preserves the current dialog. Management pages keep their title and Back; Devices keeps its add action. Expanded screens retain the navigation rail. Configuration groups use flat icon/title/value rows and focused native dialogs.

Devices and Settings have separate Camera and OBD sections. The OBD entry says
“Connect OBD dongle” and names Bluetooth, Wi-Fi and USB. Connection and pairing
controls precede car registration and diagnostic reads; contextual AI help expands
on request. The camera picker offers physical cameras; Screen remains an AI-only
photo source with Android consent. Toolbar and system Back return to the page
that opened a child screen, including after activity recreation.

Files opens the system file manager at the GarageAid folder. The custom gallery
and media detail screen have been removed; Android supplies file selection and
bulk operations. Capture media opens dedicated local photo and video viewfinders
with the shared camera. Explicit capture and recording controls save on this phone
without an assistant turn; voice pauses while the camera UI owns these resources.
Browse saved files is a full-width native button. The Attach files quick action
opens the system multi-file picker. Staged filename
chips state that files are local until the next question is sent.

### Focused action strip (legacy)

`ActionRail` is retained as unused source. These historical interaction details do not apply to the current task shell.

The conversation action strip uses a center-snapping horizontal `LazyRow`. Photo, video, voice, typing, file attachment and Cars share the ordered strip; navigation belongs to the menu. Scrolling changes focus without executing an action. Tapping a neighboring action scrolls it into focus; tapping the focused action activates it. Focus and the short caption update as the nearest icon crosses the center. Neighbor taps and release snaps use a 140 ms decelerating tween without an inertial approach; the focused circle changes size in 100 ms. Android Remove animations makes these transitions immediate. A moving strip cannot execute an action. A short action label and English voice hint appear above the strip in an opaque inverse-surface popup, including `«Garage Aid, photo»` with the default helper name. The popup overlays dialog text without reserving space or moving messages and controls. It dismisses after five seconds; changing the focused action or its command shows a fresh hint without unrelated state updates restarting the timer. It is suppressed while navigation is open and returns when navigation closes. Conversation and strip gestures have separate hit regions. Voice action copy changes with stopped, asleep and awake states. After setup, the stopped-state hint explains how to enable the microphone; finishing setup itself never starts listening.

### Dialog creation

Creating a dialog is a local action and stays available while the helper is
stopped, asleep, answering, recording or saving video. It selects a fresh,
empty conversation without starting or waking the microphone. Existing history
and drafts stay in their original dialog. A recording keeps its original dialog
association, and selecting the new dialog must not interrupt a video save.

### File attachments and management

Attachment staging and sending remain distinct. Picking files copies them locally
and shows removable chips; sending a question shares those files with GarageAid.
Android Files owns selection, bulk actions, sharing, renaming and deletion. Voice
deletion still requires its existing explicit confirmation. Only ready files are
exposed by the document provider; no raw recording intermediates are visible.
See [file support and limits](docs/dialogs-and-media.md#system-files-and-document-attachments).

## Do's and Don'ts

### Do:

- **Do** use semantic native color roles and the inherited Material 3 type scale.
- **Do** give each task action an accessible English name and matching hint while keeping essential decision text visible.
- **Do** retain page insets, quiet rows and native progressive disclosure.
- **Do** distinguish local attachment from sending and identify the item before deletion.
- **Do** use real local media in production and native vector icons for controls.

### Don't:

- **Don't** execute an action merely because it receives focus, an explanatory long press or AI pointing.
- **Don't** add another permanent management toolbar to the main conversation.
- **Don't** present generated preview media as a user's saved capture.

Source limitations: this record describes native source with scoped emulator verification recorded in [UI unification](docs/design/ui-unification.md#native-adoption), not complete device qualification. Full TalkBack, exhaustive large-font/dark-theme coverage, physical hardware and workshop acoustic performance require separate checks. Inherited Material defaults are intentionally not recast as custom app tokens.

## Shared OBD conversation views

Standard live and retained metrics appear in Warm-up, Fuel & air, Electrical
and the user's custom Metrics layouts. Touch and AI use the same panel
definitions, metric order and Current/Graph settings. The phone and tablet
each render a regular panel in Diagnostics and a compact panel in Chat.
Conversation arrows open the source session and selected time in that panel.
The full view provides observation times, history and
source-review details. A supported metric with a missing reply shows a dash.
Values carry units. Metric Help identifies the source ECU in regular and compact panels.
Graphs use actual timestamps, separate ECU traces and preserve gaps. Back returns to the conversation with voice still available.
Recording can be stopped from its
foreground notification or the Recording page.
Selected observations and history cutoffs persist for both the user and AI;
Latest readings resumes the current window. Decoder disagreements appear as
explicit notices while preserving original observations.
See [the shared-view contract](docs/design/obd-shared-views.md).

Saved readings lists retained snapshots and metric recordings newest first,
grouped by collection date, with original car, time and ECU context. Its filter
dialog combines car, reading type, date and collection state; Apply, Cancel and
Clear preserve predictable list navigation. Record pages expose fault evidence,
freeze frames, readiness, Metrics panels, source-compatible comparisons, coverage and
honest running-cost input limits. Opening a record never acquires or uploads.
Interpretation requires explicit upload consent for that exact snapshot, with
status reconciliation after an uncertain result. A trash action on the record
summary opens confirmation for that exact local reading; server copies remain.
Stopped recordings can be deleted with their samples and views, and a local
tombstone prevents sync from restoring them. Browsing preserves existing captures.
See [Saved readings](docs/design/saved-readings.md).

The native Metrics menu uses full-width SettingRow navigation buttons. It starts
with Recording and the Warm-up, Fuel & air and Electrical panels, followed by
saved custom layouts and Add metrics layout. Selecting a panel opens its
metrics. Back returns to the menu. Metrics opens Live without Live/History
selectors. Rows grow for enlarged text and scroll. Recording is the first menu
item and opens its own page with the Start and Stop control. Each
metric reserves its value/units, graph area, captions, metadata and source-status
space for every data state at the current width and text scale. The metric
header places the unit between Help and the Current/Graph control. This
control also switches Warm-up’s temperature comparison. See [native metrics](docs/design/obd-metrics.md).


## Independent car profiles

Cars opens from the Personal or Workshop task directory and explicit car links. Nonexpandable compact outlined rows show make/model, year and
the full VIN when available. The selected row has a tonal fill, cobalt outline
and check, and stays first. Tapping its identity selects it; tapping it again
clears selection. Edit, car files and a single knowledge-status icon remain separate 48dp
actions. There is no pseudo-car row, selection chip or extra readings heading.
Main Cars stays open after selection; the OBD picker returns to its caller.
Add car stays at the far right of the page bar; there is no sync action or overflow menu.
The editor contains Make, Model, Year, VIN and Notes, with native outlined
fields and fixed Cancel/Save controls above the keyboard. Model and Year share
space when it is sufficient and stack with narrow layouts or larger text.
The VIN input contains camera and image icon widgets at its right edge. Each uses
its accessible action name and a 48dp touch target. The camera widget opens the
working shared-camera scanner immediately; the image widget opens Android's image
picker. Both keep recognition local and lead to editable VIN review. AI uses the
same native Scan control through `app.ui`, with the explicit scan request as its
authorization; the separate invitation-only VIN API and extra Start tap are
removed at the owner's request. Android permissions and applying recognized
characters retain their local consent. The scanner page has no bottom action
stack: live preview, frame guide, status and privacy notice are its content.
Back returns to the retained VIN input. Camera retry/access recovery appears only
after an error. Backgrounding releases the camera and returning to the active scanner resumes
it. Navigating away or activity recreation returns to the draft without replaying
acquisition. Paste and Dictate buttons remain removed at the owner's request.
The file action opens a separate Car files screen. Add files accepts any file
type through Android's document picker; Browse files opens this car's writable
folder in the system file browser. Every file can have an optional note edited
in the app. Stable document IDs preserve notes across renaming. Files and notes
stay local and account-scoped; car profile sync does not upload them. Files added
or removed in the browser refresh in the app when it returns to the foreground.
The knowledge icon distinguishes checking/downloading, missing, downloaded and
failed states and opens a dedicated package screen with real download/update,
indeterminate progress, cancellation, package details, issue reporting and
confirmed removal. Returning to the roster keeps an explicit transfer running;
cancellation before its atomic commit retains the previous package. Removal
preserves saved readings and issue drafts and remains unavailable while
monitoring. Native text scaling can increase row height to retain content.

Adapter configuration opens without a car. Before starting readings, a quiet
recommendation links to the separate Cars screen. Selection or editing applies
to future sessions; it never relabels saved evidence or interrupts active
monitoring. No car is a valid selection for finite reads and monitoring.


## Personal and Workshop task shell

Chat opens first in both views. The left menu places New chat, Garage and
Conversation history above a scrollable list of saved conversations. Selecting
a conversation opens it directly in Chat. The top-right voice control keeps its
listening and reply states. The bottom composer places attachment, text and Send
on one row at rest, expands while editing, and preserves the full draft when
the keyboard closes.

Garage is the task directory. Personal links to Cars, Diagnostics, Capture,
Library and Settings. Workshop adds Clients and Worklog. Diagnostics is the
entry for the single Personal Adapter and the Workshop Adapters registry.
The binding view specification is [docs/design/app-views.md](docs/design/app-views.md).
Personal has no clients, worklog, jobs or renamed maintenance-history surface.
There is no persistent bottom navigation or rail. The shared top bar provides
the current title, Talk/Stop and a right-aligned Pin UI toggle. Back occupies
the left side of this same bar. Settings uses the same Home row style as the
other sections and opens the existing configuration route. The former Tools
route also opens Settings.
Configuration → App view switches the account preference while keeping saved records
and unfinished drafts. Clients and worklogs use full-page native forms and lists.
Clients places Add client at the far right of its page bar, with Filter clients
beside it. The filter dialog replaces the inline search field: name, phone and
email use case-insensitive substring matching, combined across filled fields.
Apply commits the filters, Cancel keeps the previous filters, and Clear filters
restores the complete list. Applied criteria remain visible above the list and
survive opening a client's details and returning.

Paid Talk/Stop stays in the app bar as a 48dp stateful toggle. Listening uses a
tonal microphone. Audio capture fills it with the primary color. Transcribing
and Thinking use an ellipsis, and Replying uses a filled speaker. Stopped or
typed-only input uses a crossed-out microphone. The wake phrase is visible
while the microphone waits for it. Accessibility announces the current phase,
microphone access, or capture pause.
One line below the app bar shows the microphone's current phase, a retry
instruction, or the assistant's task in progress. Assistant progress messages
have up to 32 characters on phones and up to 72 on tablets. Text ellipsizes when
the available width or Android text size requires it. Assistant progress clears
when the turn ends or the app view changes.
Manual navigation and assistant navigation open exactly the same task screens. There is no
assistant panel, popup, dock or action-hint overlay in this shell. Diagnostic
metrics, saved evidence and car forms remain inside the shell; conversations are
read or continued explicitly through Library. Editing and reading evidence protect
the current task from unsolicited navigation. The shared top-bar Pin UI toggle
adds explicit protection on every workspace; its checked state and Unpin UI label
make the state accessible. Explicit user navigation still takes precedence. No
page renders a separate Stay here widget.

The existing semantic colors, system typography, shared task actions, outlined
fields, light/dark themes and compact car roster remain the native visual system.
Workbench links use flat full-width rows with a title, supporting text and a
trailing arrow. Home has no greeting, active-job list or New job action; Worklog
owns job creation and review. Each task page has its own title and actions.
Record lists use 88dp outlined cards at default text size. Card height grows
with Android text scaling. The shared workspace bar places the filter directly
to the left of the microphone. Filter changes apply explicitly and cancellation
keeps the current list filter.

When users can create a record from a list, the first card uses the same dimensions
and has a centered plus. It opens the existing form or Android file picker.
Returning before the create action leaves the list free of unsaved records.
Existing drafts remain available according to the form's draft rules.
Delete and remove actions use visible text inside the selected record and in its
confirmation. Explain their effects before changing saved data. Saved readings
are collected in Diagnostics, and offline packages are downloaded from Car knowledge.

Worklog cards show the assigned car and client when available, the status and
the work-entry count. A card opens the job and its pencil opens the editor.
The arrow in the shared top bar goes up one level in the task hierarchy.
Android Back returns to the previous screen and dismisses the keyboard or a
dialog first when one is open. For example, from the shared camera settings
opened via Capture media, the toolbar goes to Settings and Android Back
returns to Capture media. Both controls preserve saved drafts.
Configuration owns app preferences and local voice activation; Diagnostics has
one metrics entry and links only to diagnostic work, without a car picker on its
landing page. Permission, camera, upload
and evidence explanations remain where they support a decision. VIN image import
goes directly to Android’s picker, then the
existing explicit character review; no Paste or Dictate action appears in the car
form. See
`docs/design/workbench.md`.
