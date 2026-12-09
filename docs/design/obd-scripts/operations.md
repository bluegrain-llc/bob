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
