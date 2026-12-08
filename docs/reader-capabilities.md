# Reader capability and export map

Reviewed 2026-12-08 for [issue #43](https://github.com/bluegrain-llc/bob/issues/43).
The [machine-readable map](../diagnostics/reader-capabilities.json) contains
independently expressed facts, dated primary-source URLs/byte hashes and
actionable gaps. Original pages, APKs, databases and sessions are not bundled.

| Product | Verified identity/version | Data and service boundary | Adapter boundary |
| --- | --- | --- | --- |
| DiagZone Android | Offered APK statically confirms `com.diagzone.pro.v2` **2.00.033**, code 2033; [portal label](https://diagzone.org/diagzone-activation/) **2.00.0033** differs | Base interfaces describe observations; activated manufacturer/module/service scope and actual exports remain unavailable | [Portal](https://diagzone.org/) uses serial-matched Bluetooth connectors; inspected binary `55AA` interface is not ELM ASCII |
| DiagZone iOS | No verified identity/version; portal explicitly excludes iOS | Related Apple search results do not establish equivalence | No verified DiagZone iOS requirement |
| Car Scanner iOS | [Apple ID 1259933623](https://apps.apple.com/us/app/car-scanner-elm-obd2/id1259933623), `ovz.Car-Scanner`, Stanislav Svistunov, **2.2.61**, released 2026-12-02 | Standard/profile-dependent data, selected coding; no all-module coverage | Wi-Fi/BLE ELM compatible, subject to vehicle/profile |
| OBD Fusion iOS | [Apple ID 650684932](https://apps.apple.com/us/app/obd-fusion/id650684932), `net.obdsoftware.obdfusion`, OCTECH LLC, **7.6.0**, released 2026-11-29 | Standard reads/clear; enhanced modules/live data require relevant add-on/vehicle | [Mobile vendor](https://www.obdsoftware.net/software/obdfusion): Wi-Fi/BLE or supported MFi; generic Classic ELM excluded on iOS |

Version/release/OS facts also have Apple Lookup response hashes. These are
dated listings, not installed-build or physical compatibility evidence.
The US Apple search is bounded and does not prove global absence.
The offered Android APK is byte-identical to the retained inspection artifact:
68,365,802 bytes, SHA-256 `22f03b072b4a3cb67d1202cdd0e3698a7e10522ff2dcbb6ec6ba6b93252209fb`.
Manifest minSdk 21/targetSdk 25 are build metadata. The map records the embedded
certificate fingerprint; publisher origin and cryptographic APK signature
verification remain unestablished. No application code was executed.

## Export is not an import contract

[Car Scanner's recording guide](https://www.carscanner.info/records/) was
published 2019 and updated 2022: numeric CSV/BRC export, BRC-only vendor
reimport, displayed/dependent channels and omitted text. A current-version
sample is still needed. OBD Fusion mobile advertises CSV logs and shareable
reports; its iOS release history describes user-defined PID exports. None
establish raw bus content, a redistributable enhanced database or a GarageAid
parser. DiagZone JNI recording names likewise do not establish a file format.

GarageAid currently accepts its own [capture](obd-acquisition.md) and
[private report](obd-problem-reports.md) contracts. Vendor CSV/BRC/DiagZone
session import remains unavailable. Displayed values cannot reconstruct absent
requests, routes, ECU identity or DTC status. The [named module tools](obd-named-modules.md)
interpret supplied replies; they do not acquire enhanced data on Android.

## Concrete remaining evidence

The indexed map assigns stable gap IDs to unavailable activated packages and
recordings (`DZ-PACKAGES`, `DZ-RECORDING`), future iOS claims (`IOS-IDENTITY`), current CSV/BRC and
Fusion sample/schema review (`CS-CSV`, `CS-BRC`, `OF-EXPORTS`), exact enhanced
read profiles (`ENHANCED-ROUTES`) and safe observation admission
(`OBSERVATION-ADMISSION`). Every gap states the needed evidence and next action.

If an owner later supplies lawful activated packages or sessions, inventory
hashes, versions and provenance privately without execution or activation
bypass. Separate factual observations/requests/units from proprietary code and
database redistribution. Preserve consent/redaction and distinguish user claims
from verified raw replies. Do not request keys or account secrets. Inspect each
format and add bounded generated/simulator failure cases before an importer;
no importer or DiagZone parity is promised here.

Prefer independent reviewed generic reads where their protocol, route and
adapter capabilities suffice. Another app's connector licensing does not impose
a GarageAid hardware requirement. Extra buses/transceivers need actual evidence.
Later consented connections and problem reports supply physical validation;
they do not block source preparation.

## Use from a clean checkout

Prepare the [public source pack](diagnostic-source-packs.md). Its reference
index always includes five `reader_app_capability_map` records from tracked
facts, with review hash and per-record evidence receipts. It needs no owner
catalog or network. Source-pack recipe fingerprints cover the facts and code;
original vendor evidence remains optional and is not silently fetched.

Native AI/helper arguments:

```json
{"operation":"references","query":"reader-map:car-scanner-ios","dataset":"","year":""}
```

Local MCP `diagnostic_reference_search` arguments:

```json
{"query":"reader-map:diagzone-android","kind":"reader_app_capability_map","limit":10}
```

Query results are references with `vehicle_verified=false`, `auto_execute=false`
and no installed binding. They do not add metric definitions or promote fitment.
