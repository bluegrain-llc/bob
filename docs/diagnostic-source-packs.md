# Reproducible diagnostic source packs

A fresh Git checkout includes a useful **public-standard-v1** input pack: 15
explicitly selected files, 571,457 bytes before compilation. No ignored catalog,
network request, provider credential or owner capture is needed. Python 3.11+
with SQLite and Git on Linux is sufficient; this command uses the standard
library. It prepares selected source evidence rather than the historical
62,293-definition / 86,126-reference research snapshot.

The builder also indexes four [named module source cards](obd-named-modules.md)
from the separately reviewed tracked interoperability facts. Their small MIT
and CC-BY-SA evidence selections and exact compiled fact version are included
in the build fingerprint. This does not make the full optional Honda/OEM
catalog available or assign those source examples to an installed vehicle.
The public input lock remains the same 15-file standard selection; owner-local
OEM databases, raw captures and private reports are excluded.
The reference index also includes five independently expressed, dated
[reader capability/export maps](reader-capabilities.md), with source hash
receipts and explicit missing importer/profile evidence. Their tracked facts
are covered by the recipe fingerprint; no original vendor pages, activated
packages or owner sessions are included.

From the repository root:

```sh
python3 -m diagnostics.source_pack prepare --store ./artifacts/diagnostic-packs
python3 -m diagnostics.source_pack status --store ./artifacts/diagnostic-packs
```

`prepare` also performs verification. Its version is a SHA-256 of the canonical
input lock, the byte hashes/sizes of tracked diagnostic and native/Android build-evidence files, and
the Python implementation/version and SQLite version.
Each input has an exact byte count and SHA-256 in
[`source-pack-lock.json`](../diagnostics/source-pack-lock.json). Upstream
commits, licenses, source notices and original metadata are pinned. Source
Python is retained for static inspection, never imported or executed.
The distributed `NOTICE-Public-Standard-Errata.txt` identifies five factual
errors in the original upstream comments; the pinned originals remain intact.

The command stages only positively listed input paths, builds the catalog,
references, plans, vehicle context, readiness, coverage-card and fixture-evidence SQLite indexes,
then audits all 24 selected Service01 quantities. It publishes a verified
immutable `versions/<digest>` directory before atomically switching `active`.
Independent builds with identical inputs and build recipes have identical
member hashes in the tested Python/SQLite environment. Different SQLite or
Python versions receive distinct version identities and may change generated
bytes; the manifest verifies the actual bytes. No archive timestamps are used.

For direct verification, pass the immutable `root` printed by `status`:

```sh
python3 -m diagnostics.source_pack verify --root /absolute/path/to/versions/DIGEST
export GARAGEAID_DIAGNOSTICS_ROOT=/absolute/path/to/versions/DIGEST
```

Start the backend using that concrete directory. The active pointer is an
operator selection; source analyzers reject symlink paths. Existing readers
may keep their older directory while a new backend starts with the next one.
Native AI/helper `diagnostics.query` can query the seven indexes; Service01 core,
PID01 readiness and Service09 identity have their checked public prerequisites.
Identity's optional Toyota enrichment remains unavailable. The public test
pack does **not** provide the external SAE APR2002 PDF or all Scapy fault-layout
originals: Service02 and fault analysis fail closed with saved raw evidence
preserved. This is an unavailable source state, not a successful decoder proof.
The native retained workflow is described in
[the diagnostic history guide](obd-diagnostic-history.md).

## Distribution and private preparation

Only `public-standard-v1/` files explicitly listed in the committed public lock
are external inputs to this builder. It also consumes the repository's reviewed
configuration/recipe facts and checked licensed evidence selections. It never
walks an existing research catalog or copies files by extension. Additional
`.env`, JSON captures, OEM databases or files placed beside licensed inputs
are excluded. Source policies and notices travel in each prepared version.

- OBDb/SAEJ1979 definitions are CC-BY-SA-4.0; preserve attribution, original
  notice, applicable share-alike terms and the upstream product-launch contact
  request. Source counts establish no fitment.
- python-OBD reference originals are GPL-2.0-or-later; Scapy identity originals
  are GPL-2.0-only. Complete original license files and source notices are
  retained. They are evidence for independent interpreters.
- SAE publications, Honda HDS-derived databases, Toyota/OEM databases and
  proprietary definitions are **owner-prepared optional evidence**, with no
  redistribution permission asserted. Credentials, raw owner captures and
  outcomes are private runtime data and never belong to source packs.

Do not put optional owner evidence inside a shareable version or extend the
public lock to cover it. For a lawful private research installation use the
existing source-specific fetch/import and index procedures in
[diagnostics/README.md](../diagnostics/README.md), with their pinned review
files and original license restrictions; keep that root separate and private.
The optional-state report names exact absent/corrupt prerequisites for faults,
identity, readiness, Honda and Toyota reviewed families, retaining their
expected hashes and review revision through the build recipe. Remaining
registered research source IDs are listed as not prepared in this public pack.
A source's own license and OEM data rights must be reviewed independently.
An optional database's presence or a successful generated decode establishes
neither installed engine/ECU binding nor physical compatibility.

Manifests provide deterministic integrity and version identity, not signatures
or independent publisher authentication. Obtain the repository/lock through a
trusted channel. Preserve the full pack, manifest, notices and corresponding
source checkout when distributing a version; run verification after transport.
The old `diagnostics.vehicle_pack` / `build-obd-priority-bundle.sh` remains a
separate larger Montero/Traverse pack requiring its 395 pinned local inputs;
it does not bootstrap missing evidence or fetch owner-only sources.

## Incremental refresh and recovery

After reviewing a new source revision/license/reuse policy and updating its
locked input files, run the same `prepare` command from the new checkout.
Unchanged version identities are verified and reused without recompiling.
Changed versions are built in isolation. `last-attempt.json` records the old
and new versions and before/after source revisions, license/reuse policies,
input pins, build recipes and optional availability. The version manifest is
stable across fresh builds; the attempt receipt separately records refresh
history. Never edit an activated version in place.

A missing/corrupt pinned input or failed index build reports `unavailable`,
cleans its stage, and preserves the previous active and all older valid
versions. SQLite errors use the same structured failure path, including a
first-ever failed preparation. If storage cannot accept a failure receipt, the
CLI still exits unsuccessfully; its previous on-disk receipt can remain stale. `status` verifies the active version and includes the last attempt;
an unavailable requested refresh does not falsely erase a working older pack.
A corrupt active version fails verification instead of being silently reused.
Repeat preparation after repairing the checkout; no automatic source upgrade,
network fallback, version deletion or owner-data migration occurs. The command
serializes writers with a per-store file lock. Operators retain old directories
until no backend reader needs them; automatic garbage collection is absent.

## Named US preparation and expansion

The 48 initial checkpoints are the eight original US nameplates at
2000/2005/2010/2015/2020/2025. Montero and Traverse are additional mandatory
matrices. The public test pack supplies standard formulas and retained
repository preparation records; its definition/reference totals are not a
count of completed named configurations. Exact installed bindings in issues
#33–#36, #50 and #51 remain open.

[`coverage-plan.json`](../diagnostics/coverage-plan.json) separately schedules
adjacent years for those eight nameplates, then additional Equinox, Rogue,
Altima, Tacoma, Grand Cherokee and Elantra planning candidates. First confirm
US model-year existence, retain every available configuration, and pin exact
engine/ECU/calibration/protocol/function evidence. Adjacent-year carryover and
name-based fitment are never inferred. Unsupported, nonexistent and unavailable
cases stay explicit. Generated/simulator checks prepare the data; later
consented user connections and problem reports supply physical validation.
