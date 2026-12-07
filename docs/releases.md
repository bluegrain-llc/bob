# Automatic signed GitHub releases

The **Signed release** Actions workflow publishes when a `v*` tag is pushed.
The tag must exactly match Android `versionName`, and its commit must be on
`main`. Increase `versionCode` for each version that will be uploaded to Play.
For example, after merging version `0.8.1` with code `25`:

```sh
git switch main
git pull --ff-only
git tag v0.8.1
git push origin v0.8.1
```

The workflow runs the existing Android and backend/diagnostic checks, then
builds a non-debuggable release APK, a signed AAB and the Linux backend/catalog
bundle. Android server/token defaults are empty. APK and AAB signing use the
same key; the signer fingerprint and 16 KB ELF/ZIP alignment are checked.
Artifacts are retained for 14 days. A draft GitHub release is published only
after all uploaded asset digests match the generated `SHA256SUMS`.

Rerun a failed workflow to resume a draft for the same commit. A published
release is never overwritten; make a new version/tag instead. Prerelease
versions such as `0.8.1-rc.1` are published as GitHub prereleases.

To test signing without publishing, run **Actions → Signed release → Run
workflow**, select `main` or a matching version tag, and leave **dry_run**
enabled. Download the `signed-release` workflow artifact after it succeeds.
A non-dry manual run requires selecting the matching tag.

## Signing environment

The build job uses the GitHub Actions environment named **release**:

| Type | Name | Content |
| --- | --- | --- |
| Secret | `ANDROID_KEYSTORE_BASE64` | Base64-encoded production keystore |
| Secret | `ANDROID_KEYSTORE_PASSWORD` | Keystore/private-key password |
| Variable | `ANDROID_KEY_ALIAS` | `garageaid-production` |
| Variable | `ANDROID_SIGNING_CERT_SHA256` | Expected certificate SHA-256, with or without colons |

The key is decoded into a private temporary directory only during signing and
removed on exit. It is excluded from uploaded artifacts and caches. The key
and password also need an independent secure backup. Changing the signing key
prevents ordinary updates to installations signed with the previous key.
The old debug-signed preview cannot be updated directly by this release APK.

This workflow publishes GitHub downloads. It does not upload to Google Play or
deploy a backend. Configure Play App Signing with the intended app-signing key
before submitting the AAB. If Play has a separate registered upload key, the
AAB signing configuration must use that key instead; see [Play Console setup](play-console.md).

## Catalog source

The Linux bundle is rebuilt from current backend source. Its public diagnostic
evidence is bootstrapped from the `v0.8.0` bundle, whose SHA-256 is pinned in the
workflow. Extraction happens only after that archive digest is verified. The
catalog builder then verifies every evidence file against the current source
lock and rebuilds its indexes. A source-lock change that needs new evidence
requires updating the pinned bootstrap bundle/hash in the workflow. Private
workspace catalogs and owner captures are not release inputs.
