# Retained standard identity interpretation

`diagnostics.phone_analysis(capture_id,event_index,message_offset)` interprets
retained phone Service09 InfoTypes01–06 in its `standard_identity` result.
`diagnostic_capture_identity(capture_id,event_index)` provides the corresponding
owner-scoped helper operation. Both require the configured authenticated owner,
recheck the original capture hash before accessing source files, and retain
simulator/unverified origin and independent user model/year claims. The helper
also reads phone snapshots before any separate observation-index import.

The decoder uses full CAN response IDs or all three legacy header bytes; the
last header byte alone never identifies a stream. Reviewed classic CAN layouts
use one data-item count and fixed widths17/16/4 for VIN/CALID/CVN. Legacy replies
use sequence1..N and four data bytes. Only a single earlier same-header/protocol
count event can establish N. VIN requires five frames and three initial zero
fill bytes; CALID requires four frames per16-byte record; CVN requires one
frame per4-byte value. Counts, duplicates, gaps, malformed blocks, negative
replies and incomplete streams remain explicit. Complete legacy frames may
arrive out of sequence; assembly reports both the original order and the
`sequence_reordered` flag. Legacy checksums remain retained and unchecked.
Identity frames are assembled within one event, never across read attempts.
An ELM prompt terminates the exchange: any non-whitespace bytes after it hold
the whole event as a parse error, with the original retained text available.
Separate earlier count replies from other complete headers do not create
ambiguity for this ECU. An earlier count event that cannot be parsed or
attributed remains explicit and holds count validation.

VIN syntax and the US modulo11 check-digit calculation are separate outcomes;
neither establishes manufacturer, model year, engine or installed controller.
CALID preserves case/spaces and raw16-byte fields, removing trailing NULs only
for display. Nonprintable/empty IDs stay raw. CVNs preserve all four bytes,
including zeros; they are opaque and supply no software-authenticity verdict.
CALID/CVN positions from different replies are never implicitly paired.
`identity_relationships` describes identical identifiers shared by responding
ECUs and conflicting syntax-valid VINs within this event. It selects no ECU.

Exact observed printable CALIDs can narrow the eight independently reviewed
configuration rows in Toyota T-SB-0247-12 Rev1. Matching searches all rows before
comparing the owner's dataset/year claims; a claim cannot hide a contradictory
source match. Results distinguish missing identity, unknown source IDs, shared
candidates, incompatible intersections and a single unverified candidate.
Each response includes the bulletin PDF hash, review hash and revision. The
bulletin's old/new IDs are historical references, never update instructions.
This limited matcher does not establish other manufacturers' CALID coverage.

The reviewed source facts and attribution live in
[standard-identity-reviews.json](../diagnostics/standard-identity-reviews.json).
Runtime integrity checks cover its pinned Scapy/python-OBD originals and
licenses; CALID matching additionally checks the original Toyota PDF. Missing or
corrupt optional Toyota evidence holds source enrichment explicitly while
preserving independently decoded identity observations. Fresh public priority
packs contain the licensed Scapy identity files; the copyrighted Toyota PDF
remains an external optional input. The
hash-identified SAE APR2002 PDF remains external: reviewed pages29–34,54–55,
94–95 supplied independent wire facts, with generated vectors derived from
those facts. The PDF, scans and prose are not bundled. Existing
[attribution](../diagnostics/NOTICE-CAN-Monitor-Sources.txt) continues to apply.
The VIN transcription calculation cites the official
[49CFR565,2024edition](https://www.govinfo.gov/content/pkg/CFR-2024-title49-vol6/xhtml/CFR-2024-title49-vol6-part565.html).

Firmware fingerprints remain a separate evidence class: opendbc source versions
are query-specific application bytes after an expected prefix has been removed.
A decoded standard identity is not silently converted to those bytes. Toyota
VIN11 source hints remain an explicit separate source matcher; they do not
establish fitment. These tools neither select an individual vehicle nor fill
any engine/transmission/ECU/metric binding. They perform no connection, polling,
write, flash or persistent derived-observation save. Phone receipts remain
`raw_pending_decode`.

Generated vectors and default tests cover all nine protocols, source examples,
out-of-order/partial/duplicate/count/header failures, mixed ECU identity,
VIN syntax/check digit, padding, source matching, owner rejection, raw corruption
and source corruption. The opt-in native retained-source test also exercises
both tools against real pinned artifacts and the same saved phone snapshots:

```sh
GARAGEAID_TEST_CATALOG=/path/to/obd-catalog cargo test --manifest-path backend/Cargo.toml --lib retained_sources_authenticated_native_and_helper_identity -- --ignored
```

These are preparation/source and simulator checks. Live user connections and
consented problem reports remain the route for subsequent physical validation.
