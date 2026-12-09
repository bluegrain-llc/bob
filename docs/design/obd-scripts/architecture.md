# Architecture and repository decision

Status: proposed; [design index](README.md).

## One script repository, independent releases

The original recommendation was one app/script repository. Following the owner's
request to create a dedicated repository, all script families live together in
[garageaid-obd-bridges](https://github.com/bluegrain-llc/garageaid-obd-bridges).
Rhino, Android broker/transports and diagnostic decoders remain here. Contract/SDK
artifacts and host APKs must be pinned by digest across repositories; the SDK is
not published yet, so production qualification remains blocked. Independent tags
and publishing jobs provide independent script releases.

| Option | Assessment |
| --- | --- |
| Current repository, separate script pipeline | Original recommendation: atomic contract changes, shared fixtures |
| Separate repository for all scripts | Selected at repository creation; needs a published SDK and cross-repository compatibility checks |
| Repository per dongle | Reject initially: duplicated ELM helpers, fragmented fixtures, credentials and maintenance |

An eventual split moves scripts/tooling as a unit without changing artifacts or
device protocols. Git branches and submodules are not the phone update mechanism.

## Proposed source layout

```text
android/obd-script-contract/       # Plain-data messages; JVM-testable
android/obd-script-runtime/        # Rhino host; no device access; JVM-testable
android/app/.../obdscript/         # Isolated service, broker, updater/store
android/obd-script-device-tests/   # Separate qualification app
obd-scripts/packages/standard-elm/ # Entry, helpers, settings and manifest
obd-scripts/fixtures/              # Synthetic/reviewed redacted traces
obd-scripts/compatibility/         # Supported host binaries and hashes
obd-scripts/release/               # Declarative promotion requests
tooling/obd_scripts/               # Builder, verifier and release CLI
.github/workflows/obd-scripts-*.yml
```

The Android paths remain here. Script `packages/`, `fixtures/`, `compatibility/`,
`release/`, `tooling/` and workflows are rooted in the separate script repository;
the `obd-scripts/` prefix above described the original monorepo layout. See its
[current layout](https://github.com/bluegrain-llc/garageaid-obd-bridges/blob/main/docs/design/architecture.md).
Shared helpers are vendored/pinned and bundled at build
time; phones never resolve npm, Maven or Git dependencies.

## Components

```mermaid
flowchart TD
    UI[App and assistant] --> API[Shared diagnostic session API]
    API --> HOST[Rhino in isolated service]
    API --> BROKER[App broker and evidence recorder]
    HOST -->|bounded requests and events| BROKER
    BROKER --> BT[Classic / BLE / Wi-Fi / USB engines]
    BT --> DEVICE[Selected dongle and vehicle]
    STORE[Verified private package store] -->|read-only descriptor| HOST
    UPDATE[Native updater] --> STORE
    ORIGIN[Signed metadata and immutable objects] --> UPDATE
```

The broker owns permissions, attachment identity, exclusivity, deadlines, raw
evidence and cancellation. Rhino owns identification, initialization, command
translation, framing and adapter response interpretation within available native
primitives. New command languages are downloadable; missing Android/USB primitives
still need an app release.

## Shared app interface

The app uses a Kotlin suspending `AdapterSession` abstraction:

- `connect(target, cancellation)` returns verified adapter capabilities or an
  explicit failure; a name match alone is a candidate.
- `readLiveData(requests)` and `readFaults(kinds)` use shared diagnostic services.
- `capabilities()` separates transport, adapter and per-ECU support evidence.
- `close()` cancels work and releases the attachment.

The service invokes the package's versioned `start`, `submit`, `onEvent` and
`close` entry points. Each handles one event and returns; [the bridge](bridge.md)
carries asynchronous I/O. Scripts do not implement UI, voice, accounts or uploads.

Existing native validation/decoding remains the initial authority for standard
values and faults. Scripts translate adapter envelopes into addressed diagnostic
messages with raw trace references. OEM definitions remain a separate scope; a
new adapter package does not establish OEM ECU support.

## Provenance and ownership

Every capture/sample records app version, contract hash, Rhino version, package
ID/version/digest, transport, observed firmware, protocol, ECU and trace ranges.
Changing packages invalidates live support caches, not history or saved endpoints.

Required ownership: Android maintainers review contracts/runtime; protocol
maintainers review scripts/fixtures; release operators authorize signing/promotion.
Configure real people/teams in CODEOWNERS and branch protection during
implementation. There is currently no CODEOWNERS file; these roles are not
configured permissions.
