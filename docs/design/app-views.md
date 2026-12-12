# Personal and Workshop views

These are binding owner requirements. They supersede earlier descriptions of
Personal maintenance history in the workbench and UI-unification drafts.

Personal is for people working by themselves in their own garage. They may own
a couple of cars. Workshop is for a workshop working with many kinds of cars,
adapters and clients, and keeping a worklog. These are different task views,
not paid tiers or separate accounts.

| Capability | Personal | Workshop |
| --- | --- | --- |
| Cars | Own cars, including more than one | Cars worked on; optional client links |
| Clients | No client UI or client assignment | Client list, contact details and linked cars |
| Worklog | No worklog, jobs or renamed maintenance-history UI | Jobs and work entries, findings, parts, time and status |
| Adapter | The approved single Adapter flow | Adapters: register adapters once and switch between them |
| Diagnostics, saved readings, capture, library and settings | Available | Available |
| Manual controls and AI assistance | Same access rules | Same access rules |

## Workshop adapters

Diagnostics owns Adapter management in both views. Personal opens one Adapter
from Diagnostics. Workshop opens the Adapters registry at the same entry.
Register a named adapter using
the same supported Bluetooth, Bluetooth LE, Wi-Fi or USB connection flow. Keep
its connection type, exact Bluetooth identity or supported USB identity, and
valid endpoint or serial values. Values take effect directly; do not introduce
a review, unsaved-changes summary or Save/Apply connection step. Naming a new
registration identifies the adapter; it is not a connection-save workflow.

List registered adapters by name with their connection identity and a visible,
accessible indication of the selected adapter. Selecting one restores its
settings without re-entering them. An add action starts another registration;
opening a registration exposes its connection settings and vehicle-test entry.
Personal keeps the single Adapter screen without a registry or adapter switcher.
Keep its settings independent of Workshop selections.

Switching adapters does not scan, pair, request Android access, discover ECUs,
read a vehicle or upload evidence. Reobserve hardware access, require the exact
USB attachment after reconnecting, and invalidate test results and read plans
when the selected adapter changes. Bluetooth pairing and unresolved USB prompts
must never be replayed. Prevent adapter switching during a live recording or
active connection operation; provide a way to stop it first.

## Switching app views

Settings → App view changes the available tasks. Hide Workshop destinations
from Personal navigation, search and assistant navigation, including deep links.
Do not expose Worklog under the name Maintenance history. Switching views keeps
all saved cars, Workshop clients, jobs, work entries, adapter registrations,
media, readings, conversations and unfinished drafts. Returning to Workshop
restores its registrations and selection. View switching must not retarget a
running operation.

Phone and tablet apply the same app-view policy to ordinary navigation, saved
navigation state and AI requests. A view change discards prior UI discovery
and invalidates outstanding UI actions. Personal and Workshop keep separate
car-editor drafts. Saving a Personal car edit keeps its Workshop client link.

## Acceptance

- Personal shows its own cars and single Adapter flow, without Clients,
  Worklog, jobs, Maintenance history or an adapter registry.
- Workshop can register two differently configured adapters, restart the app,
  switch between them and use their retained settings without registering again.
- Switching adapter or view starts no hardware operation and cannot reuse a
  vehicle test from another adapter. Running operations keep their source.
- Switching to Personal hides Workshop-only tasks and leaves their data intact;
  switching back restores it.
