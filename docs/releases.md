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

After validating the commit and tag, the workflow compiles Android and builds
the Linux backend/catalog bundle while the Android and backend/diagnostic checks
run. Android signing and assembly of the release downloads wait for the checks
to pass. APKs and AABs include the configured server address and app access token,
so fresh installs need no server setup. APK and AAB signing use the
same key; the signer fingerprint and 16 KB ELF/ZIP alignment are checked.
Artifacts are retained for 14 days. A draft GitHub release is published only
after all uploaded asset digests match the generated `SHA256SUMS`.

Use **Re-run all jobs** to resume a failed release for the same commit.
Signing requires the release checks from the same attempt. A published release
is never overwritten. Make a new version/tag instead. Prerelease versions such
as `0.8.1-rc.1` are published as GitHub prereleases.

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
| Variable | `GARAGEAID_APP_SERVER_URL` | Phone-facing HTTPS base URL, including any base path |
| Secret | `GARAGEAID_APP_BEARER_TOKEN` | App access token matching the deployed backend (at least 32 characters) |
| Variable | `GARAGEAID_APP_PREVIOUS_SERVER_URLS` | Optional comma-separated old URLs for the same backend |

The build rejects missing or invalid connection inputs. Before signing, it checks
that the generated Android defaults match the release environment. AI provider
keys remain on the backend. The app access token is intentionally included in the
downloads; storing it as an Actions secret keeps it out of source and build logs.
Saved server settings on existing installations continue to take precedence;
the optional previous URLs support the existing same-backend address migration.

Local release builds read private `android/garageaid.properties` (or legacy
`bob.properties`) unless the `GARAGEAID_APP_*` environment variables override them.
Use `python3 scripts/configure.py` to prepare those defaults, then build normally
without `-PgarageaidDistribution=true`.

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
two Scapy identity evidence files are fetched from the reviewed commit
`9192d1460fdf2770526394e3f26d2ea1e26f7409`, including its license. The
catalog builder then verifies every evidence file against the current source
lock and rebuilds its indexes. A source-lock change that needs new evidence
requires updating the pinned bootstrap bundle/hash or pinned supplemental sources
in the workflow. Private
workspace catalogs and owner captures are not release inputs.
