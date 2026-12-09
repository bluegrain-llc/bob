# Downloadable car knowledge

Cars keeps each **Car knowledge** package inside its expanded car card. Opening
a card does not select that car. Download and update controls stay in the card;
its knowledge menu contains package details, issue reporting and confirmed
download removal. Opening OBD attempts to load saved knowledge or download missing
knowledge without blocking access to saved evidence. Vehicle-bound continuous
readings require a verified package before the adapter is opened. An unassigned
basic read retains the existing bundled standard decoder.

## Composition and applicability

A car manifest identifies an exact dataset and model year. It pins immutable
JSON components by SHA-256 and byte length. Components contain:

* The reviewed standard scalar definitions, original source bytes, provenance
  and license. These supply the phone's conversion arithmetic and null rules.
* Source diagnostic definitions with request metadata, units, filters and
  provenance; filters are retained rather than treated as universal fitment.
* Vehicle context, coverage cards, readiness evidence and read plans.
* Source-scoped reference records, including referenced manufacturer facts.
* Explicitly supplied engine, transmission, ECU and manufacturer components.

Two cars using the same component share one stored object and one download.
The manifest is the user's package; component storage is internal. Different
registered cars retain separate download subscriptions even at the same
dataset/year. Removing one subscription collects only objects no remaining
installed car needs. It retains car registrations, readings and issue drafts.

Engine names do not establish ECU compatibility. Maintainers can supply
`knowledge-components.json` while preparing sources, or use `--bindings PATH`
when publishing. For example, this **synthetic** binding shares a factual
component between exact model/year packages while preserving its conditions:

```json
{
  "schema_version": 1,
  "components": [{
    "id": "example-engine-controller",
    "kind": "engine",
    "provenance": {"source": "REPLACE_WITH_REVIEWED_SOURCE"},
    "records": [{"id": "example-fact", "status": "unverified_example"}]
  }],
  "bindings": [{
    "dataset": "Example-Model", "year": 2026,
    "component": "example-engine-controller",
    "requires": {"engine": "EXACT_ENGINE", "ecu": "EXACT_CONTROLLER"}
  }]
}
```

Allowed predicates are engine, transmission, ECU, calibration and market. A
binding needs nonempty conditions and attribution. Conditions remain visible
to AI and do not select installed hardware. No precedence-based merging or
engine-name inference takes place. Package presence establishes available
knowledge, not installed sensor support, physical fitment or vehicle health.
Alternative conditions can attach the same component more than once to one
manifest. Each binding remains separate while the component uses one download
and one shared object in the reading snapshot. Snapshot construction validates
each unique component before activation.

## Publication and automatic updates

The existing public/priority pack preparation pipeline also builds knowledge
objects. For an existing prepared catalog:

```sh
python3 -m diagnostics.knowledge_pack build --root /srv/garageaid/catalog
# Optional separately reviewed shared component bindings:
python3 -m diagnostics.knowledge_pack build --root /srv/garageaid/catalog \
  --bindings /srv/garageaid/knowledge-components.json
```

The redistributable vehicle-pack verifier permits up to 20,000 generated files,
including immutable knowledge objects, and checks every listed file's length
and SHA-256. Its separate pinned source-input allowlist remains capped at 2,000.

This reads the compiled indexes and attributed source inputs. It does not fetch
upstream sources, run an AI researcher, execute source programs or connect to a
vehicle. Prepare/review new source evidence through the existing source pipeline;
then publish a complete catalog release using the deployment procedure in
[vehicle provisioning](vehicle-provisioning.md). Do not rebuild interdependent
indexes individually while they are being served.

The source catalog contains `knowledge/catalog.json` and `knowledge/objects/`.
On an authenticated catalog request, the backend detects a changed source
catalog, validates and copies the complete referenced object set, then atomically
publishes the new list in a durable registry beside `GARAGEAID_WORK_ROOT`, using
its `.knowledge` extension. This registry owns the deployment's monotonic update
sequence across source releases and backend restarts. Historical objects remain
available for earlier readings and reports. Preserve the registry during server
migration; deleting it resets the publication history. There is no server GC.

