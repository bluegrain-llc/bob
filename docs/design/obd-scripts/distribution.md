# Distribution, activation and recovery

Status: proposed; [design index](README.md).

## Hosting

Source stays here; immutable content goes to object storage behind HTTPS. A
separate repository or app-store module is unnecessary. GitHub releases may
archive provenance, but phones do not scrape GitHub or trust mutable asset names.

The backend exposes signed metadata at a read-only route such as
`/api/obd/scripts/v1/catalog?channel=stable&bridge_major=1`. It serves exact signed
bytes, not generated per-request JavaScript. Objects use SHA-256 addresses under
a configured HTTPS artifact origin. Native downloads enforce origin/redirect,
length and timeout rules; never forward backend credentials to storage. Existing
app/server access stays baked in; AI keys remain on the backend.

Signed catalog entries bind package/version/digest/length, host lane, rollout
salt/basis points, previous qualified digest and withdrawal policy. Lanes are
`internal`, `beta` and `stable`, with separate signing authorization. Stable is
the normal channel; testing requires explicit enrollment. Catalogs contain no
customer credentials or device identifiers.

For staged rollout, generate an installation-local random 128-bit seed and never
send it to the server. Compute SHA-256 over a versioned domain separator, that
seed, package ID and signed rollout salt using length-prefixed UTF-8 fields.
Interpret the first eight digest bytes as an unsigned big-endian integer modulo
10,000; select the candidate when the bucket is below signed `basis_points`.
Keep the salt fixed while expanding a release so cohorts are nested. Entries
include a qualified baseline for installations outside the candidate cohort;
withdrawal/revocation takes precedence over cohort assignment. Shared test vectors
pin encoding and bucketing across publisher and Android.

## Update state machine

```mermaid
stateDiagram-v2
    [*] --> Bundled
    Bundled --> Downloading: compatible signed selection
    Active --> Downloading: refresh
    Downloading --> Staged: verified and compatible
    Downloading --> Active: failure keeps current selection
    Staged --> Active: idle connection and atomic activation
    Active --> Quarantined: attributable script failure
    Quarantined --> ReadyForRetry: select qualified previous or bundled
    ReadyForRetry --> Active: next explicit connection
```

The bundled package is initially the ready selection; failed first downloads keep
it (included in the failure edge). Updating never opens a dongle. Refresh every
12 hours with up to 20% jitter, on explicit checking and after connectivity recovery, with
bounded backoff. Updates can ship at any time without downloading on every read.

Store verified envelopes/source in app-private content-addressed directories.
Stage a new file, validate module initialization without device I/O, flush content
and atomically switch an activation journal/pointer. The transaction binds digest,
catalog/root sequences and previous selection. Recover/revalidate the complete
transaction after crashes; never combine a new pointer with old high-water marks.
Serialize writers and discard incomplete staging.

Keep active, previous qualified and bundled packages plus one staged candidate.
Cache target is 8 MiB, hard ceiling 16 MiB including temporary files. Never evict
live-session/recovery-journal references. Disk-full keeps the current selection.
Package/trust state is installation state, not settings blindly restored from backup.

## Activation and withdrawal

Connections snapshot package digest, host API, target and generation. Downloads
wait for them to close. Quarantine a package-attributable failure by digest/host;
a vehicle timeout alone does not establish a package defect. Select a qualified
previous/bundled digest for the next explicit read. Do not reconnect/replay an
operation automatically to test fallback, and do not change physical targets.

Ordinary withdrawal changes future selection. An emergency deny entry, once
received, stops new operations, cancels work, closes links and retains uncertain
write evidence. Offline clients can keep locally authorized packages but cannot
learn a new withdrawal until online.

Expiry blocks accepting stale selections, not use of an already qualified offline
package by itself. Known revoked, quarantined or incompatible digests never run
offline. Without an authorized compatible fallback, stop OBD with local recovery;
never fetch unsigned code or reset anti-rollback state.

## App upgrades and downgrades

App updates replace Rhino, bridge and bundled defaults; downloads remain in private
storage. Before the next connection revalidate against the new host/root/result
contract. Reuse compatible downloads; otherwise select an authorized compatible
previous/bundled package. Invalidate live support receipts after capability changes,
while preserving saved dongles and history.

An app upgrade cannot replace a newer persisted root/sequence with older bundled
metadata. Merge a newer bundled root through the same verified sequential root
chain; otherwise retain the newer accepted trust state. Keep compatible root
history available to clients that skipped app releases.

Test supported old hosts and the next app release. Do not make a future-app-only
package the sole stable choice for current users. App downgrades require support
for stored trust/journal versions; reject incompatible downgrades instead of
resetting counters or deleting user data.

## Observability

Record digest, host, transport family, failure class and timing locally. Upload
only under existing disclosed/authorized reporting. An update check never uploads
VIN, traces or device identifiers. Track startup/engine failure, disconnect,
malformed response and latency separately; unavailable vehicles are not automatically
script regressions.
