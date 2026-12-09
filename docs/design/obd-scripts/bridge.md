# Android transport bridge

Status: proposed; [design index](README.md).

## Capability boundary

The app owns OS permissions and connections. A script receives one opaque session
capability for an already authorized target. It cannot choose another physical
device, start pairing/permission dialogs or switch networks. Inventory follows
the existing consent and pending-action reconciliation rules.

| Capability | Operations and constraints |
| --- | --- |
| Classic SPP | Open/close selected address and supported service; read/write chunks |
| BLE GATT | Inspect selected device's services/properties; select service/characteristic UUIDs; supported MTU negotiation, notification/indication and write modes |
| Wi-Fi/TCP | Open selected adapter host/port on authorized network; no general HTTP, DNS discovery or internet socket API |
| USB serial | Configure already granted attachment/interface using compiled chip support; chunks and supported serial controls |
| Time/output | Monotonic timer, bounded diagnostic result, bounded log and operation completion |

Scripts choose UUIDs, initialization, adapter unlock messages and framing within
those primitives. Native code does **not** approve each individual OBD command
or hardcode each dongle language. Missing chip support, Android operations or
permissions require an app update. The BLE capabilities above extend today's
fixed CX implementation and need implementation/qualification.

## IPC contract

Messages carry protocol version, session ID, runtime generation, operation ID,
kind and bounded payload. Use explicit AIDL parcelables/enums; never deserialize
arbitrary classes or expose Java objects to scripts. Validate caller identity
against the bound isolated service, generation and exact target. An operation ID
does not authorize another attachment. See [Android IPC](https://developer.android.com/develop/background-work/services/aidl).

Binder threads validate/enqueue; one owner serializes connection I/O. Correlate
late/out-of-order completions by ID, discard stale generations and settle each
operation once. Record write acceptance separately from adapter acknowledgement.
Disconnect callbacks cannot authorize a new operation.

V1 limits: 4 KiB byte chunks, 32 KiB IPC messages, 32 queued events, 64 KiB per
diagnostic response and one command in flight. The native transport splits ATT
packets. Enforce read/write/timer deadlines and rolling byte/rate limits in the
broker. Stream larger supported responses within bounds; truncation is explicit,
never a complete reply.

Script results contain addressed diagnostic messages and source trace ranges.
Validate lengths, types, finite numbers, ECU/service association and result
schema before shared decoders use them. Preserve original wire bytes. Script
output alone is not proof of vehicle support or an actual ECU reply.

## Connection and cancellation

1. An explicit read uses existing authorization rules.
2. Resolve the saved target first, otherwise one unambiguous authorized candidate.
   Failure of a saved target does not select a different device automatically.
3. Pin package digest, host contract, target and runtime generation.
4. Open the connection; scripts identify/configure it through asynchronous events.
5. Shared services discover per-ECU support and read requested values/faults.
6. Stop, detach or cancellation revokes the capability, cancels timers, closes
   links and retains evidence. Late events cannot restart work.

Standard basic reads need no vehicle questionnaire. Ambiguous layouts, missing
consent and unsupported primitives have distinct recovery states. Retry an
initialization step only under an explicitly tested rule that excludes uncertain
effects. Never restart a script blindly after connection failure. Continuous
monitoring retains its existing user-visible reconnect contract, recording each
new session; finite reads do not gain automatic reconnects.

## Vehicle operations and privacy

Initial packages expose live values and stored/pending/permanent fault reads.
Review and wire assertions prohibit fault clearing, actuators, coding and flashing.
Future features need their own user-facing authorization design. Byte transport
does not itself grant consent for them; this is a content/release boundary, not
a native per-command allowlist.

Scripts receive no account tokens, AI keys, camera/microphone access, upload API
or arbitrary network capability. Keep bounded raw traces private. Shared fixtures
remove VIN, MAC, SSID, serial/customer/account identifiers while preserving
necessary byte/ECU structure. [Product rules](../onboarding.md#binding-product-rules)
continue to govern permission denial, fallback and non-replay behavior.
