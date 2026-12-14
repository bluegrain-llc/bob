# Shared OBD conversation views

Operate mode. Native Compose extends the existing GarageAid Material theme.

## Direction contract

THESIS: the mechanic and assistant refer to the same saved OBD evidence, even when
switching between conversation and a larger data view. OWN-WORLD: existing semantic
cobalt/neutral roles, native type and quiet rows; charts encode actual observations.
STORY: request a reading, inspect or expand it, ask a follow-up and return without
losing the session. FIRST VIEWPORT: the inline card uses the matching Metrics
title, shows the metric name, value, ECU and unit, and has one arrow
to open the full view. FORM: seed: none (pinned), “a graph, a table or ... a dongle UI
embedded ... in dialog” and “guided user to the UI keeping dialog/session going”.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish
review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Implemented architecture

The phone owns a serialized adapter reader, a separate connected-device foreground
service, an account-scoped SQLite telemetry store and native conversation views.
Read requests acquire one cycle; monitoring continues independently of voice and
navigation. A single active connection is reused. Connections are segmented after
loss and retried with capped backoff. The notification and the Recording page
cancel acquisition. Process death does not automatically restart monitoring.

The bundled, hash-checked OBDb source and existing review specify arithmetic for
the existing 24 standard Service01 metrics. Native decoding retains source-null,
source-review and unsupported states. Independent source arithmetic is tested on
the JVM. Neither encoding limits nor successful replies are health assessments.
Legacy checksums and installed vehicle/ECU identity remain unverified. No new
manufacturer decoder or vehicle-writing command is introduced.

Views retain the panel ID, source session, selected sequence, history page
and revision. AI discovers the existing built-in and custom panels and uses
their IDs. Legacy metric selections map to those same panels. Chat renders
each panel compactly for its device family and the arrow opens the regular
panel. Both use the panel's saved Current/Graph settings. Charts use actual
observation times and separate ECU series, with connection gaps. Earlier
pages remain available from local history.

Versioned `/v1/obd/sessions` endpoints retain owner-scoped sessions and immutable
sequence-addressed sample batches. Worker retries preserve sequence identities;
conflicting bodies cannot overwrite saved samples. Presentation metadata syncs
with its source session. When checked backend sources are available, the backend
parses the same full ECU reply, recomputes the value and compares the phone's value,
unit, status and decoder version. These checks are stored separately by sequence
and source revision; discrepancies appear in the UI and shared AI context. Missing
sources remain explicitly unverified. Arithmetic agreement does not verify physical
acquisition or vehicle identity. Reviewed diagnostic observation/outcome saves
retain their existing separate consent path.

## Verification boundaries

Instrumented tests use a local TCP adapter simulator, never a physical dongle:
background acquisition, forced disconnect/reconnect, no reads after Stop, native
graph/table/full-view navigation and activity recreation. Screenshot fixtures are
visibly marked Simulator data. Physical Bluetooth/BLE/USB behavior still requires
hardware validation. Backend and Android checks are recorded with the change.

The current native view is the standard-metric surface. Existing fault, identity,
readiness and freeze-frame workflows retain their separate finite capture/review
controls. This is not a claim of complete vehicle diagnostics.

## Shared AI evidence access

The compact conversation window retains up to 40 samples, with explicit truncation
and the full displayed window's decoder-mismatch state. The selected sample has
its own checks even when outside that tail. Raw adapter replies are excluded from
both the compact samples and selected-sample context; original captures retain
their separate reviewed upload path.

`obd.query` pages an exact account-scoped local session without changing the UI,
reading the vehicle or uploading. Its `next_before_seq` cursor remains stable as
new samples arrive. Each response identifies its inspected sequence window,
omitted samples, source checks and vehicle. The assistant must fetch missing
pages before making claims about a longer trend.

Repair comparison context includes both exact observations for the same pairs
shown in the native view, bounded to 12 pairs with explicit truncation. Decoder
disagreements hold comparisons; matching definitions do not establish matching
operating conditions or a repair improvement. The assistant can query both saved
sessions for additional evidence. A comparison across individual cars is rejected.

After an explicitly uploaded capture is interpreted, the focused capture/event
also retains a bounded projection of the displayed fault/readiness analysis,
including source, support and completeness gates. Pending or truncated analysis
must not become an invented result; existing diagnostic tools retrieve the exact
uploaded capture/event when more information is needed. Opening or asking about
a lens starts no upload.

`obd.present` reuses a saved view and can select a Metrics panel, evidence lens,
Owner/Mechanic detail, history window, selected sequence and same-car comparison
visit. `focus.panel_id` selects a built-in or custom panel advertised by the device
when `capabilities.obd_metric_panels` is true. Null focus fields preserve existing
choices. The older format field is accepted for client compatibility.
Zero `before_seq` returns to latest, zero `selected_seq` clears selection, and an
empty comparison ID clears the earlier visit. Invalid focus changes leave the
saved view intact. Open native views reload retained focus so assistant changes
appear without leaving the workspace. The new query and extended presentation
are gated by `capabilities.obd_evidence`; older clients keep their original tools.
