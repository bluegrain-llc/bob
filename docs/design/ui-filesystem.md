# Assistant UI discovery

The assistant uses `app.ui` to discover and operate the native Android interface.
Its initial context contains only the current path, top-level directories and a
short discovery hint. The tool schema contains operations, not a copy of the UI.

Gemini Live receives a typed `app_ui` function. Operation and path are
required. The backend defaults unused discovery fields and validates the
operation before sending it to the phone. It requires a current revision and
actual edit value where the operation needs them. Invalid arguments produce a
function result so the assistant can recover within the same turn. If Gemini
batches UI calls, only the first is considered for execution. Each deferred
call receives a matching response instructing the assistant to continue with
fresh discovery. All providers use the same authenticated device receipts.
An unconfirmed UI action cannot receive a successful final confirmation. The
backend returns the native failure and preserves earlier accepted work. Gemini
speech after that failure is withheld until an action actually recovers, so an
invented spoken success cannot precede the corrected final text.

Pages are directories. Their discovery names use the native titles in the current
app view. Paths are stable addresses. Widget entries have a separate name,
description, type, enabled state and set of supported actions. Visible labels,
or accessibility labels for icon-only actions, supply the names. Descriptions
carry details such as a choice's explanatory text. For example, opening
`/cars` and choosing Add car reveals `/cars/editor`. Listing that directory
reveals the current fields and Save car button. Instance paths must be obtained
from discovery; the assistant must not construct them from labels.

## Operations

All calls use the same fields: `operation`, `path`, `query`, `search_by`, `cursor`,
`limit`, `revision`, `action`, and `value`. Unused strings are empty. `limit` is
1–50. Every response identifies the full target and current paths.

| Operation | Purpose |
| --- | --- |
| `list` | List direct children of a directory, with bounded pagination. |
| `read` | Inspect one directory, definition or current widget. |
| `search` | Find descendants by name, description, or both, using all query words. |
| `open` | Navigate to an ordinary page or an available dynamic entry. |
| `point` | Highlight a visible widget without changing or activating it. |
| `act` | Invoke a current native click, long click, text edit, slider change, scroll or named custom action. |

`point` and `act` require the revision returned by discovery. Opening dynamic
entries also requires that revision. Navigation, account changes, editable
values, control state and collection identity invalidate it. A handler consumes
the revision before execution, including uncertain failures. The existing durable
device-action receipt also prevents accepted work from being replayed during
provider fallback. Rediscover after an action and inspect its result before
claiming that a task completed. Every question must perform fresh discovery
before navigation or interaction. Historical UI tool receipts are excluded from
initial context. UI-capable turns allow at most 20 tool calls for revisioned form
editing; other domain actions retain their six-call limit.

Native merged Compose semantics provide the current widgets and their original
handlers, including dialogs and popup windows. Only the topmost owned native
window accepts tool actions. Disabled and offscreen controls cannot be activated.
Scrolling discovers lazy content, including on pages where executing changes
requires local consent. Password values are omitted. The app uses
build-time server credentials. The bridge points to setup consent, permissions,
uploads, destructive actions and other local confirmations for the user to
review on the phone.
The bridge does not accept these confirmations on their behalf. Explicit native
navigation links remain navigable. On a protected screen, a navigation request
must name its destination or the native action that leads there. Back follows
the same rule. Opening a conversation always requires an explicit request.
Pin and unpin require a touch on the phone. The Adapter setup shortcut requires
an explicit setup request. Existing camera and diagnostic tools retain their
domain-specific consent and execution rules.

Personal discovery excludes Workshop-only pages and controls, including cached
widgets and source definitions under the shared Adapter path.

The generated source definition index makes controls with known labels
searchable before a page has been visited. Names determined by runtime content
appear in mounted discovery. Source entries have `type: definition`, `mounted: false` and an
`open_path`. They are references. Open the ordinary parent page and inspect its native controls.
Where the destination is a viewfinder or nested editor, use the parent’s
visible entry action. Shared definitions can be matched against the current page. Shared components have a shared definitions
directory. Newly introduced Compose source files must be classified by the index
generator. Custom interactions also need native semantics or explicit custom
actions to become operable; a source reference alone does not implement one.

## Dynamic OBD content

Cold search exposes candidate metric definitions with unknown availability.
Mounted metrics pages expose actual session and signal directories using the
same collections and callbacks as the visible screen. Signal identity includes
session, request and ECU; two ECUs responding to the same PID remain separate.
Context includes support and retained reading state. Inspecting or opening an
entry does not start acquisition. A changing read-only telemetry label does not
invalidate unrelated buttons, while changes to collection identity do.

## Visible feedback

Pointing and accepted UI actions draw a Material-color outline around the actual
widget. Two 1.1-second pulses expand and soften the outline while resolving the
widget bounds on each frame. The overlay does not intercept input and disappears
when the activity leaves the foreground. Android's disabled-animation setting
uses a static outline for the same duration. An accessibility announcement names
the target. Pointing does not click, focus an editable field or submit its form.

## Build and release checks

Run `python3 scripts/ui_catalog.py` after changing native UI source. Every APK
build verifies that the checked-in index matches the source. Python tests check
index regeneration, new-control discovery, source classification, route and
setting coverage, bounded initial context and the release service probe.

Android CI builds and runs JVM tests and lint, then exercises the real bridge in
an emulator: native navigation and form validation, field edits, pointing without
submission, new controls, stale revisions, disabled and private controls, local
review, name/description search, separate ECU traces, and every openable page and
setting in both app views. The backend suite verifies tool availability gates and
the Gemini live device-action round trip.

Before publishing Android artifacts, the release workflow requires the configured
authenticated backend to advertise protocol 1, `app.ui` and all six operations
at `/v1/ui`. Deploy the compatible backend first. Native runtime readiness is
verified for the active account. A failed startup probe gives a visible recovery
message. The next ordinary turn rechecks availability if needed. These checks prevent the covered
regressions; they do not establish that every future custom gesture or external
Android screen is automatically operable.
