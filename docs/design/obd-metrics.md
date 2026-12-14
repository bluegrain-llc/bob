# Native OBD metrics

Warm-up, Fuel & air, Electrical and the user's custom Metrics layouts are the
panels for live and retained measurements. Open one from **Diagnostics → Metrics**.
In Saved readings, select a record and then **Metrics** to use that same menu
with the selected record as its source. Compatible comparisons appear beside
the measurements in those panels.

Chat uses the same panel name, metric order and Current/Graph settings. Each
device family owns its regular Diagnostics presentation and its compact Chat
presentation. The arrow opens the same panel at the exact session and
selected time. Legacy selections resolve to existing panels; a measurement
outside the built-in panels needs a compatible custom layout.

Add metrics layout opens a page to name a layout and choose from the standard
OBD metrics decoded by GarageAid. Select available includes metrics advertised
by the ECU on the retained connection. Each layout is private to the account
and has its own metric order and display modes. The options beside its title
open Rename and Delete. A previously saved selection becomes My metrics.
Choose recording metrics and Add to recording explicitly change collection.

Each metric has one display toggle. Its icon shows the current mode and tapping
it switches between a value and a graph. The metric header puts the unit between
Help and the display toggle. Hold its arrangement handle and drag,
or tap the handle for Move up/down; equivalent accessibility actions are exposed.
Order and presentation persist per account. Focused Warm-up, Fuel & air and
Electrical pages arrange the same observations around a task, with an explicit
Add action for collecting their metrics.

The Metrics menu uses the same full-width `SettingRow` component as the
Diagnostics page. Recording comes first, followed by Warm-up, Fuel & air,
Electrical, saved layouts and Add metrics layout. Each row has
a leading icon, title, trailing arrow and separator, with an
80dp minimum height that grows for enlarged text. The Metrics landing page is
a category menu: it shows no metric values, graphs or sample cursor. Selecting
a type opens its readings on a separate view, and Back returns to the menu.
The selected type and menu survive activity recreation. Metrics opens Live,
with no Live/History selector; explicit saved-session links still open readings
directly. Tapping Recording opens a dedicated page. Opening the page does
not start acquisition.

Each metric keeps its dimensions at a given width, font scale and Current/Graph
presentation as readings arrive, disappear or are held. Units are always shown.
Status, source notes and metadata reserve space measured from their known
states. Regular graphs reserve their 136dp plotting area, range and time labels,
including with zero or one sample. Compact Chat graphs omit the time labels.
The question-mark button opens a popup with
the graph's legend, controls and interpretation. Empty plots show only the unit
and grid. A decoder hold is shown once above the readings. Changing the
presentation or available width can resize a widget deliberately.
Graph ranges omit sample counts. Metric details show the PID. The Help hint
identifies the source ECU for each metric or graph. Multiple responders keep
separate readings and graphs in regular and compact panels.

The Recording page uses the same row layout as the Metrics menu for its Start
and Stop control. The status is shown beneath the action and by the trailing icon.
Its accessible description distinguishes stopped, starting, connecting,
recording, reconnecting and stopping. Acquisition uses the
serialized foreground reader and notification. Recording continues when users
browse other metric pages. Return to Recording to stop. The metrics workspace has no
Read once or Start monitoring controls.

Live follows the active session or shows a retained snapshot when stopped.
Explicit links to a saved recording use that recording as the source for the panel menu.
The shared time cursor, graph selection and
sample details inspect the same time across widgets and update the retained
view used by the assistant. Inspecting freezes the page boundary while recording
continues; Latest resumes the current window. Earlier loads the preceding page.
Values use the most recent actual observation at or before the inspected sample,
with explicit timestamps. Missing values appear as a dash or a gap in the graph.
Panels omit unsupported measurements and label decoder holds.
Graphs use actual time coordinates, preserve gaps and separate ECU identities.
Historical availability never uses future support evidence.

Warm-up compares temperatures from the same ECU and lets you choose current
values or a graph. Each fuel-trim metric explains the meaning of its percentage
in Help. Electrical identifies voltage
as ECU-reported and does not claim battery-terminal voltage or battery health.
Vehicle identity is the session snapshot, including an unassigned vehicle.

The workspace inherits `DESIGN.md`: Material semantic colors in both themes,
system type and native controls. Phone widgets are flat rows with thin separators,
4dp vertical padding and 48dp actions. The grid adapts to larger windows; enlarged
text can stack navigation and cursor labels. A long metric name can shorten to
fit its row, with the full name available to accessibility services. No raster assets ship
with this extension; its icons are authored Android vectors.

Verification covers projection tests for historical values, gaps, ECU separation,
support segments and ordering, plus opt-in native instrumentation using labeled
simulator sessions and a local TCP adapter fixture. The fixture verifies no
adapter traffic before explicit Record, actual acquisition after Record and no
traffic after Stop, together with drag/menu ordering, persisted presentations,
selection, focused views, history and activity recreation. This does not replace
a physical Bluetooth/dongle check.

The regular-button and stable-size refinement passed six metrics model JVM tests,
debug build and lint, and five emulator tests: two standalone layout tests on
phone/light and tablet/dark configurations, plus the complete phone metrics flow
against the local TCP fixture. Layout assertions compare empty, single-sample,
populated, missing-value, source-warning, connection-loss and held historical
states for engine speed, fuel rail pressure and long-term fuel trim. They check
unchanged dimensions and fitting text at 280/400/720dp widths and 100/130/200%
text scales, in Current and Graph modes. The layout fixtures do not change an
account or acquire data. Local development captures and test logs are under
`artifacts/metrics-stable-layout/`; no physical-phone installation was performed
for this refinement.

The owner's Diagnostics-style correction reuses `SettingRow` directly for all
four metric types. Native checks confirm full-width rows, at least 80dp targets,
selected-state semantics and fitting labels at 100/130/200% text in light and
dark themes; the complete metrics flow also passes. Corrected native captures
are retained under `artifacts/metrics-diagnostics-rows/`. Diagnostics now labels
its connection destination **Adapter**.

The Metrics-menu refinement passes the six metrics model tests, debug app/test
builds and lint, plus the full native metrics flow on phone/light and a tablet-size
emulator in dark mode with 130% text. The flow checks the renamed Diagnostics
entry, no widgets on the menu (including after recreation and Back), explicit
category opening, recording start/stop and direct saved-session links. Live and
explicit saved-session navigation use separate saved UI state. Native captures
and logs are retained under `artifacts/metrics-menu-navigation/`; this change
was not installed on a physical phone.
