# Package and trust format

Status: implemented protocol v1 in the shared Java `Trust`/`Json` SDK and Python signing tooling. It is a custom protocol, not TUF-compliant or externally audited.

A `.gaobd` is bounded UTF-8 JSON with exactly `payload` (base64 exact UTF-8 bytes) and `signatures` (key ID/signature pairs). No ZIP extraction, native binaries or external dependency downloads occur. Verification uses original bytes, never reserialization. Duplicate keys/signers, bad UTF-8/base64, unsafe counters, unknown fields and unsupported schemas fail.

Package fields are `schema,id,version,release_sequence,bridge,result_schema,min_app_version_code,rhino,required_capabilities,supported_transports,entry,modules`. Source `manifest.json` additionally has `status:"draft"`, excluded from payloads; qualification is recorded separately. Modules become `{path,source}` records. Current package is `standard-elm` 0.1.0, bridge 1.0, result schema 1, minimum app code 29, Rhino range `[1.9.2,2.0.0)` and capabilities `transport.bytes,timer.monotonic`.

IDs are at most 64 lowercase ASCII words/digits separated by hyphens; versions are numeric semver. Paths are manifest-listed relative `.js` names. Maximums: 32 modules, 128 KiB per module, 512 KiB source, 1 MiB envelope, 64 KiB root, 256 KiB catalog, 128 catalog entries and eight signatures.

Signing uses RSA-3072/SHA-256 PKCS#1 v1.5, fixed in the native verifier. Key ID is SHA-256 of DER SubjectPublicKeyInfo. Signed message is ASCII `GarageAid/OBD-SCRIPT/<ROLE>/v1` followed by one NUL byte and exact payload bytes. Roles are `ROOT`, `PACKAGE`, `CATALOG`; algorithms cannot be selected by the envelope.

Root fields: `schema,version,expires,keys,roles,denied_digests,retained_digests`. `roles` delegates key IDs/thresholds; root requires two of three offline keys. Each sequential rotation must meet both old and new thresholds. Package/catalog keys are separate. Removing a key invalidates old packages unless their exact envelope digest is explicitly retained; explicit denials take precedence. No production root/private key is committed or embedded yet.

Catalog fields: `schema,channel,bridge_major,sequence,issued_at,expires,operation_id,entries,withdrawals`. Entries bind family/version/envelope hash/length/release sequence, rollout basis points/salt and baseline hash/length/version. Withdrawals bind hash and `normal` or `deny`. Catalogs have a maximum 24-hour validity and monotonic per-channel sequence. Same-sequence different bytes fail. A higher sequence can deliberately select an older qualified immutable package for recovery.

Offline root signing/rotation and cross-language verification are executable tools/tests. Cloud KMS signing is an adapter awaiting provisioning. Signature authenticity does not establish correct adapter behavior; required lab/device/hardware evidence is checked separately before release.
