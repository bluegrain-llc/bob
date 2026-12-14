# Saved readings

Diagnostics → Saved readings opens an account-private library of immutable
snapshots and retained metric recordings. Records follow a car and time hierarchy with native Material rows, dialogs and semantic colors.

The library groups records by local collection date, newest first, with original
car/year, reading type, useful reply/observation summary and collection state.
Unreadable capture files remain visible and are kept. The pending-capture alias
and upload/retry bookkeeping files are not additional records. Legacy captures
without a recorded completion state remain unknown.

The list omits record totals, a fixed-sort caption and the metadata-explanation
footer. Records without timestamps remain visible after dated records, without
a date heading or missing-time placeholder; available dates and times stay.
Follow the [binding UI copy rule](../../DESIGN.md#ui-copy--binding-owner-rule).

Filter combines car, reading type, Today/Last 7 days/Any time and collection
state. Apply commits a draft, Cancel keeps the previous criteria and Clear
restores the full list. Criteria and list position survive record inspection.
No current-car picker or acquisition control appears in this workspace.

Each record carries its original car, collection time and ECU context through
fault evidence, freeze frames, readiness, Metrics panels, comparisons, coverage and
running costs. Original replies can be expanded. Unknown values and incomplete
replies never establish zero faults, completed monitors or zero cost. Simulator
observations are labeled. Metrics opens the same built-in and custom panels
with the selected record as their source. Recording windows are bounded to 600 retained
samples, with earlier/latest navigation; decoder disagreements hold values.

Comparisons require an earlier record of the same type and original car.
Unassigned records are not paired automatically. Decoded request, ECU, protocol,
decoder version and units must match; differing operating conditions prevent a
numerical difference from establishing repair improvement. Compatible pairs
appear with the corresponding measurements in the same Metrics panels.

Browsing never starts collection, opens an adapter or uploads evidence. Sending
one selected snapshot requires explicit confirmation identifying the car,
adapter and raw-reply data. An uncertain upload is checked by its durable ID
before another explicit attempt; opening another record cannot replace the
selected evidence with the latest capture. Server interpretation remains an
explicit action after upload.

The record summary has a trash action for explicit local deletion. Confirmation
identifies the original car, available collection time, type and source, and
states that server copies remain. Cancel changes nothing. A recording must be
stopped first. Deleting a snapshot removes its file, AtomicFile backups and its
pending alias if selected; upload receipts remain available for reconciliation.
Deleting a recording transactionally removes its samples, checks and saved
views. An account-scoped local tombstone prevents sync from restoring it.
Success returns to the existing filtered list; failure keeps the record open
with an actionable error. Browsing and provider fallback never confirm deletion.

Telemetry schema 6 adds local deletion tombstones without changing retained
sample documents. Device fixtures use isolated accounts on an emulator and check
that browsing preserves all four original capture documents, creates no
sessions and sends no backend or adapter traffic. JVM checks cover identity,
time, state, filtering, fault completeness, source separation and comparisons.
Physical vehicle/adapter operation and full TalkBack conformance are outside
these software checks.
