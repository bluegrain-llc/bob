# Downloadable OBD scripts

Status: implemented behind a development build flag; production activation is blocked pending trust provisioning and qualification. Updated 2026-12-08.

[Bridge sources and release tooling](https://github.com/bluegrain-llc/garageaid-obd-bridges) live in a separate private repository. Native Android transports, isolation, updater and backend hosting stay in [the app](https://github.com/bluegrain-llc/bob). One script repository holds all command families; packages version independently.

| Part | Implemented behavior | Deployment or qualification gate |
| --- | --- | --- |
| Shared driver interface | Classic SPP, BLE, TCP and FTDI use the same native reader; optional command bridge | Physical adapter coverage remains limited to recorded evidence |
| Runtime | Checksum-pinned Rhino 1.9.2, shared Java host, isolated Android service and watchdog | ARM64 and physical dongle qualification |
| Package updates | Signatures, root rotation, bounded HTTPS, atomic storage, staged activation, quarantine and withdrawals | No production root is embedded; downloads are inactive |
| Script behavior | Standard ELM initialization, automatic vehicle protocol, live values and basic faults; script-selected CX BLE mapping | Synthetic fixtures are not physical vehicle qualification |
| Release tooling | Candidate, signed lab receipts, KMS signing, staged publication, renewal and health workflows | Keys, enforceable GitHub/cloud controls, publisher and consumer origin must be provisioned |
| macOS | JVM Rhino and native JavaScriptCore fixture runner | Native runner is a compatibility harness, not a macOS product |

Normal app builds keep the existing native path. `-PgarageaidObdScripts=true` enables development testing. Release builds reject that flag until a reviewed production activation change follows qualification. Qualification APKs use `-PgarageaidObdQualification=true` and a separate application ID, preserving the user's installed app.

## Parts

- [Architecture](architecture.md): repositories, SDK snapshots and ownership.
- [Runtime](runtime.md): language, isolation and limits.
- [Android bridge](bridge.md): selected-device primitives and evidence.
- [Contracts](contracts.md): actual event API and result format.
- [Detection](detection.md): automatic basic reads and device ambiguity.
- [Packages](packages.md): compatibility and signature protocol.
- [Distribution](distribution.md): download, activation and recovery.
- [Testing](testing.md): host/device/hardware evidence.
- [CI/CD](ci-cd.md): candidate through promotion.
- [Operations](operations.md): deployment and recovery runbook.

Scripts contain JavaScript source and JSON metadata. Rhino, Java/native libraries, Android APIs, new USB chip support and bridge primitives still require an app upgrade. The app sends no account credentials or arbitrary network capability into the script.

The [binding onboarding rules](../onboarding.md#binding-product-rules) continue to apply. Basic standard reads need no make/model/year; continuous monitoring also works without a car; vehicle-bound historical reports retain their identity requirements. Provider fallback never replays accepted device actions.

Google's [Device and Network Abuse policy](https://support.google.com/googleplay/android-developer/answer/16559646) includes an interpreted-code exception with indirect Android API access. This architecture intends to fit that boundary; signatures and tests do not guarantee Play approval. It downloads no DEX, JAR or native library.
