# Android OBD acquisition and problem reports

Software preparation for [epic #45](https://github.com/bluegrain-llc/bob/issues/45)
is complete at commit `53cbc88321ae0b3484357cfe91c621390d1f93b5`, audited on
2026-12-08. This is a native implementation backed by production-code simulator
and authenticated API tests. Physical adapters, vehicle compatibility and
Android permission/pairing/share dialogs remain unverified. The epic explicitly
accepts preparation with simulator checks and collects physical evidence later
through live connections and problem reports.

## Current phone workflow

1. Open **Devices → OBD-II adapters**, choose or add a car, and select the adapter
   profile. Car labels, model/year and reported ECU identities remain claims.
2. Select the endpoint/device and grant the contextual Android access. Permission
   approval alone starts no ECU read or upload. For USB, choose the documented
   UART rate; after detach, select the attachment and grant access again.
3. Choose **Discover ECUs**, then a complete response address. Discovery retains
   setup attempts without inventing an ECU selection or unconfirmed protocol.
4. Choose **Read and save**. The finite reader rechecks that address's support
   chain and conditionally requests the 24 reviewed standard quantities. The
   wire requests are functional reads; other ECU replies remain separate.
   Their support bitmaps are never combined to select a quantity's value.
5. Inspect progress and explicit unsupported, unknown, no-data, negative,
   pending or interrupted states. Cancellation and transport failures retain
   received reply prefixes and setup attempts in private phone storage. No
   automatic reconnect, fallback adapter or command replay occurs.
6. Choose **Send capture to GarageAid** for raw owner-scoped analysis, or
   **Review problem reports** to save a draft, inspect its full private payload
   and explicitly submit it. Drafts and pending outcomes survive failure or an
   uncertain server response; retry sends their original ID/content. Restore an
   internet route before submission if adapter Wi-Fi has no backend access.
7. Review report outcomes and exact applicability scope. A separate redacted
   export preview precedes Android sharing. See [report consent, recovery,
   versions and redaction](obd-problem-reports.md) for the complete contract.

Each read starts a fresh connection. A connection failure before any response
has no received reply to retain. Stored evidence is ELM text and UART reply
prefixes, not a binary wire capture; FTDI packet status bytes are transport
metadata. Malformed data is not joined into an invented valid reply.

## Prepared adapter profiles

| Profile | Implemented scope and limits |
| --- | --- |
| Wi-Fi/TCP | User-entered IPv4 endpoint and port for an ELM-compatible adapter; actual vehicle protocol is discovered. |
| Bluetooth Classic | Standard ELM Serial Port Profile, explicit paired/discovered device selection and Android pairing/access recovery. |
| OBDLink CX BLE | Named FFF0 service, FFF1 notifications/CCCD and acknowledged FFF2 writes; validates required capabilities. CAN and ISO/KWP only, with J1850 rejected. Arbitrary BLE layouts are unsupported. |
| FTDI USB serial | `0403:6001` and `0403:6015`, one vendor interface and a full-speed 64-byte bulk IN/OUT pair; 115200, 38400 or 9600 baud, 8N1, no flow control. Camera/composite interfaces and other bridges are excluded before access/open. |

TCP/SPP/USB accept discovered ELM protocol IDs 1–9 conditionally; CX accepts
3–9. A bridge VID/PID, name or ELM version does not establish OBD capability,
vehicle fitment or usable controller access. Each profile uses the same
[reader](../android/app/src/main/java/com/bluegrain/garageaid/ObdReader.kt),
[planner](../android/app/src/main/java/com/bluegrain/garageaid/ObdPlan.kt)
and [private capture path](../android/app/src/main/java/com/bluegrain/garageaid/ObdCaptureStore.kt).
Transport details and retained vendor/Android source
links are in the [diagnostic phone workflow](../diagnostics/README.md#android-wi-fitcp-standard-snapshot).

## Acceptance evidence

The audit traced the current phone controls through acquisition, private raw
storage, authenticated upload, helper lookup and report/outcome APIs, rather
than treating closed issue status as proof. The implementation PRs remain the
review and hosted-check records for their runtime changes.

| Work item | Implementation and current evidence |
| --- | --- |
| [#29](https://github.com/bluegrain-llc/bob/issues/29), [PR #65](https://github.com/bluegrain-llc/bob/pull/65) | `ObdReader`/`ObdPlan` preserve complete 11/29-bit CAN or three-byte legacy headers, per-address bitmap chains and 24 conditional quantities. `ObdReaderTest` covers separate ECUs, protocol changes, ambiguity, cancellation, timeout, reconnect and unfinished setup/discovery evidence. Native `phone_analysis` tests keep unselected ECU and unfinished events out of selected values. |
| [#30](https://github.com/bluegrain-llc/bob/issues/30), [PR #67](https://github.com/bluegrain-llc/bob/pull/67) | `ObdBluetooth`/`ObdTransport` share framing, finite reads and retention with TCP. `ObdClassicStreamTest` and `ObdBluetoothTest` cover fragmented streams, GATT subscription/write acknowledgements, missing/rejected callbacks, partial cancellation/disconnect, queue/error bounds and explicit reconnect. |
| [#31](https://github.com/bluegrain-llc/bob/issues/31), [PR #68](https://github.com/bluegrain-llc/bob/pull/68) | `ObdUsb`/`ObdUsbSerial` validate exact attachment/profile/endpoint geometry and isolate access from camera code. `ObdUsbTest` covers grant/denial/retry, timeout/cancel/detach cleanup, reattach, multiple matching bridges, packet/status ordering, cancellation publication and partial/short writes. |
| [#32](https://github.com/bluegrain-llc/bob/issues/32), [PR #69](https://github.com/bluegrain-llc/bob/pull/69) | `ObdReports` persists account-scoped reviewed drafts and retries; `problem_reports` links immutable hash-checked raw evidence to owner-scoped, append-only outcomes. `ObdReportTest`, Rust report suites and the authenticated `consented_problem_reports_are_owner_scoped_idempotent_and_available_to_helper` integration test cover recovery, owner isolation, version separation, corruption, scoped outcomes and allowlisted export. |

Captured raw text stays distinct from user-supplied origin, vehicle/ECU/adapter
claims, source/reader fingerprints and the server's submission-time decoder
fingerprint. Older captures have explicitly unrecorded provenance. Outcomes
append evidence for one report/capture/source/ECU scope; neither they nor a
successful simulator run establish model-wide or all-engine compatibility.
Helper `phone_captures`, `diagnostics.phone_analysis` and `problem_reports`
access remain authenticated and owner-scoped. Shared exports omit raw replies,
free text and identifying fields by allowlist.

The completion audit reran existing tests on the implementation commit:

```sh
android/gradlew -p android testDebugUnitTest \
  --tests 'com.bluegrain.garageaid.Obd*Test' --max-workers=2 --console=plain
cargo test --locked --manifest-path backend/Cargo.toml phone_
cargo test --locked --manifest-path backend/Cargo.toml problem_reports
python3 -m unittest diagnostics.test_captures diagnostics.test_coverage_cards
```

Results: 71 OBD JVM tests, 21 Rust tests and 26 Python tests passed. Two existing
prepared-source Rust tests remained ignored. This documentation audit adds no
runtime change or test. It does not claim live hardware/system-dialog coverage
or repeat every broader child-PR check.

## Remaining work outside this epic

This finite standard-read/report path is not continuous polling, arbitrary OEM
commands, a fault-clearing executor or a programming tool. Exact engine/ECU
bindings, additional modules, native identity/freeze-frame/fault interpretation,
derived observation history and source-pack expansion remain separate
[backlog work](obd-backlog.md). Unsupported bridges/BLE profiles and physical
findings must remain explicit instead of being inferred from a successful
connection or source inventory. The [2026-12-07 cutoff](obd-cutoff.md) preserves
the historical six-quantity preview and its old setup instructions.
