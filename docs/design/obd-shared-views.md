# Shared OBD conversation views

Operate mode. Native Compose extends the existing GarageAid Material theme.

## Direction contract

THESIS: the mechanic and assistant refer to the same saved OBD evidence, even when
switching between conversation and a larger data view. OWN-WORLD: existing semantic
cobalt/neutral roles, native type and quiet rows; charts encode actual observations.
STORY: request a reading, inspect or expand it, ask a follow-up and return without
losing the session. FIRST VIEWPORT: an inline OBD card identifies its acquisition
state, offers Expand and the three presentations, and names the metric, ECU, unit
and observation time. FORM: seed: none (pinned), “a graph, a table or ... a dongle UI
embedded ... in dialog” and “guided user to the UI keeping dialog/session going”.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish
review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Implemented architecture

The phone owns a serialized adapter reader, a separate connected-device foreground
service, an account-scoped SQLite telemetry store and native conversation views.
Read requests acquire one cycle; monitoring continues independently of voice and
navigation. A single active connection is reused. Connections are segmented after
loss and retried with capped backoff. Notification Stop and the inline Stop action
cancel acquisition. Process death does not automatically restart monitoring.

The bundled, hash-checked OBDb source and existing review specify arithmetic for
the existing 24 standard Service01 metrics. Native decoding retains source-null,
source-review and unsupported states. Independent source arithmetic is tested on
the JVM. Neither encoding limits nor successful replies are health assessments.
Legacy checksums and installed vehicle/ECU identity remain unverified. No new
manufacturer decoder or vehicle-writing command is introduced.

Views retain source session, format, requested metrics, selected sequence, history
page and revision. Conversation follow-ups include the focused view, selected
sample and a bounded recent data window. Charts use actual observation times and
separate ECU/metric series, with connection gaps, a table alternative and explicit
last-read age. Inline tables stay compact; Expand retains voice and Back returns
to the same conversation. Earlier pages remain available from local history.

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
