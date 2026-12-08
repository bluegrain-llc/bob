# Retained emissions faults and readiness

`diagnostics.phone_analysis(capture_id,event_index,message_offset)` exposes
Service03 stored, Service07 pending, Service0A permanent faults and Service01
PID01 readiness from an authenticated owner's retained phone event. AI dialog
and `/v1/tools` use the same native operation. Owners supply only the capture
ID and exact event/page; owner and payload injection are rejected. Original
receipts stay `raw_pending_decode`; analysis neither connects to a vehicle nor
clears faults, writes commands or saves derived observations.

Every reply keeps its full CAN ID or three-byte legacy header, original payload
and raw frames. CAN fault replies require the exact count and two-byte code
length; counted `0000`, truncation and excess application bytes are decode
issues. `complete_list_in_this_application_reply` describes that single
application reply only. `complete_vehicle_fault_inventory` is always false.
Duplicate replies and partial same-address streams keep
`same_address_stream_complete=false`. Legacy03/07 replies retain three slots,
including empty slots, without total count, ordering or completeness proof;
their stream completeness stays false. Legacy0A is `layout_not_reviewed`.
Legacy checksum bytes remain visible and unchecked. Codes identify reported
faults, never failed parts or a repair recommendation.

PID01 exposes MIL, reported emissions DTC count and spark/compression layout.
Each named monitor independently distinguishes `not_supported`, `incomplete`
and `complete`; unsupported completion is null. Unnamed positions retain raw
support/incomplete bits as `uninterpreted_bit_position`. The separate `support`
field checks an earlier PID00 reply from the same full address and protocol;
missing, ambiguous or contradictory support evidence stays explicit and does
not erase an observed PID01 candidate. No monitor, fault count, empty reply,
NO DATA, negative, pending or malformed result establishes vehicle health,
inspection eligibility, a recent code clear, installed fitment or complete
module coverage. NRC78 is `response_pending` on the native row; the reviewed
PID01 interpretation retains its original `negative_response` status and NRC.

Fault layout source hashes and licenses come from
[emission-fault-reviews.json](../diagnostics/emission-fault-reviews.json).
PID01 reuses the reviewed [standard_obd.py](../diagnostics/standard_obd.py)
interpretation; [readiness-reviews.json](../diagnostics/readiness-reviews.json)
pins its original python-OBD layout/label files and license. Scapy's disagreeing
PID01 layout is explicitly unused. Runtime audits recheck bounded regular
source files after owner/raw-integrity verification. Missing or changed
required sources fail closed while the original capture remains saved.
Faults require the full retained emission-fault prerequisites, including the
external hash-identified SAE APR2002 PDF. The public priority pack deliberately
does not distribute that PDF and is insufficient for native fault analysis.
PID01 requires the listed python-OBD originals and license. An explicit public-pack
test verifies both unavailable fault sources and successful PID01 execution
with the licensed files already present in that pack. Existing
[attribution](../diagnostics/NOTICE-CAN-Monitor-Sources.txt) applies; no copyrighted
PDF, image or copied source prose is added.

Generated Python/native parity vectors exercise all nine classic protocols,
all named and unnamed monitor positions, support/completion polarity, MIL/count,
CAN count errors, code families, duplicates, legacy fragments/0A, mixed ECUs,
partial streams and no-data/negative/pending outcomes. The explicit retained
source HTTP test exercises the actual AI and helper routes, an independently
authenticated second owner, source removal/corruption and raw corruption:

```sh
GARAGEAID_TEST_CATALOG=/path/to/full-retained-obd-catalog cargo test --manifest-path backend/Cargo.toml --test pipeline fault_readiness_authenticated -- --ignored --nocapture
```

These are retained-source and generated/simulator preparation checks. Later live
user connections and problem reports supply physical validation. No physical
connection is required to complete this preparation.
