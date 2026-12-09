# Independent script CI/CD

Status: implementation design; [design index](README.md). Proposed workflows and
tooling below are not operational. Existing `android.yml` tests/builds/lints the
app; `release.yml` publishes app/backend artifacts for `v*` tags. Preserve those
release versions and authorization independently of scripts.

Following repository creation, script workflows live in
[garageaid-obd-bridges](https://github.com/bluegrain-llc/garageaid-obd-bridges).
Its source-check and unsigned-draft workflows exist; the production workflows
below remain proposed. Cross-repository checks must pin contract/SDK and host
artifacts by digest and approved provenance, never mutable branches. No SDK or
production qualification matrix exists yet.

## Workflows

| Proposed workflow | Trigger | Authority/output |
| --- | --- | --- |
| `obd-scripts-check.yml` | Every PR/main push; workflow call | Always reports aggregate status; validation and impact detection |
| `obd-scripts-candidate.yml` | Approved dispatch selecting main commit/package IDs | Reproducible unsigned candidate, provenance and qualification |
| `obd-scripts-sign.yml` | Approved dispatch with candidate run/digest | Protected signer verifies provenance/checks and signs exact bytes |
| `obd-scripts-promote.yml` | Approved dispatch with signed digest/channel/rollout | Protected publisher uploads objects and updates signed catalog |
| `obd-scripts-health.yml` | Schedule/dispatch | Freshness/origin/key-expiry/rollout checks; no vehicle access |

Archive tags use `obd-script-<package>-v<version>`, never `v*`. Package sequences
and channel sequences are independent of Android versionCode. A tag alone cannot
publish: resolve to approved main and verified candidate provenance. Promotion
neither releases an app nor rebuilds qualified source.

## Required checks and impact

Always run an aggregate PR check so path filters do not leave required statuses
pending. Watch scripts, fixtures, contract/runtime/native broker, updater/trust,
dependency locks, harness/tooling, release workflows and these docs. Unknown
impact runs the full matrix. Native/Rhino/contract changes also invoke Android
checks; app changes run active-script compatibility. Script-only work uses the
focused harness and released hosts without rebuilding speech/model assets.

```mermaid
flowchart LR
    S[Reviewed main commit] --> B[Build candidate twice]
    B --> V[Schema / provenance / reproducibility]
    V --> J[Rhino replay and regressions]
    J --> A[Released-host Android matrix]
    A --> H[ARM and required hardware evidence]
    H --> Q[Immutable qualification record]
    Q --> SIGN[Approve and sign same payload]
    SIGN --> SMOKE[Fresh install and update smoke]
    SMOKE --> P[Approve channel promotion]
    P --> C[Upload objects then catalog]
```

Build twice in clean environments and compare payload digests. Stable ordering,
UTF-8/newlines and locked dependencies exclude timestamps/machine paths from
executable payloads. Provenance timestamps live outside the reproducible payload.
Failed/missing checks or required hardware evidence block signing. Approval does
not convert a failed test into a pass.

Qualification binds source SHA, candidate digest, fixture/host matrix hashes,
workflow SHA, builder identity, dependency locks, tool versions and test/hardware
evidence. Keep compact signed release records indefinitely; detailed redacted
reports for 90 days under retention policy. Packages/provenance remain available
while supported hosts reference them.

## Credentials and supply chain

PR/build/test jobs have `contents: read`, no signing OIDC permission and no release
secrets. Never execute untrusted checkout under `pull_request_target` or a
privileged `workflow_run`. PRs do not run on credentialed/device runners; approved
candidates use resettable isolated lab runners without signer access or owner data.

Pin actions by full SHA and dependencies by verified versions/checksums. Caches
contain non-secret dependencies, not trusted release artifacts. Sign/publish jobs
use clean runners and read-only caches, with no candidate-controlled executable
hooks. A separately protected verifier checks content/provenance before KMS
access and never executes candidate JS.

Only signing gets `id-token: write` for a short-lived signer role. Bind cloud
authorization to repository, protected environment, trusted workflow identity,
protected main reference and audience. Publishing can upload immutable objects
and request catalog signatures, but cannot sign packages. Staging and production
use distinct roles/keys. Follow [GitHub OIDC](https://docs.github.com/en/actions/concepts/security/openid-connect)
and [secure workflow use](https://docs.github.com/en/actions/reference/security/secure-use).

Require protected `obd-script-sign`/`obd-script-production` environments and review
of trust/workflow changes. Where staffing permits, production approvers differ
from authors. GitHub plan/visibility determines available protections:
[environment requirements](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).
Without enforceable gates, use a separately authorized signing/deployment service;
an unenforced environment label is insufficient.

## Promotion and recovery

An operation ID binds digest, channel, expected previous catalog sequence and
rollout. Serialize writers with workflow concurrency plus storage compare-and-swap
or ETag. Never cancel a publication midway. Verify uploaded bytes through the
consumer origin before atomically publishing a signed catalog. Metadata refreshes
use the same authorization and increasing sequence, without rebuilding packages
or expanding rollout.

Schedule catalog renewal at least every six hours for the 24-hour validity
window. Give the renewal service permission only to re-sign the current approved
selection with a new sequence/expiry; it cannot change package digests, cohorts
or withdrawal decisions. Alert on failed renewal, invalid consumer-origin bytes
or less than 12 hours remaining validity. Offline clients retain their authorized
selection as described in [distribution](distribution.md).

| Stage | Initial gate |
| --- | --- |
| Internal | Full suite/required hardware evidence; install/update/recovery smoke |
| Beta | At least 48 hours, 20 completed authorized sessions, no unresolved serious package-attributable failure |
| Stable 5% | At least 24 hours and 20 completed sessions before expansion |
| Stable 25% | At least 48 hours and 50 completed sessions before 100% |

These initial thresholds are not proof of safety or authorization to upload usage.
Use consented aggregates or signed lab qualification records. Without enough
evidence, hold the stage; elapsed time alone cannot promote. Serious attributable
failures halt promotion immediately. Engine/startup failures above 1% after at
least 100 observed sessions also halt expansion pending classification. Compare
disconnect, malformed-response and latency rates against baseline; unavailable
vehicles stay a separate denominator.

Retries reconcile durable operation state. An identical existing object succeeds;
different bytes under an immutable name fail. A catalog already containing the
operation ID/digest is not incremented again. A stale expected sequence requires
reconciliation. Keep prior selections and signed receipts for recovery.
