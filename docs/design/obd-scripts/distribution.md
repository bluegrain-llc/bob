# Distribution, activation and recovery

Status: implemented; no production root/origin is configured.

The backend serves exact signed bytes from `GARAGEAID_OBD_SCRIPT_ROOT` at `/api/obd/scripts/v1/catalog?channel=stable&bridge_major=1`, `/roots/<version>.gaobd` and `/objects/<sha256>.gaobd`. Existing backend authorization applies. Paths, sizes and filesystem containment are checked; no server-side JavaScript generation or write API exists.

The Android worker uses the configured backend HTTPS origin and its existing access token, disables redirects and bounds time/response size. Tokens never enter scripts or another origin. Missing embedded/persisted trust disables updates before network access. Periodic checks run every 12 hours with up to 15 minutes initial jitter, connectivity constraints and 30-minute exponential retry backoff; they never open a dongle.

The single atomic no-backup journal retains roots, highest catalog sequence, trusted clock, cohort seed, active/previous/staged digests and host-scoped quarantine. Sequential roots require old and new authorization. Authenticated denials persist before subsequent object downloads, so a failed download cannot erase them. Device time moving backwards over five minutes blocks acceptance; full freeze protection is not claimed.

The installation-local 128-bit seed remains private. SHA-256 of length-prefixed UTF-8 domain, base64 seed, package ID and signed salt yields the unsigned first-eight-byte bucket modulo 10,000. Candidate selection is bucket below basis points; otherwise use the signed qualified baseline. Keep the salt fixed during expansion.

Objects are length/hash/signature/compatibility checked, fsynced and staged. Activation waits for idle connection. A connection pins its digest; updates cannot replay or switch its operations. Cache target is 8 MiB and hard limit 16 MiB, retaining active/previous/staged references. Module initialization is checked in the isolated host before physical device access, not during downloader execution.

Normal withdrawal affects new connections; emergency deny revokes subsequent operations once received. An expired catalog prevents new staging but does not by itself invalidate a locally authorized compatible offline package. Revoked/quarantined/incompatible code never gains an unsigned fallback. No authorized fallback means stop with an error.

App upgrades replace the host and bundled package, while persisted newer roots and counters survive. Every selected download is revalidated against the current host; compatible packages can be reused. Changing primitives, Rhino or compiled chip support still requires an app release. Incompatible journal schemas/corruption fail closed rather than deleting trust history or user data.