The phone uses its configured backend and bearer authentication. It checks
schema/reader compatibility, response bounds, exact hashes/lengths, scalar
decoder constraints and source/license hashes before activating a package.
Hashes establish content integrity; the configured authenticated origin is the
publisher trust boundary. Packages contain data, with no downloaded executable.

Installed packages are checked by account-scoped WorkManager jobs every 12 hours
with connected-network constraints and exponential retry backoff. Android may
defer a job. Foreground controls can check immediately. Only missing or changed
objects are downloaded. A single atomic journal change activates the complete
package; failed/incompatible updates preserve the prior version. Accepted
catalog sequences cannot move backward or be reused with different content.
Removal invalidates in-flight install tickets, so an old update cannot reinstall
a removed package. Removing also ends that car's update subscription. Explicit
Download or a later diagnostic use can install it again.

Each reading holds an in-memory package snapshot; background updates cannot
change its decoder halfway through a connection. Samples carry the exact package
hash and review hash. Server telemetry checks resolve that historical package
from the durable registry rather than substituting the latest source catalog.
Unknown/missing packages leave arithmetic unverified. Raw evidence is unchanged.

## Issue reports, manual and AI-assisted

The inline package issue controls save a private immutable draft before sending.
They show its notes, model/year, package hash, origin and full JSON payload for
review. A missing-package issue can have a null package hash. Issues contain no
automatic raw captures, VINs, media or account credentials; notes contain only
what the person supplies. They go to the authenticated GarageAid account, not a
public issue tracker. Previously saved drafts remain reachable after package
removal. The phone shows the server receipt after submission.

AI uses `knowledge.query(section,query,offset)` to inspect the working package (or its
active reading snapshot) and exact component hashes. Conditional component
predicates remain attached to results. `knowledge.report` supports draft, list
and submit. Component-level provenance and licenses are exposed as searchable
`component_metadata` records. Issue lists return bounded pages of complete
drafts: start with an empty `report_id`, then follow `next_report_id` until null.
The native editor offers older drafts beyond its initial list.
A draft has no network effect. AI must explain the exact draft for
review; submission requires its saved ID, `reviewed:true` and the actual current
user phrase **Submit package issue**. A model's review flag alone is insufficient.
The existing accepted-action journal prevents provider fallback from replaying
device actions. An explicit retry submits the same immutable draft ID/content.

Authenticated HTTP endpoints:

* `GET /v1/knowledge/catalog`: published manifests and deployment sequence.
* `GET /v1/knowledge/objects/<sha256>`: exact immutable JSON bytes.
* `POST /v1/knowledge/reports`: private issue, bounded at 16 KiB. Exact retries
  return the receipt; changed content with the same ID returns 409.
* `GET /v1/knowledge/reports`: latest 100 owner-scoped report summaries.
* `GET /v1/knowledge/reports/<UUID>`: owner-scoped original issue and receipt status.

Reports preserve historical and supplied hashes as claims. They neither modify
definitions nor establish compatibility. A later corrected source release uses
the normal publication/update path. The API currently records receipt, without
an automatic source-correction or public issue-filing workflow.

## Runtime boundary and verification

The native acquisition/parser capabilities remain the existing reviewed standard
read paths. Downloaded car knowledge includes additional manufacturer definitions
for inspection, with their applicability gaps; it does not automatically enable
new OEM sessions, request families, transports or decoding primitives. The v1
phone scalar decoder requires the existing 24 selected Service01 quantities and
validates their widths, source pointers and supported format fields. Package data
can update their conversions, units and source policies without another APK;
expanding native acquisition or parser capabilities still requires code.
Specialized server diagnostic tools retain their existing reviewed source gates.

Verification includes Python publication/deduplication tests, JVM persistence,
shared removal, interrupted updates, catalog rollback, removal-during-download
and report retry tests; native UI download/offline reuse/report/removal checks;
Stop during a pending package download before opening an adapter; background
adapter-simulator reconnect/Stop; and authenticated HTTP publication, shared-byte
budget, restart/history/owner-isolation checks.
These are software and simulator checks, not physical vehicle validation.
