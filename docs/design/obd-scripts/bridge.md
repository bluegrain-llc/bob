# Android transport bridge

Status: implemented selected-device broker; physical qualification remains gated.

Scripts receive no account, AI, camera, microphone, upload, pairing, permission or arbitrary networking API. Only the parent app owns OS access. Existing user authorization selects the dongle; a script cannot change its address, network or USB attachment.

| Transport | Native primitives |
| --- | --- |
| Classic SPP | Open selected device; byte reads/writes |
| BLE GATT | Bounded service/property inventory; validate chosen UUIDs, CCCD, modes and MTU; native packet fragmentation |
| Wi-Fi/TCP | Selected IPv4/port; no general DNS or HTTP |
| FTDI USB | Existing granted attachment and compiled serial engine; new chips require an app update |

The standard ELM package currently recognizes the FFF0/FFF1/FFF2 CX BLE layout. Adding other mappings can change JS without changing native code when supported primitives suffice. Unknown or ambiguous layouts stop before writes; no claim of universal BLE support is made.

The native broker enforces 4 KiB chunks, 32 KiB messages, 32 queued events, 64 KiB retained wire input, 256 KiB combined bytes and 256 writes per one-second accounting window. It permits one action/command at a time and validates timeouts, IDs and runtime generation. It checks accepted denials before each operation. The isolated child has no independent physical-device authority.

The broker records raw reply bytes in base64, original setup command bytes, source/package/host SHA-256, bridge/Rhino versions, normalization state and whether a write may have been accepted/completed. A transport write completion is not ECU acknowledgement. Canonical text and physical bytes remain separate; backend arithmetic checks explicitly leave adapter translation and vehicle identity unverified. Ordinary AI summaries omit raw wire blobs.

Stop/cancellation revokes the session, closes the physical link, stops/unbinds the child and keeps partial evidence. Late callbacks cannot restart work. No retry follows uncertain write acceptance. Initial script content and tests cover read-only basic diagnostics; clearing faults, actuation/coding/flashing are outside this release and require their own authorization design.
