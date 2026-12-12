# GarageAid product rules

## UI copy — binding owner rule

Keep routine task screens focused on their content and actions. Do not add
redundant record counts, captions for a fixed default sort, explanatory footers
that repeat visible metadata, or a sentence merely to explain an obvious page
title. In list summaries, omit absent optional metadata instead of displaying
placeholders such as “Time not recorded”; keep available dates and times.
Do not add passive status-summary blocks such as “Adapter access / Needs
attention” or “Vehicle replies / Not tested this visit”, or generic notices
such as “Connection needs attention. Your saved settings are kept.” Show a
specific actionable problem at the relevant control or operation instead.
Preserve actionable errors, diagnostic unknown/incomplete states, source labels,
consent and consequences, and the required illustrated setup explanations.
See [DESIGN.md](DESIGN.md#ui-copy--binding-owner-rule).

## Adapter settings — binding owner rule

Adapter settings take effect when selected or entered as valid values. Do not
add an unsaved-connection state, change summary, connection review or separate
Save/Apply step. The Adapter overview contains connection settings and the
vehicle-test entry, without a “Read once / Save a snapshot on this phone” action.
OS consent, pairing, vehicle tests and reads remain separate explicit actions.
This rule does not remove the mandatory review in first-run onboarding.

## App views — binding owner rule

Read [docs/design/app-views.md](docs/design/app-views.md) before changing task
availability or adapter registration. Personal is for people working alone on
their own cars: no clients, worklog, jobs or renamed maintenance history.
Workshop has cars, clients, a worklog and reusable registered Adapters. Personal
keeps the single Adapter flow. Switching views preserves data.

## Setup and device behavior

Read [docs/design/onboarding.md](docs/design/onboarding.md) before changing setup,
voice providers, speech recognition, fallback, permissions or defaults. Its
**Binding product rules** are mandatory owner requirements, including:

- Gemini AI is the default; automatically fall back to Vosk when unavailable.
- Never ask for an AI/provider choice in initial configuration.
- Initial setup must be an illustrated assistant-led guide that explains every
  setting it establishes, with explicit consent and accessible local recovery.
- Use one shared camera setting for photos and video; never separate selectors.
- Persist the active camera for 120 seconds after last successful use; explicit
  user/AI selection takes precedence. Never tie expiry to dialog/wake lifecycle.
- Expose supported cameras and source-labeled inspection honestly to AI.
- Preserve progress and never replay accepted actions during provider fallback.
- Normal installs use baked-in server access; AI keys stay on the backend.
- Microphone, camera, selected USB device and Bluetooth access each use one
  stateful button: show verified status when possible, otherwise unknown, and
  open the relevant Android settings or consent screen from that same button.
  Never add separate Check/Allow/Settings access buttons. See
  [DESIGN.md](DESIGN.md#device-access--binding-owner-rule).

- Keep onboarding as its own illustrated assistant-led flow, separate from regular
  configuration and recovery UI. Shared components do not merge their pages.

Do not violate or weaken these rules without an explicit owner instruction.

## Native UI ownership — binding owner rule

Use the repo-local [garageaid-native-ui skill](.agents/skills/garageaid-native-ui/SKILL.md)
for UI changes and previews. `ui.phone` and `ui.tablet` own their screens, widgets,
navigation chrome, dialogs and illustrated onboarding. MainActivity selects the tablet
root at a smallest screen width of 600dp or more. Keep one APK and share data,
services, AI integration, accessibility semantics, test utilities and icon assets.

Mark Clients, client assignment, Worklog, jobs, work entries and registered
Adapters as `WORKSHOP_ONLY`. Apply the same policy to rendering, navigation,
restoration, and AI discovery and actions. Personal keeps the single Adapter
flow. Changing modes invalidates stale UI actions and preserves records, links,
adapter registrations and drafts.

Use Android captures for requested previews and publish them with the
[show-to-human skill](/home/dkropachev/.codex/skills/show-to-human/SKILL.md).
The native app and its assets are the source for UI work. Keep browser mockups,
browser-only assets, review files and their serving instructions out of the
repository. Verify both device families in both modes.
