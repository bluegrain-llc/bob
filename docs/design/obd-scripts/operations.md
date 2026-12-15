# Delivery and operations

Status: runtime, store, hosting, release tooling and CI definitions implemented. First production activation remains gated.

1. Review the two repository changes and pinned SDK export; run source, Rhino, native JSC and Android checks.
2. Provision offline 2-of-3 RSA-3072 root custody and separate package/catalog release keys. Commit public metadata only. `tooling/offline_root.py` signs and verifies an owner-prepared bootstrap/rotation payload; it never generates production keys.
3. Configure enforceable review/cloud/workflow controls and a controlled atomic filesystem origin. Follow `docs/deployment.md` in the bridge repository; do not enable release flags before verifying actual controls.
4. Build an unsigned clean-main candidate. Qualify the exact candidate on minimum/current Android, ARM64 and the required dongle family, retaining host/report hashes and authenticated lab receipts.
5. Sign exact qualified bytes, perform fresh-install/update/offline/cancellation/withdrawal smoke, and retain a separate signed-install receipt. Missing evidence blocks signing/promotion.
6. Publish internal, then beta, then staged stable using approved digests and sequences. Never rebuild during promotion. Provision a reviewed qualified baseline before partial stable rollout.
7. Enable the normal app's script path only in a separately reviewed production activation change with a pinned root and complete qualification. The current build rejects script-enabled release APKs.

Ordinary withdrawal removes future selections. Emergency deny stops further operations after receipt, closes links and retains uncertain evidence. Publish withdrawals using a new signed catalog sequence; never edit immutable objects or replay an old catalog. Offline clients cannot learn new denials.

Recovery can select a previous qualified package in a newer catalog. Quarantine is scoped to source plus host; fallback occurs only at the next explicit connection. Do not automatically retry an accepted command. Corrupt trust journals fail visibly and are never reset by an updater or ordinary app upgrade.

Renew unchanged catalog selections every six hours; health checks fail below 12 hours remaining or 30 days of root validity. Investigate failed workflow notifications and consumer readback. Key compromise requires sequential root rotation and explicit denials/retained digest decisions, signed by both old and new thresholds. Rehearse crash recovery, root rotation, stale clocks, low storage and disconnected clients before production enablement.

## Investigation rollout

1. Deploy private reports and case analysis first. In the bridge checkout, run
   `python3 tooling/investigate.py --data <private-diagnostics-data> --baselines <pinned-payload-archive>`
   from an isolated worker with `GARAGEAID_OBD_REPAIR_MODEL` and `OPENAI_API_KEY`.
   Archive each reviewed baseline payload as `<source-sha256>.json`. Each run
   takes one pending or drafted job. The model receives pinned JavaScript and
   coarse reply observations. Raw evidence is replayed locally. Replay grades
   complete CAN support replies over retained stream exchanges and runs the
   shared Rhino fixtures. A case without comparable evidence can request a new
   check. A complete exchange ending in an early bridge failure can use a
   pre-reviewed continuation from `--reviewed-fixtures` when every retained
   exchange matches its prefix. New protocol primitives and unsupported
   layouts need native review.
2. Provision separate `TRIAL` and `DEFINITIONS` roles in the signed root.
   Use `tooling/sign_trial.py` in the trusted signer with the private case,
   exact candidate, reviewed SHA-256, root and trial signing key. Bridge trials
   require the replay-approved candidate digest. Definition candidates contain
   a reviewed Service 01 request, byte width, multiplier, divisor, offset,
   unit, version and source hash, signed by `DEFINITIONS`. Pass the immutable
   capture file, archived catalog and reviewed server binary to the signer as
   `--capture`, `--catalog` and `--backend` for offline comparison before
   trial signing. The backend also checks
   that the original pinned decoder and the candidate produce a reproducible
   difference for the recorded request, protocol, ECU and time window before
   making the trial available. Maintainer review checks the formula and source.
