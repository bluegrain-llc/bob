# Native OBD metrics

The native metrics workspace opens from **OBD metrics** in navigation, Devices,
or **Metrics** on a saved OBD conversation view. The browser flow in
`design/obd-metrics/` remains a prototype.

Selected metrics is an account-private ordered dashboard. Choose metrics opens
the 24 standard OBD metrics currently decoded by GarageAid; a vehicle may support
only a subset. Availability comes from retained PID support responses for that
connection and ECU. It is not an exhaustive list of manufacturer-specific signals
or a fresh adapter probe. Apply explicitly updates active collection. Merely
opening a page, changing its presentation or reordering it never starts a read.

Each metric has Current and Graph controls. Hold its arrangement handle and drag,
or tap the handle for Move up/down; equivalent accessibility actions are exposed.
Order and presentation persist per account. Focused Warm-up, Fuel & air and
Electrical pages arrange the same observations around a task, with an explicit
Add action for collecting their metrics.

The app bar has one persistent recording toggle: circle to start, square to stop.
Its accessible description and the status line distinguish stopped, starting,
connecting, recording, reconnecting and stopping. Acquisition uses the existing
serialized foreground reader and notification. Recording can continue while
inspecting history; Stop remains available. The metrics workspace has no Read
once or Start monitoring controls.

Live follows the active session or shows a retained snapshot when stopped.
History selects a saved session. The shared time cursor, graph selection and
sample details inspect the same time across widgets and update the retained
view used by the assistant. Inspecting freezes the page boundary while recording
continues; Latest resumes the current window. Earlier loads the preceding page.
Values use the most recent actual observation at or before the inspected sample,
with explicit timestamps. Missing, unsupported and held readings remain explicit.
Graphs use actual time coordinates, preserve gaps and separate ECU identities.
Historical availability never uses future support evidence.

Warm-up compares temperatures from the same ECU. Fuel trim uses a labeled zero
reference and scale without invented health bands. Electrical identifies voltage
as ECU-reported and does not claim battery-terminal voltage or battery health.
Vehicle identity is the session snapshot, including an unassigned vehicle.

The workspace inherits `DESIGN.md`: Material semantic colors in both themes,
system type and native controls. Phone widgets are flat rows with thin separators,
4dp vertical padding and 48dp actions. The grid adapts to larger windows; enlarged
text stacks navigation, cursor labels and widget controls. No raster assets ship
with this extension; its icons are authored Android vectors.

Verification covers projection tests for historical values, gaps, ECU separation,
support segments and ordering, plus opt-in native instrumentation using labeled
simulator sessions and a local TCP adapter fixture. The fixture verifies no
adapter traffic before explicit Record, actual acquisition after Record and no
traffic after Stop, together with drag/menu ordering, persisted presentations,
selection, focused views, history and activity recreation. This does not replace
a physical Bluetooth/dongle check.
