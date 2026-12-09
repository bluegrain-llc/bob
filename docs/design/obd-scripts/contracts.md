# Script and message contracts

Status: implemented bridge 1.0. Shared core sources and executable fixtures are authoritative. Any new required primitive needs capability/version negotiation and an app upgrade.

```javascript
"use strict";
module.exports = {
  start: function (context, bridge) {},
  submit: function (request, bridge) {},
  onEvent: function (event, bridge) {},
  close: function (reason) {}
};
```

Modules run before physical device access. `start` receives transport, capabilities, bridge version and limits. It starts the selected connection and emits `ready` with protocol and canonical discovery text. `submit` receives `{request_id, command, timeout_ms}` from native diagnostics. `onEvent` receives `{operation_id,status,bytes?,services?}`. Methods return synchronously after queuing one action. There is no Promise scheduler. Native cleanup never depends on `close` executing.

| Operation | Android v1 support |
| --- | --- |
| `open(id,{})` | Exactly one already selected target; returns BLE inventory when applicable |
| `configure(id,options)` | BLE UUIDs, notification/indication, acknowledged/unacknowledged writes and supported MTU |
| `write(id,bytes,timeoutMs)` | 1–4096 integer bytes; timeout 1–8000 ms |
| `read(id,maxBytes,timeoutMs)` | Bounded bytes; EOF, failure and timeout stay distinct |
| `timer(id,delayMs)` | Monotonic 1–8000 ms |
| `emit(result)` | One bounded readiness, complete or failure result |

The generic core reserves `cancel` and `log` names; the Android 1.0 broker rejects them. Cancellation is currently parent-owned and closes the session. Scripts must not use these reserved operations. Only one action per event turn is accepted. IDs cannot be reused within a generation (maximum 100,000 operations per session).

AIDL defines explicit runtime/callback interfaces with a generation number and bounded strict JSON messages. It does not use generated union parcelables. JSON rejects duplicate fields, non-finite numbers, invalid UTF-8/surrogates and unsafe integer values; operation argument shapes are checked before device access. There is no Java object deserialization.

A successful request emits `{kind:"complete", request_id, text}`. The text is canonical addressed ELM diagnostic text, allowing new adapter languages to translate into the existing native parser. Failure emits `kind:"failed"` and bounded detail. Native parsers retain ECU/service association and value/fault decoding. Never treat a script's translated result as proven physical evidence: the broker separately retains original wire bytes and package/source/host digests with a normalization flag. Source trace-range DTOs are a future contract, not shipped functionality.
