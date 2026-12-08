# Reproducible packs and scoped advanced diagnostics

This is the delivery inventory for [epic #48](https://github.com/bluegrain-llc/bob/issues/48).
The four linked work items deliver the bounded behaviors below. Definition
counts and the retired percentage target establish no installed-vehicle support.
The [dated validation receipt](advanced-obd-validation.json) records a fresh
Git clone audit of implementation commit
`e399bf267b9b93bbb812ab0628da192ae9472a5a` on 2026-12-08.
This consolidation changes documentation only. Its receipt lives outside the
source-pack recipe inputs; the tested implementation and pack inputs are unchanged.

## Delivered behavior and evidence

| Work item | Observable behavior | Evidence and boundary |
| --- | --- | --- |
| [#41](https://github.com/bluegrain-llc/bob/issues/41), [PR #86](https://github.com/bluegrain-llc/bob/pull/86) | A fresh Git checkout prepares, verifies and activates immutable public versions; safe refresh retains older versions and reports unavailable attempts. | [Pack guide](diagnostic-source-packs.md), [input lock](../diagnostics/source-pack-lock.json), [preparation checks](../diagnostics/test_source_pack.py). The public input selection is 15 files / 571,457 bytes; tracked recipes and independently expressed facts are additional inputs. Seven indexes and 24 standard quantities are checked. Optional SAE/OEM sources remain explicitly unavailable. |
| [#42](https://github.com/bluegrain-llc/bob/issues/42), [PR #87](https://github.com/bluegrain-llc/bob/pull/87) | Four separately searchable transmission-temperature, ABS/ESC, SRS and body/electrical cards expose 12 named read-only identity/DTC/data operations. Native AI/helper and MCP interpret supplied replies with explicit routes and prerequisites. | [Module guide](obd-named-modules.md), [source review](../diagnostics/module-evidence/identity-review.json), [53 source/generated vectors](../diagnostics/module-read-vectors.json). Civic source identity, Accord simulator profiles and OBDb model/year metrics remain separate configurations. Enhanced Android acquisition, SRS numeric values and general BCM reads are unprepared. |
| [#43](https://github.com/bluegrain-llc/bob/issues/43), [PR #88](https://github.com/bluegrain-llc/bob/pull/88) | Five searchable capability/export maps retain primary app identities, dated versions, adapter limits and eight actionable evidence/profile gaps. | [Reader guide](reader-capabilities.md), [map and evidence hashes](../diagnostics/reader-capabilities.json). Includes DiagZone Android/iOS, Car Scanner iOS, OBD Fusion iOS and GarageAid's comparison boundary. Activated packages/sessions remain conditionally unavailable; no vendor importer or DiagZone parity is delivered. |
| [#44](https://github.com/bluegrain-llc/bob/issues/44), [PR #89](https://github.com/bluegrain-llc/bob/pull/89) | A separate Linux owner CLI prepares exact-image backups/diffs, requires packet simulation and local consent, then supports bounded serial programming, interruption reconciliation and explicit recovery. MCP can inspect the private plan only. | [Programming guide](../diagnostics/PROGRAMMING.md), [exact source/build profile](../diagnostics/programming_sources.json), [executor checks](../diagnostics/test_programming.py). Restricted to Speeduino v0.4 / stock Mega2560 R3 / stock 16U2 / STK500v2 and source builds 202501.6/.7. No physical ECU was programmed. |

Each module result retains its source-functions hash, raw main application
reply, interpretation status and static recipe: request, allowed protocols,
transmit/response route and required discovery predicates. The selected
protocol and supplied discovery replies are validated inputs, not echoed
observations. Callers must preserve those inputs with the raw capture/private
report when they need an audit of the actual observations. Session trust
remains unresolved.
Source examples do not bind a metric to an installed engine/controller.
Negative, gateway-restricted, partial and wrong-route replies stay explicit.
[Private reports](obd-problem-reports.md) link later owner claims to the exact
recipe/source version and raw event; feedback does not promote static fitment
or become trusted physical evidence automatically.

## Prepare and inspect from a fresh checkout

Use a real Git clone: the pack recipe uses `git ls-files`, so a source archive
alone is insufficient. On Linux, Python 3.11+ with SQLite and Git can prepare
the public pack without network access, provider keys or the ignored research
catalog. From the clone root, choose two new store directories:

```sh
PYTHONHASHSEED=48 python3 -S -m diagnostics.source_pack prepare --store /path/to/new-pack-48
PYTHONHASHSEED=99 python3 -S -m diagnostics.source_pack prepare --store /path/to/new-pack-99
python3 -S -m diagnostics.source_pack status --store /path/to/new-pack-48
python3 -S -m diagnostics.source_pack verify --root /path/to/new-pack-48/versions/DIGEST
cmp /path/to/new-pack-48/versions/DIGEST/source-pack-manifest.json /path/to/new-pack-99/versions/DIGEST/source-pack-manifest.json
```

Use each printed immutable root/version in place of `DIGEST`; both versions
agree for identical recipes and Python/SQLite environments. Other interpreter
or SQLite versions receive different pack identities. The receipt records
Linux, Python 3.14.4 and SQLite 3.46.1, two successful fresh preparations, byte-
identical complete manifests and successful integrity checks for all seven
indexes. Its manifest digest is a dated integrity result, not a signature.

Start the backend with `GARAGEAID_DIAGNOSTICS_ROOT` set to the verified immutable
root. Native `diagnostics.query` reference searches for `named-module:` and
`reader-map:` expose the cards/maps. Native `diagnostics.module_reads` exposes
the supplied-reply operations. For local MCP:

```sh
python3 -S -m diagnostics.mcp --root /path/to/verified/versions/DIGEST --capture-root /path/to/private-runtime
```

Call `diagnostic_reference_search` with `query="named-module:"`,
`kind="named_module_function_card"`, `limit=10`, or `query="reader-map:"`,
`kind="reader_app_capability_map"`, `limit=10`. `diagnostic_module_reads` uses
the nine explicit fields documented in the [module guide](obd-named-modules.md).
An empty query is invalid in this MCP string schema.

The current audit queried all four indexed module cards and all five reader
maps through MCP, then checked all 53 module vectors through the MCP decode
tool. Installed bindings/selected measurements stayed null and physical/session
trust stayed false where returned. It did not turn source presence into coverage.

Run the bounded preparation/regression suites with:

```sh
python3 -S -m unittest diagnostics.test_source_pack diagnostics.test_module_reads diagnostics.test_reader_capabilities diagnostics.test_programming -v
```

All 37 tests passed from the fresh clone. These include actual SQLite-full
failure handling, failed refresh preservation, private-data exclusion,
source tamper checks, route/session restrictions, programming consent and
repeated-interruption recovery. Programming unit profiles use generated bytes;
they do not add accepted production images. The native public-pack query test
also passed against the fresh pack, and all three native module tests passed,
including the same 53 vectors. Other native/Android suites were not repeated
for this documentation change.

## Reproduce the exact-family programming evidence

Follow [source artifact reproduction](../diagnostics/PROGRAMMING.md#reproduce-source-artifacts-and-generated-evidence)
for the pinned GPL Speeduino/Arduino sources, PlatformIO dependencies and
accepted image hashes. Building requires the separately documented Linux
Python 3.12+ environment and PlatformIO; the public pack does not contain
firmware. The epic audit reused the two independently reproduced source-built
HEX artifacts and pinned Arduino bootloader, revalidated them against the
current profile, and ran `diagnostics.programming_replay` again. It did not
repeat the source compilation.

The receipt retains source revisions, normalized image/profile/executor hashes,
871 changed pages / 211,259 changed bytes and five successful packet/memory
cases: ordinary completion, pre-write failure, torn page, lost acknowledgment
and repeated interruptions. A complete transfer uses the source-specific 960-page
sequential rewrite; explicit recovery restarts at zero. The model checks all
262,144 flash bytes and 4,096 EEPROM bytes, including the application tail and
bootloader. Post-reset identity is modeled; AVR instructions are not executed.

Keep replay sessions in `PRIVATE_RUNTIME/programming-sessions/NAME`, outside
the public pack. The audit inspected the generated session through
`diagnostic_programming_plan` with separate public/private roots. It remained
`prepared`, with no owner consent or automatic execution. Three public-root
choices (missing separate root, the pack root, and a child inside it) were
rejected. The public version still verified afterward and its complete
manifest remained byte-identical to the independent build. MCP exposes no
programming authorize/start/resume tool.

Real preparation can reset/start firmware even before flash writes. The
[owner workflow and recovery limits](../diagnostics/PROGRAMMING.md#local-owner-workflow)
require isolated bench hardware, disconnected outputs, reviewed calibration,
stable power, stock reset access and separate local consent/start or resume.
Owner topology/power assertions are attestations, not software measurements.
No physical ECU, AVR runtime, filesystem crash or storage power-loss behavior
was tested in this audit. No Android/OEM/all-car flashing is claimed.

## Source reuse and remaining work

Prepared versions contain the locked standard-source OBDb CC-BY-SA and
python-OBD/Scapy GPL licenses and notices. Selected module MIT/CC-BY-SA
originals, licenses, attribution and companion errata remain in the
corresponding source checkout; the pack recipe fingerprints those files and
indexed cards expose reviewed facts and errata. Distribute the pack with its
corresponding source checkout as the [pack guide](diagnostic-source-packs.md)
requires; the prepared directory alone does not contain the module MIT notice.
Original source code is static evidence and is never executed by preparation.
App capability maps distribute independently expressed facts and primary-source
hash receipts, not APKs, vendor pages, activated databases or sessions.
No proprietary reuse permission is inferred. Recheck dated app facts when
refreshing them.

Owner captures, credentials, OEM databases, ECU backups, calibration, consent
and outcome records stay private. Use the existing source-specific procedures
for lawful optional research packs; never insert those files into a public
version. Ordinary diagnostic reads cannot authorize a programming operation,
and provider fallback cannot replay owner programming actions.

[Vehicle epic #46](https://github.com/bluegrain-llc/bob/issues/46) and issues
[#33](https://github.com/bluegrain-llc/bob/issues/33),
[#34](https://github.com/bluegrain-llc/bob/issues/34),
[#35](https://github.com/bluegrain-llc/bob/issues/35),
[#36](https://github.com/bluegrain-llc/bob/issues/36),
[#50](https://github.com/bluegrain-llc/bob/issues/50) and
[#51](https://github.com/bluegrain-llc/bob/issues/51) remain open for their exact
configuration/module requirements. This epic does not close or promote them.
Later consented user connections and problem reports supply physical evidence;
they are not a general gate for the source/generated preparation delivered here.
