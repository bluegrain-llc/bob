# Testing and qualification

Status: executable host, Android and release-tool tests implemented; physical qualification is still required.

`tooling/host.py` downloads checksum-pinned Rhino, compiles the same Java core exported to Android, runs strict JSON/isolation regressions and replays family fixtures. Cases cover forbidden Java access, sealed prototypes, module traversal/cycles, recursion/instruction budgets, lexical declaration rejection, null Binder-style context classloader regex support, canonical base64 and bounded malformed input. Replay checks actual ordered writes, fragmented reads, BLE configuration and complete golden results.

`fixtures/standard-elm` contains synthetic CAN/live/fault and CX BLE transcripts. They demonstrate behavior without claiming real hardware evidence. macOS CI runs both Rhino on its JVM and native Swift JavaScriptCore against the same fixture outputs.

Android instrumentation uses a separate qualification application ID and actual isolated service/Binder boundary. It checks live/fault reads, native wire evidence, no replay after cancellation, script-selected BLE mapping, signed activation/restart, denial persistence despite download failure and corrupt-journal rejection. App CI targets API 30 and API 36. Unit tests retain legacy driver/ECU/evidence behavior. Do not replace the owner's app or clear its data to qualify scripts.

Python tests cover strict source validation, real RSA Java/Python interoperability, wrong signing domains, tampering, duplicate signer thresholds, root rotation, catalog expiry, immutable publication, compare-and-swap sequences and retry recovery after catalog commit. Test keys are ephemeral; none are production keys.

Required signing gates are committed in `compatibility/required-gates.json`: minimum/current Android, Android ARM64 and affected physical dongle family. A green emulator or portable-host check cannot satisfy the ARM64/hardware gate. Lab receipts bind exact candidate/SDK/fixture/host APK/report hashes and are verified against provisioned public lab keys. Signed-install smoke follows package signing; staged rollout evidence follows authorized sessions.

Before production enablement, additionally retain peak memory/CPU/latency reports and rehearse process watchdog/OOM death, reconnect boundaries, faulty translation, low storage, interruption at each journal/publication stage, offline expiry, clock rollback and emergency withdrawal. Tests that exist are not evidence that this entire qualification matrix has passed.
