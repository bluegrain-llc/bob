# Named module source preparation

`diagnostics.module_reads` in the authenticated native helper and AI, and
`diagnostic_module_reads` in the local MCP, expose four separate cards:
transmission temperature, ABS/ESC, SRS and body/electrical. They interpret
supplied application replies. They do not connect to a vehicle or add enhanced
reads to Android acquisition. The existing phone acquisition remains the
bounded standard-emissions path.

The reviewed operations in `diagnostics/module-read-functions.json` are:

| Source configuration | Read | Exact source route | Prepared interpretation |
| --- | --- | --- | --- |
| opendbc HONDA_CIVIC transmission | `22F181` | `18DA1EF1` → `18DAF11E` | Opaque firmware bytes and exact selected source-example match |
| opendbc HONDA_CIVIC VSA | `22F181` | `18DA28F1` → `18DAF128` | Same identity contract, separate VSA example |
| opendbc HONDA_CIVIC SRS | `22F181` | `18DA53F1` → `18DAF153` | Same identity contract, separate SRS example |
| opendbc HONDA_CIVIC gateway | `22F181` | `18DAEFF1` → `18DAF1EF` | Gateway identity; does not establish BCM coverage |
| HondaSuite VCAN CANCVT, ABS, SRS and meter, separate Accord2015 simulator profiles | `1902FF` | `18DA1EF1`, `18DA28F1`, `18DA53F1`, `18DA60F1`, with corresponding `18DAF1xx` replies | Status-availability mask and integral four-byte DTC records; source role requires explicit discovery predicates |
| HondaSuite CANCVT simulator source | `222301` | `18DA1EF1` → `18DAF11E` | Exactly 36 data bytes; byte26 minus40 °C, after CANCVT discovery evidence |
| OBDb Explorer2015 source reply | `221E1C` | `7E0` → `7E8` | Signed big-endian16-bit transmission temperature divided by16 °C |
| OBDb Camry2015 source replies | `2103` | `7B0` → `7B8` | Four individual wheel speeds, byte×32/25 km/h |
| OBDb Camry2022 source replies | `221021` | `7C0` → `7C8` | Electrical B+ byte/10 V; source zero policy stays null |

The Civic source identities have no assigned model year. The shared pinned
Honda query is `22F181`, not `22F189`; its fingerprint examples omit the
`62F181` prefix but retain trailing null bytes. A selected example match does
not select a vehicle, engine or compatible metric. The Accord simulator,
HondaSuite discovery and OBDb model/year responses are independent source
configurations. Their shared addresses do not establish an installed fitment
join. Other named US cohort configurations remain unresolved; the cards do not
claim whole-cohort module coverage.

The opendbc query uses source bus/multiplexing variants. Its 29-bit CAN address
does not establish bitrate, connector routing, or generic ELM access. Protocol7
or9 is accepted for supplied identity bytes only after an explicitly supplied
route; HondaSuite VCAN preparation uses the source's protocol7, 29-bit500k CAN.
The selected OBDb routes accept observed 11-bit protocols6 or8 and do not infer
bitrate from the source year. Each card distinguishes conditional ELM headers,
receive filtering and ISO-TP flow control from raw CAN/J2534 or multi-bus routing
that may require extra hardware. Current Android profiles do not implement
these enhanced acquisitions. An adapter banner is not capability evidence.

The source read sequences contain no session transition. The actual current
ECU session prerequisite remains unestablished. Callers specify
`session_action="none"`; extended or programming actions are held as unreviewed.
There is no automatic session escalation, wakeup, security unlock, retry,
fault clearing, actuator operation, coding or flashing. Source functional
wakeup hypotheses do not establish a gateway-access procedure.

Both tools require nine fields: `operation`, `recipe_id`, `protocol`,
`transmit_id`, `response_ecu`, `session_action`, `application_response`,
`outcome`, `prerequisites`. For `cards`, the other eight fields are null. For
`decode`, select an exact returned recipe and supply every field; an empty
prerequisite list is explicit. Application hex has no whitespace, CAN header,
ISO-TP PCI or padding. Each discovery reply includes its own request, outcome,
application response, protocol and complete transmit/receive route. Missing,
duplicate, conflicting or other-route evidence cannot establish a role.
Negative, pending, security/session restriction, missing data, gateway,
wrong-route, wrong-protocol and partial replies retain separate states.
An empty complete DTC reply means only no matching records in this reply.
Raw manufacturer failure-type/status bytes and duplicate records are retained;
OEM descriptions and a healthy-vehicle verdict are absent.

Cards and decoded results include the exact compiled
`source_functions_sha256`. Numerical candidates, installed bindings, physical
outcomes and source-role evidence remain separate; `selected_value` and
`installed_binding` stay null. SRS numerical data and BCM-specific reads remain
unprepared. Physical validation is later consented evidence, not a preparation
gate.

`module-evidence/identity-review.json` records reviewed primary source hashes,
queries, discovery predicates, reuse limits and simulator reconstruction origins.
The tracked MIT source files are unexecuted evidence. Their immutable originals
contain three known factual comment errors: subaddressed frame payload counts,
a stale-data drain assertion and a fuzzy-matcher return description.
`module-evidence/errata.json` pins the exact original hashes, claim lines and
source-backed corrections. Both card and decode results expose these companion
corrections as `reference_errata`; build/version identity covers them.
HondaSuite OEM originals
remain owner-local and are not required to run these independently expressed
facts. The small OBDb selection retains CC-BY-SA attribution and licenses in
`module-evidence/metrics`; its upstream product-launch notice is retained in
`NOTICE-Named-Module-Facts.txt`.

The source-pack builder indexes the four cards through `diagnostics.query`
references and includes the tracked facts and native code in its immutable
version identity. It does not fetch or redistribute owner-local OEM originals.
`module-read-vectors.json` contains source/simulator positives and generated
negative/route/session/partial cases consumed by Python and native verification.
Run `python3 -m unittest diagnostics.test_module_reads` for the source checks.
Neither these checks nor the source examples establish a physical measurement.

For later consented reports, preserve the exact recipe, source-functions hash,
optional source-pack version, raw capture/event and claimed route. The private
report API records this bounded linkage and append-only outcomes as user
claims. See [private problem reports](obd-problem-reports.md) for the schema,
owner retrieval and retry behavior. Retrieval never changes the static cards
or promotes one vehicle result to make-wide support.
