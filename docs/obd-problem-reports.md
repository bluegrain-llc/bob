# Private OBD problem reports

A saved capture can become a reviewed problem report from **OBD-II adapters →
Review problem reports**. Saving a draft performs no network request. The guide
explains what a private submission contains and offers the full JSON payload:
raw replies and setup attempts, car/model/year and adapter claims, selected ECU
and protocol, failure context, user notes and version fingerprints. Raw replies
can contain a VIN or other identifiers. Submission goes to the authenticated
GarageAid account, not to a public issue tracker. Sharing is a separate action.

Reports work with successful, no-data, interrupted and discovery-only captures.
Drafts are immutable and account-scoped in private phone storage. Closing the
dialog, losing connectivity or losing the server response retains the draft.
Explicit retry sends the same ID and content; the backend accepts an identical
retry and rejects reuse with changed content. Local report pages keep older
saved drafts reachable. Capture retention and report submission never run a
new adapter read or replay accepted commands.

**Investigate connection** opens the same review from a failed vehicle test or
unidentified adapter in setup. A failure before the first exchange can include
the adapter descriptor and access state. **Investigate this metric** opens the
review from the displayed metric, ECU and time window, including saved
recordings. The assistant can open that same review. Any further collection uses
the existing vehicle test or recording controls on the phone. Investigations
work with an unassigned vehicle in Personal and with the selected adapter in
Workshop.

An investigation includes the target, immutable evidence digest, and the
original reader, definition and bridge fingerprints when they were recorded.
The report presents a finding and a next action. Findings distinguish an
omitted request, an ECU support reply that omitted the metric, a missing or
invalid ECU reply, and a decoder failure. A support bit or value applies to the
reported session. Any script-produced reply is checked against the saved wire
bytes before it contributes to the finding.

`GET /v1/diagnostics/reports/{id}/investigation` returns that report's case,
finding and private trial availability. The helper reads the case through
`problem_reports`. The owner and original installation can download the exact
available trial at `GET /v1/diagnostics/reports/{id}/trial?installation_id=…`.
The qualification app can download while online and test after joining an
offline dongle network. **Test fix** describes the comparison before it runs.
The comparison retains interrupted evidence locally. **Send comparison result**
appends the outcome and trial fingerprint to that private report on consent.
**Use this fix on this adapter** requires a successful comparison of those
exact bytes. **Revert** restores stable behavior on the next connection.

The phone fingerprints the acquisition implementation and standard source-review
file when it saves a new capture. The report separately records the reporter's
current version. Older captures explicitly have unrecorded capture provenance;
a current reporter does not establish a historical reader version. The server
records its compiled standard-analysis implementation/source-review fingerprints
at submission, without claiming that it decoded the raw evidence. Source-review
content retains the pinned source revisions and hashes. All phone-supplied
fingerprints and descriptions remain claims; hashes do not authenticate hardware.

The server keeps owner-keyed reports and append-only outcomes, linked to the
hash-checked immutable raw capture. A user can record worked, failed,
inconclusive or correction outcomes with a private note. Outcomes update only
that report's exact capture, source versions, ECU/protocol and claimed
configuration applicability evidence. They never rewrite a source definition,
mark a whole model/engine compatible, establish physical validation or produce
a healthy-vehicle verdict. Live-user, simulator and unknown origins remain
separate claims. Pending outcome content is saved before sending; explicit
retry preserves its ID and original content. Recorded outcomes and their scope
can be reviewed from the phone or read through the authenticated helper.

`diagnostics.query` operation `problem_reports` lists ten compact owner-scoped
summaries with an empty query. An exact report UUID returns the report, checked
raw capture, outcomes and scoped applicability. Optional dataset/year filters
remain exact supplied claims. The tool cannot submit or modify a report. The
private HTTP interface uses `/v1/diagnostics/reports`, `/{id}`, `/{id}/outcomes`
and `/{id}/export`. Report bodies are bounded at 320 KiB and outcomes at 4 KiB;
each report allows at most 100 outcome revisions. Raw captures keep their
existing 256 KiB/64-event bounds. Local phone report pages contain 20 drafts.

The private HTTP report interface also accepts operation `module_read` with a
`claims.module_function` object. It contains `recipe_id`, the exact
`source_functions_sha256` returned by `diagnostics.module_reads`, optional
`source_pack_version` (a 64-character lowercase hash or null), `event_index`,
`protocol`, `transmit_id`, `response_ecu` and `session_action`. The selected event
index must exist in that report's immutable capture. Its raw receipt hash,
source version claims and later outcomes remain linked to this one private
report. Source hashes and routes are reporter claims; they do not authenticate
the car, prove a module role or establish physical validation. Historical source
hashes remain retained without being promoted to the current source revision.

This report-only storage path accepts the selected compiled recipe's exact
read request and discovery requests, in addition to the existing standard read
requests. It does not accept arbitrary identifiers, clear/security/control
requests, send commands or extend the phone's acquisition driver. The ordinary
phone capture-upload gate remains unchanged. Saved reports and exact retries
remain readable independently of later recipe availability. The helper can read
this context and its append-only outcomes through `problem_reports`; it cannot
submit a report or outcome. The phone's current report form does not construct
this enhanced context. The redacted shared export omits the entire context,
including recipe IDs, routes and source hashes.

**Prepare redacted shared export** obtains and previews a strict allowlisted
summary. It includes only counts, fixed origin/operation/outcome categories and
an interrupted flag, with explicit uncertainty. It omits raw bytes, notes, all
free text, model/adapter labels, timestamps, car/report/owner IDs, capture hashes
and version fingerprints. This deliberately avoids trying to recognize every
VIN, serial or personal identifier in raw data. The separate Android share
button opens the system chooser with only that preview. The private original
and pending records remain saved.

Automated verification covers failure/cancellation/retry persistence, strict
schema and size checks, no-data/discovery-only reports, owner isolation,
idempotence/conflicts, raw/report/outcome corruption, source-version separation,
helper/HTTP parity, append-only scoped outcomes and allowlisted export. Physical
vehicle reporting and Android system share UI remain later live validation;
simulator preparation does not establish hardware compatibility.
