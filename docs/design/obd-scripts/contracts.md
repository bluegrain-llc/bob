# Script and message contracts

Status: proposed v1; [design index](README.md). Implement versioned JSON schemas
and matching AIDL/Kotlin DTOs before script migration. The examples describe the
authoring API, not a currently available SDK.

## Lifecycle

Each connection creates a fresh module scope. The entry module exports exactly
four functions; the host rejects missing functions before opening a link:

```javascript
"use strict";
module.exports = {
  start: function (context, bridge) {},
  submit: function (request, bridge) {},
  onEvent: function (event, bridge) {},
  close: function (reason) {}
};
```

The host calls `start` once with session identity, selected transport, available
native capabilities and limits. A bounded bridge output marks initialization
ready or failed. Only then can the host call `submit`. One request is active at
a time; repeated live monitoring submits new requests sequentially. `onEvent`
receives queued transport/timer completions. Every turn returns synchronously;
its return value does not mean an operation completed. `close` is best effort,
has the same execution deadline, cannot start I/O and is never necessary for
native cleanup. No module/global state survives a connection.

## Plain-data boundary

The host supplies explicit native JS functions that validate/copy arguments;
it never passes a wrapped Java object. V1 bridge methods are:

| Function | Contract |
| --- | --- |
| `open(operationId, options)` | Selected target only; typed, transport-specific options |
| `write(operationId, bytes, timeoutMs)` | Array of integer bytes 0–255; asynchronous acceptance/completion |
| `read(operationId, maxBytes, timeoutMs)` | Bounded chunk; timeout and EOF are distinct |
| `configure(operationId, options)` | Versioned native BLE/serial controls; unsupported is explicit |
| `timer(operationId, delayMs)` | Monotonic completion; no wall-clock authority |
| `cancel(operationId)` | Idempotent; cannot undo an accepted write |
| `emit(result)` | Bounded readiness, diagnostic fragment, completion or failure |
| `log(level, message)` | Redacted, rate/length bounded local diagnostics |

All methods enqueue and return; validation errors throw immediately without I/O.
The host rejects ID reuse within a generation. Read and write can have separate
pending operations, but only one diagnostic command may be in flight. Bound
timers and total pending operations to the queue limit in [the bridge](bridge.md).
The broker assigns trace offsets; a script cannot create native evidence records.

Every IPC envelope has `schema`, `session_id`, `generation`, `operation_id`,
`kind` and a kind-specific `payload`. IDs are bounded opaque strings, not object
references. AIDL uses typed unions/parcelables rather than unvalidated arbitrary
JSON. JS numbers represent only finite, bounded integers at this boundary; raw
bytes are copied arrays. Reject unknown fields/kinds and lengths before enqueue.
Monotonic deadlines are broker-owned and cannot be extended beyond host limits.

Transport results distinguish queued, write-accepted, completed, EOF, timeout,
cancelled and failed. Write acceptance is not an ECU acknowledgement. A timeout
after acceptance retains that fact; no retry is implied. After generation
revocation, the host suppresses all further script execution/results.

## Diagnostic requests and results

Native diagnostic services create requests with `request_id`, addressed ECU
routes, service/request bytes, response limit and deadline. Scripts translate
adapter commands and framing; they do not supply arbitrary app actions or change
the requested diagnostic operation. Native code retains standard value/fault
decoding and per-ECU support rules.

Each emitted diagnostic fragment includes `request_id`, protocol, ECU route,
response bytes, trace ranges and completeness. The broker verifies trace ranges
belong to that session and retained wire input; parsers validate framing/service
association. A script-selected range alone is not semantic proof. A request ends
once with `complete`, `partial`, `unsupported`, `cancelled` or `failed`; partial
data cannot be reported as a complete empty fault list.

Stable error codes include `permission_required`, `target_ambiguous`,
`target_unavailable`, `unsupported_capability`, `unrecognized_adapter`,
`transport_failed`, `timeout`, `malformed_reply`, `script_failed`,
`package_unavailable`, `interrupted` and `cancelled`. Include a bounded detail,
retry eligibility, write-acceptance state and evidence references. UI owns
translation/recovery wording; scripts cannot prompt for permissions or consent.

## Compatibility gate

Generate host/script validators from committed schema versions, with independent
invalid-input and golden-vector tests. Major versions change incompatible
semantics; minor additions require explicit capability negotiation. An unknown
required capability fails before opening the dongle. Native broker controls and
limits remain authoritative even when a downloaded script advertises otherwise.
