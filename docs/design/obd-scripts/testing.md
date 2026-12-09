# Test and qualification design

Status: proposed; [design index](README.md). Tool/module names here are future
implementation contracts.

## Test layers

| Layer | Required coverage | Release gate |
| --- | --- | --- |
| Package validation | Strict schema/UTF-8, limits, modules, deterministic builds, signatures, expiry/rotation/revocation and replay rejection | Every candidate |
| Real Rhino JVM harness | Production engine/settings, scripts and bridge schemas; Node tests alone do not qualify | Every candidate |
| Stateful transport simulator | Ordered writes/events, fragmentation, timeouts, malformed input, inventories and expected results | Every claimed family |
| Android fake-device integration | Packaged resources, isolated service/Binder, native fake transports and update store | Every supported host lane |
| Physical ARM64 Android | Exact candidate, performance, cancellation, allocation/process-death recovery | Initial production and native host/engine changes; script claims use matrix policy below |
| Actual dongle/vehicle | Model, firmware, transport, protocol, ECU and operation evidence | New/behavior-changed hardware claims |

Synthetic tests never prove physical compatibility. One ECU reply does not prove
an entire brand/vehicle. No proprietary scanner implementation or unlicensed OEM
database enters packages.

## Fixture contract

Fixtures identify schema, package/host, transport/service properties, ordered
bytes/callbacks, expected writes, deadlines, ECU routes, normalized results, raw
trace ranges and completion/error states. Replay uses deterministic time and I/O.
Reject extra/reordered writes, unconsumed input, target switching and success
after uncertain cancellation.

Mandatory cases:

- One paired Classic candidate, ambiguity, saved-target precedence, permission
  denial, unresolved pairing and detach/attachment identity changes.
- BLE notification/indication, write modes, MTU fragmentation, cross-service
  layouts and failure callbacks, only when the host supports those capabilities.
- ELM reset/configuration variants, automatic protocol search and unsupported
  commands. Headers preserve separate ECU identities.
- Basic values plus `03`/`07`/supported `0A` without vehicle registration; separate
  ECU support bitmaps and unavailable fault states.
- NO DATA, negative/pending, duplicate/malformed/truncated and large/multi-frame
  replies; invalid/non-finite values never become zero or empty fault lists.
- Partial evidence on timeout, accepted-write cancellation, late callbacks,
  process death and provider fallback; no uncertain command replay.

Wire assertions prohibit clearing, actuators, coding and flashing in initial
packages. A distinct test downloads a new script command dialect without
rebuilding the app, establishing the intended abstraction.

## Engine regressions and resource tests

Keep functional checks separate from stress tests. Cover strict `const`, protected
globals, structured errors, numeric rejection, every byte value, UTF-8 boundaries,
bounded recursion and session isolation. Record upstream issue/version/mitigation;
an open report is not proof every release is affected.

Resource tests use disposable JVM/device processes with watchdogs and synthetic
data: runaway turns, allocation pressure, lengthy parsing, missed deadlines,
late Binder messages and cancellation inside host calls. No vehicle connections,
third-party scripts on a maintainer phone, owner records or release credentials
belong in these tests.

## Compatibility matrix

The host registry pins app versionCode, APK/test-APK checksums, bridge/result APIs,
contract hash, Rhino, bundled package and support expiry. Test every supported
lane, not only main. Reuse a green qualification only for identical candidate,
host, fixture-corpus and runner-image hashes.

At minimum test API 30 and API 36 fake devices on x86_64 and a physical ARM64 lane
on representative supported API/device versions. API 30 is today's app minimum.
API/device claims beyond measured lanes must remain explicit limitations.

Every candidate runs the ARM64 script/host smoke lane. Full resource/lifecycle
qualification repeats for runtime/native/contract changes and affected script
changes. Provide controlled device runners or a farm; current workflows do not
provide that capacity. A missing required lane blocks promotion, never becomes a
skipped success. Script authors cannot unilaterally declare their changes exempt.

## Hardware evidence

New family/initialization/framing behavior requires a qualification record binding
candidate/host digests, adapter model/firmware, transport, protocol, ECU routes,
operation outcomes and redacted trace hash. Unchanged families may inherit an
approved record only when transitive code and transport behavior hashes match.
Shared-helper changes invalidate all affected inheritance. Requalify affected
families or remove their claims; review the documented impact set.

Hardware tests run only approved candidate bytes in an operator-started session
with a parked vehicle. Never execute PR code against a vehicle or use the owner's
production database as a fixture. Keep raw captures private and publish reviewed,
redacted derivatives with provenance/licenses.

## Performance gates

Measure APK growth, total app+service peak/steady PSS, GC, process/thread CPU,
turn latency, chunk throughput, startup and recovery under matched ARM settings.
Use [runtime budgets](runtime.md); flag >20% regression against a pinned baseline
for review. Input throughput must stay below measured capacity with bounded
queues. Earlier parser microbenchmarks are not whole-app CPU/RAM guarantees.
