# Package and trust format

Status: proposed protocol v1; [design index](README.md). The existing JSON catalog
signature primitive is not an implementation of this protocol.

## One downloadable unit

A `.gaobd` contains a signed payload with metadata and JavaScript modules.
Identification settings and behavior travel together, without separate profile
updates, native binaries or external runtime dependencies.

Use bounded UTF-8 JSON envelopes instead of archive extraction. Envelope fields:
`payload` (base64 of exact signed UTF-8 bytes) and `signatures` (key ID/signature
pairs). Reject duplicate keys/signers, unknown fields, malformed UTF-8/base64,
non-integer counters and unsupported schemas before execution.

Illustrative decoded package payload:

```json
{
  "schema": 1,
  "id": "standard-elm",
  "version": "1.0.0",
  "release_sequence": 1,
  "bridge": {"major": 1, "min_minor": 0},
  "result_schema": 1,
  "min_app_version_code": 29,
  "rhino": {"min": "1.9.2", "max_exclusive": "2.0.0"},
  "required_capabilities": ["transport.bytes", "timer.monotonic"],
  "supported_transports": ["classic.spp", "ble.gatt", "wifi.tcp", "usb.serial"],
  "entry": "main.js",
  "modules": [{"path": "main.js", "source": "module.exports = {};\n"}]
}
```

This shows a shape, not a runnable driver or a promise about app version 29.
Separate provenance records source commit, builder identity, dependency/host
lock hashes and qualification evidence. Only mandatory transport primitives are
required capabilities; check optional transports before use. The listed
transports are illustrative and become support claims only after qualification.
Include bounded declarative identification hints as specified in
[detection](detection.md); hints never replace a successful device handshake.

IDs use ASCII lowercase letters/digits/hyphens, at most 64 characters. Modules use
normalized relative `.js` paths: no aliases, escaping separators, URLs or duplicates.
At most 32 modules, 128 KiB UTF-8 per module, 512 KiB total source and 1 MiB whole
envelope. These bound parsing, not running-script heap usage.

## Compatibility and versions

Packages have independent semantic versions and increasing release sequences.
Bridge/result schema majors are exact; minor capabilities are additive. Every
advertised host/Rhino range requires qualification. Check app version and actual
native capabilities; a higher version alone does not prove compatibility.

Reject incompatible packages before device access. Older supported apps retain
compatible catalog lanes. A newer catalog sequence may deliberately select an
older qualified package digest for recovery. This authorizes rollback without
accepting replayed old metadata. An immutable package ID/version never changes
bytes; fixes get a new version/sequence.

## Signing roles

V1 uses RSA-3072/SHA-256 (`SHA256withRSA`, PKCS#1 v1.5), pinned in the native
verifier. Key IDs are SHA-256 of DER SubjectPublicKeyInfo. An envelope cannot
select an arbitrary algorithm. Sign:

```text
ASCII("GarageAid/OBD-SCRIPT/<ROLE>/v1\0") || decoded_payload_bytes
```

Roles are exactly `ROOT`, `PACKAGE` or `CATALOG`; the separator is a NUL byte,
not printable backslash/zero. Verify original bytes before parsing their content;
re-serialization is never the signature input.

| Role | Authority |
| --- | --- |
| Root | App-embedded v1 pins three offline public keys; two distinct signatures authorize changes and delegation scopes/validity |
| Package | Dedicated non-exportable release key signs immutable package payloads |
| Catalog | Separate constrained signer selects compatible digests, rollout and withdrawals |

Root updates are sequential and require both old and new thresholds. Persist
highest accepted root/catalog versions atomically. Removed keys cannot authorize
later publication. Recheck existing package trust against new revocations before
the next connection. Revocation explicitly identifies any earlier package digests
that remain authorized; do not assume every old signature stays acceptable.

Release signing, Android signing, backend tokens and AI credentials are separate.
No private release key belongs in an APK, package, repository or general CI job.
Provision offline custody and an OIDC-authorized signer before publishing. Cloud
provider and key IDs are deployment inputs, not existing infrastructure.

## Freshness and limits

Catalogs expire after 24 hours and have increasing per-channel sequences. Check
root delegation, signature, expiry, content length/hash, compatibility and
withdrawal state before staging. Refresh roots before catalogs. Bound roots to
64 KiB, catalogs to 256 KiB, 128 entries per lane and eight signatures per envelope.
Enforce limits before allocating unbounded JSON trees.

Clock checks use device UTC, persisted last trusted time and monotonic elapsed
time within a boot. An inconsistent clock blocks new activation with local
recovery; it does not erase qualified packages. Reinstallation loses high-water
marks, leaving the bundled root/expiry as replay protection. Offline clients
cannot learn new withdrawals. Do not claim complete freeze protection.

[TUF](https://theupdateframework.github.io/specification/latest/) informs the
rollback/expiry/key-rotation review. This protocol is **not TUF-compliant**.
Production needs review of parsers, signing roles, time handling and recovery,
plus executable cross-language signature/rotation test vectors.
