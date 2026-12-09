# Rhino runtime

Status: implemented; see [test gates](testing.md).

The shared Java host uses checksum-pinned `org.mozilla:rhino:1.9.2` in interpreter mode. It selects strict module wrappers, denies Java class visibility and wrapping, initializes sealed safe builtins, and exposes plain JS functions. There are no Android/Java objects, file/network APIs, Node modules, browser globals or script-created threads.

V1 authoring uses strict functions and `var`. Although the parser enables Rhino's ES6 mode, AST validation rejects `let` and `const`: regression tests found assignment semantics unsuitable for this contract. This is not general modern JavaScript compatibility. Use exact manifest-listed `./module.js` CommonJS-style imports; traversal, absolute paths, URLs and initialization cycles fail. Scopes and module caches belong to one connection.

| Bound | Implementation |
| --- | --- |
| Initialization | 100 ms after engine globals are initialized; no device I/O |
| Event turn | 50 ms; instruction checks every 1,000 interpreted instructions |
| Interpreter recursion | 128 frames |
| Child process watchdog | Independent 500 ms wall-clock watchdog |
| Modules | 32; 128 KiB each; 512 KiB source total |
| Message / event queue | 32 KiB / 32 events |

Rhino has no reliable per-script heap quota. The isolated process contains crashes/OOM; bounded parsing and broker messages limit parent allocations. A 32 MiB added-PSS target remains a qualification target, not a guaranteed cap. Prior parser-only ARM64 microbenchmarks excluded this service and are not the runtime's footprint measurement.

`ObdScriptService` accepts a read-only payload descriptor and digest, validates its owner UID, and runs JS on one worker. Binder/control callbacks remain responsive. Fatal script errors quarantine that source/host pair and terminate the child; host upgrades can recover from an engine-specific quarantine without resetting trust counters. Timeouts, EOF and caller cancellation retain uncertain write evidence and never imply retry.

Rhino runs on macOS through a JVM on Intel/Apple Silicon. Native Swift hosts can use JavaScriptCore with the same portable scripts and a separately implemented bridge. The current native JSC runner performs offline wire-fixture compatibility checks only.
