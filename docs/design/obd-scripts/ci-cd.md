# Independent script CI/CD

Status: workflows and tooling implemented; production authority is deliberately unprovisioned.

| Script-repository workflow | Output/authority |
| --- | --- |
| `check.yml` | Source/tool tests; actual Rhino replay on Ubuntu/macOS; native JSC replay on macOS |
| `candidate.yml` | Clean-main candidate, deterministic payload, replay and provenance; unsigned |
| `sign.yml` | Exact approved payload + authenticated lab receipts; package-only KMS role |
| `publish.yml` | Approved signed digest, signed-install smoke and staged evidence; catalog-only KMS role |
| `renew.yml` | Six-hour renewal of unchanged stable selections; separately enabled |
| `health.yml` | Six-hour consumer freshness, signature and object readback; no signer |

App CI checks the exported SDK digest, JVM tests, lint and APK builds. `obd-scripts.yml` runs actual isolated-service and atomic-store instrumentation on API 30/36 emulators. These jobs do not replace ARM64 and physical dongle gates. Candidate reports explicitly start `qualified:false`.

Authenticated lab receipts bind source, payload, SDK, fixtures, host APK, test count and retained report hash. Keys are public-only in `compatibility/lab-keys.json`; it is empty until an owner provisions trusted lab identities. `tooling/lab.py` validates passing JUnit and candidate bytes embedded in the APK before signing a receipt using a lab-owned key. Hardware/operator review is still required; a lab signature is an attestation, not automatic proof of physical testing.

Signing rechecks receipts and production-root compatibility, signs exact bytes, then verifies the returned signature. Privileged jobs never execute candidate JavaScript. GitHub artifact retrieval checks same-repository successful main workflow provenance and candidate source ancestry. App upgrades and script releases have independent versions.

Publication uploads immutable SHA-addressed objects, verifies consumer-origin readback, then atomically replaces a 24-hour signed catalog using a single-writer filesystem lock, expected sequence and durable operation receipt. The origin must be a controlled filesystem with reliable flock/atomic rename/fsync; do not use an unverified network mount. Identical retries reconcile catalog-written/receipt-missing crashes; immutable ID/version content never changes.

Promotion checks signed install smoke and consented signed rollout evidence. Stable expansion must follow 5%, 25%, 100% with the same salt; a staged stable selection needs a distinct previously qualified baseline. Beta requires 48 hours/20 sessions; stable expansion requires 24h/20 then 48h/50 with zero serious failures and startup-failure rate at most 1%. No telemetry upload is introduced by this tooling.

Public roots and separate package/catalog KMS keys, enforceable protected environments, main/workflow restrictions, controlled runners, retention and origin access are external deployment inputs. Workflow environment names alone enforce no approval. A renewal role with direct catalog KMS authority can technically sign other catalog bytes; enforcing renewal-only authority requires a separately constrained service or equivalently protected workflow/IAM path. Do not claim AWS KMS enforces content semantics.

See the bridge repository's `docs/deployment.md` for configuration and first-release procedure. Production variables remain disabled until those gates and recovery rehearsals pass.
