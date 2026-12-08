# Reviewed native OBD observations

From **OBD-II adapters → Review problem reports**, submit a private report for a
saved capture, then open **Reviewed analysis history**. Select an exact event and
reported ECU (leave blank to retain no selected numerical values), analyze the
saved event and inspect the full private review. No adapter command is sent.
Confirm **I agree — save this reviewed revision privately** to retain it. This
sends the exact review hash and your separately displayed origin/outcome/note.
The underlying capture keeps its immutable `raw_pending_decode` receipt.

Each revision contains the raw capture SHA and event/page selection, selected ECU,
compiled decoder and review fingerprints, full source-attributed interpretation,
separate numerical candidates, selected values and support evidence. Unsupported,
ambiguous, source-null and missing replies retain their original statuses; they
are never saved as zero or silently selected. Fault/readiness and identity
observations remain in the full analysis with their original source and scope.
Reported ECU addresses, supplied vehicle/installation labels, evidence origin and
user outcomes remain claims. `trusted_outcomes` is empty and `physical_validation`
is false: neither a reviewed calculation nor a user's “worked” report establishes
trusted physical evidence, installed identity or general vehicle compatibility.

**Look up saved revisions** lists this capture's history. Inspect/export a specific
revision to see its raw evidence and later outcomes. A subsequent analysis appends
a new revision with the previous revision ID; it never rewrites the old result.
The server rechecks raw/source integrity and the exact review hash when saving.
If sources changed or another revision was saved first, dismiss the stale pending
retry, refresh and review again. A lost response can be retried with the same ID
and exact content even if current decoder sources are now missing. Pending saves
are retained in account-scoped local storage before transmission. Unreadable
pending records show a recovery message and block new saves until explicit
dismissal; history remains accessible and no request is silently replayed.

A revision's private export also offers **Append a later outcome / correction**.
This explicit action links the origin, result and note to that exact revision,
capture and review hash, without requiring current decoder sources. Outcomes are
append-only unverified user claims; live reports and simulator claims stay
separate. Pending outcome retries retain their exact IDs. Existing problem report
submissions and their independent outcomes remain available for the same raw
capture, including discovery-only captures with no analyzable event.

`diagnostics.query` operation `obd_observations` is read-only. Empty query lists
recent revision summaries; an exact capture SHA lists its revisions; an exact
revision UUID returns its saved interpretation, hash-checked original capture and
later outcomes. Owner identity comes from server authentication. Optional
dataset/year filters refer to supplied vehicle claims. AI cannot save or confirm
an observation or outcome.

The authenticated HTTP interface provides:

- `POST /v1/diagnostics/observations/review`: capture/event/page/ECU selection.
- `POST /v1/diagnostics/observations`: explicit consent, review SHA, revision UUID,
  expected parent UUID and separate user claims.
- `GET /v1/diagnostics/captures/{capture_sha}/observations`: capture history.
- `GET /v1/diagnostics/observations/{revision_uuid}` and `/export`: private detail.
- `POST /v1/diagnostics/observations/{revision_uuid}/outcomes`: consented later claim.

Save/outcome requests are bounded at 4 KiB, stored reviews at 1 MiB, and each
capture allows 100 derived revisions with 100 later outcomes per revision.
Stored outcome documents are checked against the same 8 KiB bound before insert,
during exact retries and on reads, including escaped note text.
Private exports include raw replies, identifiers and free text. The separate
share button requires explicit user action after preview; it does not apply the
redaction used by existing problem-report shared exports.

Preparation uses retained source originals and generated/simulator checks.
Missing/changed source evidence blocks new interpretation, while historical
lookup/export still checks the immutable raw capture without needing current
source files. Existing licensed source requirements for Service01/02/09 and
fault/readiness analysis are unchanged. Physical validation remains evidence
from later live connections and reports; it is not a general preparation gate.