3. Provision `GARAGEAID_OBD_PRIVATE_TRIAL_ROOT` as a separate, read-only origin
   for the backend. Publish signed artifacts atomically at
   `<owner-sha256>/<case-uuid>.gaobd`. Remove the object to withdraw it and use
   a signed digest denial for emergency revocation. Connected phones reconcile
   cached trial digests with the case status. Offline trials keep their signed
   expiry. The server archives each downloaded reviewed definition by digest
   for historical analysis after expiry or withdrawal.
4. Keep private trials, CDC/ACM and the WiCAN PRO UDP profile in the qualification build
   pending host and physical adapter checks. Validate the exact TCP and UDP
   endpoints with the dongle network offline and verify separate backend HTTPS
   access. Qualify a documented CDC/ACM adapter on Android with the existing
   attachment-specific consent and detach handling. Verify the affected host and
   dongle combination before requesting a shared release. Treat the reporting
   phone's comparison as case evidence and use the existing signed lab and
   staged rollout gates for wider release.

## Guided adapter setup qualification

Build the separate qualification APK against the test backend with
`-PgarageaidObdQualification=true -PgarageaidObdScripts=true`. Pass the
test installation's signed public root as
`-PgarageaidObdQualificationRoot=/path/to/root.gaobd`. This option never embeds
a private key and is available only for the qualification debug APK.

Use the private diagnostics database and keep an exact baseline payload
archive indexed by its source SHA-256. Run the bridge tooling on the test
backend on a recurring schedule:

1. Run `tooling/guided_repair.py draft --data … --baselines …` in the
   worker with the repair model credentials. The model chooses a structured
   repair from the properties observed on the selected adapter. It receives
   neither raw replies nor account or vehicle records.
2. Run `tooling/guided_repair.py validate --data … --baselines …
   --reviewed-fixtures …` without model or signing credentials. The validator
   builds the candidate from fixed change templates, checks the observed
   hardware, replays the case and runs the standard regressions. An early BLE
   mapping failure requires a reviewed continuation with the same service
   inventory. An early ELM failure requires every received exchange to match
   the reviewed continuation. Keep raw case evidence private.
3. Run `tooling/sign_guided_trials.py --data … --baselines …
   --reviewed-fixtures … --root … --key … --origin … --ledger …` in the
   isolated signing environment. Provide a consistent SQLite backup if the
   signer uses a separate host. The signer reads the queue, rebuilds the
   approved candidate and repeats qualification before signing the exact
   digest. Give the backend read access to the private origin through its
   service group. Use a setgid origin directory and keep the issuance ledger
   outside that origin. If issuance is interrupted after the ledger is written,
   verify and publish those exact ledger bytes if the trial is still valid
   and its absence was caused by the interruption. Removing a trial from the
   origin withdraws it. The signer does not recreate a previously issued grant.
4. Open **Set up this adapter**, resolve Android access and pairing, then tap
   **Check adapter and fix issues**. This authorizes one check on the selected
   adapter and the automatic private repair sequence for qualifying evidence.
   Keep the adapter on the same vehicle. When setup leaves the foreground
   before the comparison, return and tap **Resume vehicle check**. Case
   polling can continue in the background and sends one result notification
   when Android notifications are enabled. The app verifies a supported live
   reading, saves the comparison and reads back the private archive receipt
   before activating the fix. Retrying the archive uses the same comparison ID.

The first physical run uses the owner's unknown dongle and a known-good
control. Record the unknown dongle's transport and native support, the
reproducible failure, signed trial digest, decoded live reading, archive
receipt and the Metrics reading with the fix active. The known-good control
should reach **Last vehicle check passed** without uploading a case. An emulator or replay
result does not qualify hardware.

For shared release, keep independent hardware qualification, signed-install
smoke and staged promotion. A family-scoped BLE candidate includes signed
family metadata and requires a host with family matching. The host checks
the exact GATT inventory and the unique supported notification and
acknowledged-write characteristics before using that candidate. A generic
ELM banner or USB serial descriptor cannot identify a firmware family across
installations. Those repairs remain private. Verify reuse from a second
installation through the signed catalog after reviewed promotion.
