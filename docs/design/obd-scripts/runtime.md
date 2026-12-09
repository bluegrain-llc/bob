# Rhino runtime

Status: proposed; [design index](README.md).

## Engine and language

Start qualification with `org.mozilla:rhino:1.9.2`, pinned by dependency locks and
verification checksums. Use the core API directly, not JSR-223 or a WebView.
Preserve required resource/service files in Android packaging. Engine upgrades
are app changes and run the complete engine regression suite.

Explicitly select interpreter mode, ES6 and strict mode for every module. Our v1
authoring contract is a tested ES6 subset with a package-local CommonJS-style
loader. It does not promise native ES modules, `async`/`await`, browser or Node
APIs. Earlier asynchronous JavaScript examples illustrated a shape, not a
validated Rhino API.

Rhino's [Android integration guidance](https://github.com/mozilla/rhino/blob/master/it-android/README.md)
requires interpreter mode and tests Android separately. Our supported host matrix
must qualify the pinned release; upstream main's passing tests do not qualify our
APK, module loader or broker.

The native loader wraps manifest-listed UTF-8 modules in strict functions.
`require` accepts exact relative paths inside the same verified package; reject
traversal, absolute paths, URLs, unlisted modules and initialization cycles.
Cache exports per session. No runtime dependency downloads occur.

## Isolation

Use a non-exported service with `android:isolatedProcess="true"`, without app
permissions. Its native broker owns device access. Pass verified code through a
read-only file descriptor plus digest/session identity; do not grant general
app-private file access. See [Android service isolation](https://developer.android.com/guide/topics/manifest/service-element#isolated).

One active session owns one runtime generation and serial event queue. Only a
dedicated worker executes JS; Binder/control threads enqueue validated messages
and stay available for cancellation. Never share mutable Rhino scopes concurrently
or execute JS directly from Android callbacks.

Initialize safe standard objects, deny Java class visibility and wrapping, omit
Java package/import/reflection access and shell/file loaders. Expose native script
functions and plain values, not automatically wrapped Kotlin/Java objects.
Protect standard globals/prototypes from replacement. A class shutter or Java's
obsolete SecurityManager alone is not the isolation boundary.

## Scheduling and resources

Scripts queue asynchronous I/O and return. The host supplies completion events to
`onEvent`; operation IDs associate them with pending requests. Timers use broker
monotonic time. V1 provides no ambient Promise scheduler or script-created threads.

| Resource | Initial limit or qualification target |
| --- | --- |
| Module initialization | 100 ms deadline; no device I/O before `start` |
| Normal turn | 50 ms deadline; instruction checks at most every 10,000 interpreted instructions |
| Interpreter recursion | 128 frames |
| Pending bridge messages | 32; one adapter command in flight |
| Process watchdog | Abort a non-returning turn after 500 ms wall time |
| Added app + runtime PSS | Qualification target at most 32 MiB over native baseline |

Instruction hooks are cooperative, not guaranteed interruption of every engine
or Java-library operation. An independent runtime watchdog/control thread must
terminate its own isolated process when its JS worker is stuck. On timeout the
broker first revokes the generation and closes links. Without confirmed process
death, leave OBD stopped instead of accumulating replacement workers. Device
qualification must verify this lifecycle.

Do not promise a 4 MiB per-script heap cap: Rhino uses Android's managed heap.
Isolation contains OOM/crashes; package/message caps bound broker allocations.
Measure peak memory, GC and recovery separately. The PSS target is unvalidated,
not a reservation or a malicious-process memory maximum.

## Failures

Catch engine exceptions at the native boundary, including Java exceptions escaping
JS `try/catch`; never return empty successful results. Fatal errors kill the
runtime and invalidate work. Binder death closes the adapter, retains partial
evidence and yields `script_failed`/`interrupted`. No automatic driver switch or
retry follows an uncertain write.

[Qualification](testing.md) covers known `const`, global-constructor, numeric,
byte-handling, regex/cancellation and error-translation problems. Neither a
signature nor the RPM microbenchmark establishes arbitrary script safety.
