# Delivery and release operations

Status: proposed; [design index](README.md).

## Implementation sequence

| Stage | Deliverable | Exit evidence |
| --- | --- | --- |
| 1. Contract/harness | JVM modules, pinned Rhino, loader, simulator/fixtures | Engine regressions and native-behavior replay through real host |
| 2. Native broker/runtime | Isolated service, bounded IPC and transport adapters | Android cancellation/permission/process-death tests and ARM resource report |
| 3. Bundled ELM migration | One package with existing four transport settings/behavior | Native tests, equivalent addressed results/evidence and qualified VEEPEAK session |
| 4. Trust/updater | Verifiers, atomic store/journal, backend/origin | Signature vectors, interrupted updates, expiry/rotation/revocation drill |
| 5. CI/signing | Builder, host registry, required jobs and protected roles | Reproducible dry run, signer negative tests and preserved digests |
| 6. Staged release | Internal/beta/stable lanes and monitoring | Exact signed download on supported hosts; recovery/key rotation rehearsal |

Keep the native path during migration behind an implementation switch, never as
an automatic retry after uncertain I/O. After qualified equivalence remove
duplicated initialization/framing; retain app-level per-ECU validation/evidence.

## Routine release

1. Review source, transitive helpers, fixtures, support claims and licenses.
2. Merge reviewed changes; select exact protected main commit.
3. Build reproducibly and qualify all required host/device/affected-hardware lanes.
   Resolve failed or missing checks.
4. Review digest/report and approve signing. Verify unchanged payload digest.
5. Smoke-test fresh installs, updates and recovery using those signed bytes.
6. Approve channel promotion; record operation ID, prior sequence and origin checks.
7. Evaluate stage evidence before expansion. Release notes state supported hosts,
   model/firmware/protocol scope and known limits.

The future CLI provides `validate`, `build`, `test`, `qualify`, `verify`,
`sign-request`, `promote` and `withdraw`. Mutations require explicit digest/channel/
expected sequence, support dry runs and persist receipts. Never infer production
from the current branch.

## Interrupted publish

Reconcile the receipt and origin first. Unreferenced uploaded packages are inert.
If a catalog is visible, verify signature/digest/operation ID before retrying.
Never overwrite immutable content or reuse a version for changed bytes; publish
a new version. Garbage-collect unreferenced content only after retention checks.

## Regression and withdrawal

Halt promotion and classify failures. Publish a higher-sequence catalog selecting
a previously qualified digest. Withdraw the bad digest for new connections; use
emergency deny when ongoing use must stop. Test client behavior before production.
This needs no app upgrade and does not weaken signature/sequence checks.

Preserve saved devices and partial captures; never replay an operation to test
rollback. The next explicit read uses the qualified selection. Offline clients
receive withdrawals only after reconnecting, so fleet recovery is not instantaneous.

## Signing-key incident

Disable the affected role/signer, stop promotion and identify affected keys/digests.
Use offline root threshold authorization to revoke/rotate delegation. Publish
explicit retained/denied digests and a higher catalog sequence. Rehearse consumers
with old/new roots. Root compromise or unsupported trust algorithms may require
an app update; remote recovery is not guaranteed for every compromise.

## Production prerequisites

- Actual maintainers/reviewers and enforced branch/environment protections.
- Signer/KMS provider, offline root custody/recovery holders and tested OIDC
  authorization. Placeholder production keys fail launch validation.
- HTTPS origins, atomic publication storage, retention and monitoring. Backend
  serves exact signed bytes.
- Host registry and API 30/36 plus ARM64 capacity. The owner's production phone
  is not an unattended CI runner.
- Qualified dongle inventory/support claims. Current research did not establish
  all-dongle parity or a successful physical GarageAid VEEPEAK read.
- Privacy/Data safety and Play review notes covering interpreted downloads,
  indirect device access, background connections and actual data handling.
- Passing interrupted-update, process-death, recovery and key-rotation drills.

These are deployment prerequisites, not permission prompts for design or local
implementation. Real keys, cloud identities, repository settings and hardware
qualification need external configuration/evidence; documents cannot establish them.
