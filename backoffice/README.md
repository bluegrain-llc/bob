# GarageAid backoffice

The browser backoffice includes vehicle information onboarding at `/onboarding`.
Staff start runs manually or with AI. It maintains exact vehicle scopes, source access and retention
permissions, individual jobs, review, coverage gaps and versioned publication.
Car and motorcycle records use the same workflow. The initial automated
connectors cover US NHTSA VIN decoding and model-level recalls. Other stages
can receive permitted manual evidence. Paid and API-only sources remain visible
with their access restrictions.

## API-only sources

Configure a read-only JSON GET connector in the backoffice environment under
`BACKOFFICE_API_CONNECTORS`. The key is the source ID from `/api/workspace`. A
connector points to a fixed HTTPS endpoint. The backoffice supplies `make`,
`model`, `modelYear`, `market`, and `configuration` as query parameters. If
the provider requires another protocol or request format, use an approved
provider adapter that exposes this read-only contract.

```sh
BACKOFFICE_API_CONNECTORS='{"SOURCE_ID":{"url":"https://api.example.com/vehicle-lookup","result_pointer":"/records","bearer_token":"PROVIDER_TOKEN"}}'
```

The optional JSON pointer selects the object or array to return. Omit it to
use the full JSON object or array. Omit the bearer token for a public endpoint.
Keep real credentials in the deployment secret. The source's website URL in
the registry serves as a reference link.

In **Sources**, an admin records the agreement and activates the source.
Set the cache lifetime to the period the agreement permits, up to 168 hours.
Zero enables live lookups. A positive lifetime requires the private
[GCS cache bucket](../deploy/gcp/README.md#api-cache-on-an-existing-deployment).
The app also honors upstream cache restrictions and shorter max ages.

An admin selects **Test API**, picks a vehicle, and reviews the live result.
The test checks the cache upload and read when the response may be cached.
Selecting **Confirm test** enables **Look up vehicle** for operators.
The registry shows the result and the scope tested. Changes to the source
policy or connector invalidate the confirmation. API-only responses are
available through authenticated staff lookups. Publication retains its existing
rules for reviewed import and manually entered records.

Cloud Storage retains response data. PostgreSQL indexes the source revision,
request identity, object generation, checksum, and expiry. Repeated requests
for the same scope can use verified cached content until it expires. Expired
entries and previous source revisions are ineligible for serving and are
removed by the cleanup worker. The bundled TecDoc registry entry still needs
an approved connector and agreement.

## Provider repair procedure format

The Rust `procedure::intake` contract validates a normalized `ProviderProcedure`
from an authorized API response or approved import file. Provider adapters map
their data to the schema. Use `procedure::decode_json` for canonical JSON
files. It accepts up to 512 KiB before parsing. The typed JSON decoder
requires named fields and rejects duplicate production condition names. It
allows up to 48 steps, 8 tightening sequences per step, 16 passes per
sequence, and 128 items in other lists or entries in a production condition
map. The [synthetic fixture](tests/fixtures/provider-procedure.json) shows
version 1.

Pass the delivering source’s registry ID and policy revision separately from the
provider document ID, document revision and any original OEM attribution. Use
the registered vehicle scope and independently established engine and variant
conditions. Omit an unrestricted optional vehicle condition. Set it to null
when the source restriction is unknown. Engine evidence is always required.
Production conditions under `variant.production` can specify exact codes such
as a plant or an inclusive numeric range for a serial number. Supply
independently confirmed codes as case-sensitive strings. Engine and other
variant identifiers also match exactly. Catalog make, model, market, and type
names match without regard to ASCII case. Make, model, and market names must be
trimmed, nonempty, and at most 80 bytes. The supported types are Car,
Motorcycle, and Light truck. Use ISO dates for a build period and omit either
bound for an open end. A null bound creates a gap on that row. A confirmed
bound can still rule out a vehicle outside the range.

Use an empty list for a confirmed absence of optional evidence such as tools
or links. Omitted or null lists of evidence leave coverage unknown. The
procedure needs at least one exact applicability row and 1–32 ordered steps
to produce a complete record. An omitted or null provenance or variant object
supplies missing evidence for review. Each tightening sequence needs its
numbered passes and a source-confirmed `tighten` or `loosen` action for each
pass. Omit `max_value` for a confirmed single measurement. Use null if the
upper end of a range is unknown.

The candidate keeps the normalized evidence, match status and coverage gaps
for staff review. A complete candidate provides the existing title, text,
citation and step list together with its structured procedure. Acquisition,
retention and publication permissions and human review still apply.

## Licensed repair imports

Register the provider as an **Import** source for **Repair procedures**. An
admin records the agreement, activates the source and enables each approved
delivery method separately. Imports require permission to retain normalized
records. The separate raw-file and publication settings govern original files
and reviewed search results. Reference subscriptions and live-only APIs use
their existing access paths.

Open **Repair procedures** for a vehicle with a confirmed engine code, then
select **Import procedure**. Choose the source, operation code and approved
delivery method. For a file, select the canonical procedure JSON. Operation
codes use letters and numbers with hyphens between words, such as
`head-gasket`. The backoffice normalizes case, spaces and underscores. The
canonical document's `operation` must match the selection. Enter the confirmed
engine code and any verified transmission and build date when registering an
exact vehicle. The vehicle registration API accepts the other confirmed
`repair_variant` fields from the procedure schema. Free-text configuration
does not establish a separate fitment. When the confirmed fitment is already
registered, open the existing vehicle record. Register a source and record
approval for the new scope when an existing grant is limited to a different
vehicle.

An authorized repair API uses the existing server-side
`BACKOFFICE_API_CONNECTORS` setting. Its adapter returns a canonical
procedure JSON object as the entire response, without a `result_pointer`.
The request includes `make`, `model`, `modelYear`, `market`, `type`,
`engine` and `operation`. It adds confirmed `buildDate`, `generation`,
`transmission`, `drivetrain`, `body` and `ecu` when available. The optional
`production` query value is a JSON object of confirmed condition names and
exact codes. Leave vehicle and operation parameter names out of the saved
connector URL. Other fixed query parameters can remain. The adapter must
have approval to supply the response for durable intake. An admin enables the method after configuring the connector.
For a changed connector, select **Approve the replacement repair API
connector** in **Source permissions** and save. Responses marked `no-store`,
`no-cache` or `private` cannot enter this workflow.

The procedure stage shows the latest attempt, provider document revision,
and any failure. A reviewer can inspect tightening passes, provenance and
coverage gaps. An incomplete procedure has coverage diagnostics for staff
review and no publishable steps. **View coverage gaps** opens its diagnostics after
publication while current source permissions allow staff review. An accepted
record enters exact-vehicle search after a reviewer publishes its release.
A visible repair procedure clears the default gap for its operation.
Other named gaps and custom reviewed coverage remain. After review clears
all named default gaps, the stage still notes that other procedures may
need review.
An import never sends its evidence to Gemini.

The worker resumes interrupted attempts and leaves the last published release
available during provider acquisition and private archive writes.
Permission changes, cancellation and publication may briefly return a
conflict while the affected request is dispatching or committing its archive.
During the provider response body transfer, a permission change can take
effect and prevents an unauthorized result from being saved.

A matching source document revision for the registered vehicle and
operation uses the existing candidate. A dismissed candidate can be replaced. When
a permission change withdraws the previous candidate, current permission
can authorize a fresh review.

The private `BACKOFFICE_RAW_BUCKET` holds the original bytes of complete,
applicable documents when the source grants raw retention. A vehicle-scoped
source can retain a multi-vehicle document only as normalized evidence for
the matching vehicle. Out-of-scope results leave only staff coverage
diagnostics. PostgreSQL tracks the bucket and checksum before upload so a
worker can recover an already stored response or file after an interruption.
If the original file never reached storage, the operator who started the
run can select **Re-upload original file** on that run and submit the same
file again. After a bucket change, an API retry checks the recorded buckets
for the original object and still requires bytes matching the original
checksum. To review a changed response, start a new import.
Resubmitting the exact original of a published file can restore a deleted
archive generation or store a copy in the newly configured bucket. Apply the agreement's retention and
removal requirements to both archived objects and pending upload entries.

### Service manuals, wiring and other repair documents

Register an **Import** source for the relevant information stage and confirm the
delivery and usage permissions for that stage. A procedure approval is specific
to its source and stage. For example, register a wiring source with its own
agreement and approved connector if using both
[MOTOR Service Procedures](https://www.motor.com/products-services/data-products/service-procedures/)
and [MOTOR Wiring Diagrams](https://www.motor.com/products-services/data-products/wiring-diagrams/).
[TecRMI](https://rmi-services.tecalliance.net/docs/ServiceOverview.html) also exposes
separate modules for manuals, wiring, diagnostics and component locations. An
adapter needs to map the format of the contracted feed into the intake schema.

Select the registered vehicle and the relevant stage, then choose **Import
document**, a source, and a subject code such as `power-distribution`. The worker
uses the same vehicle parameters and source permission checks as procedure
imports. It adds the `stage` parameter for document requests and uses
`operation` for the subject code. A connector must return the document as the
entire response. Approved files use the same JSON format. Each run imports one
document or manual chapter.

Version 1 documents use the procedure schema's `provenance` and
`applicability` objects and provide `kind`, `operation`, `title` and `text`.
The subject and kind must match the request and stage. The source's exact
market, engine, and any specified equipment or production requirements must
match the registered vehicle.

| Stage | Document kinds | Content |
| --- | --- | --- |
| `service-manuals` | `service_manual` | Manual sections or files |
| `wiring` | `wiring_diagram`, `connector_view`, `pinout`, `ground_location`, `splice_location`, `fuse_location`, `relay_location`, `component_location` | Images or PDFs for diagrams and connector views. For a pinout, use `pins` entries with `connector`, `terminal`, `function`, and optional `wire_color`. |
| `diagnostics` | `diagnostic` | Use the DTC or diagnostic subject as the operation. Include ordered `diagnostic_tests` entries with `instruction`, `conditions`, and `expected_result`. |
| `torque` | `tightening_specification` | `tightening` entries use the procedure schema's tightening sequence, pass and replacement requirements. |
| `schedule`, `fluids`, `parts`, `tires` | `maintenance_schedule`, `fluid_specification`, `part_fitment`, `tire_wheel_specification` | Specifications, values, applicability conditions and exceptions in titled sections. |
| `bulletins`, `owner`, `labor` | `service_bulletin`, `owner_manual`, `labor_time`, `parts_pricing` | Sourced document text, sections and approved attachments. |

The optional `sections` list contains `title` and `text` pairs. Each `assets`
entry contains a `title`, a `media_type` of `application/pdf`, `image/png` or
`image/jpeg`, and either a stable authorized HTTPS `url` or
`content_base64` with the file bytes. Each document accepts up to 16 assets,
8 MiB of binary data in total, and 12 MiB of JSON. Use separate chapters
or a provider link for larger manuals. Embedded files require raw retention
permission for the entire document scope. The original stays in the private
archive. Staff can download its files during review. Once published, the
repair API returns authenticated download paths and searches the title,
subject, section text and other structured fields. Search results carry
metadata and links without embedding file bytes. Both search and downloads
check current source permissions.

### Toyota TIS

The existing Toyota TIS entry (`toyota`) is **Reference only** for authorized
staff readers. Ingestion is inactive. The
[Toyota TIS terms](https://one.tis.toyota.com/techInfoPortal/staticcontent/en/techinfo/html/prelogin/footer.legalstuff.html)
cover North American Toyota, Lexus and Scion vehicles and restrict
integration and automated collection to approved methods.

The tests map vehicle, market and engine codes from the
[synthetic fixture](tests/fixtures/toyota-tis.json) into the shared intake
format. The fixture uses a fabricated document and identifier scheme. Tests
verify distinct engines in the same model year, exact country matching,
unresolved engines, and preservation of document ID, revision and citation.

Before enabling production import, obtain an approved agreement covering the
intended use, confirm a supported delivery route, and verify a representative
sample for the intended market. Confirm the sample's document identity and
revision, citation, and exact vehicle and engine applicability. Record the
approved intake route and usage permissions in the source registry.

### ALLDATA

ALLDATA DIY (`alldata-diy`) is **Reference only** for staff evaluation.
Ingestion is inactive. The ordinary ALLDATA product terms restrict automated
collection and commercial use. [ALLDATA terms of use](https://www.alldata.com/us/en/terms-and-conditions-2026)

Before enabling a separate commercial source, obtain an approved agreement
for the intended market and confirm a delivery route that ALLDATA supports
and that the agreement authorizes. In the commercial source's registry entry,
record the agreement, the approved route and each grant separately, including
raw retention, normalized retention, publication, and any proposed AI use.
Record the applicable retention periods and removal requirements. The current
intake keeps imported evidence out of Gemini.

Verify a representative sample from the approved route for that market.
Check the exact make, model, model year, market, vehicle type and engine,
along with the original OEM, document ID, revision and citation. The tests
map a [synthetic commercial-feed example](tests/fixtures/alldata-commercial.json)
through the shared intake and verify that the candidate records the registered
delivery source and preserves the original OEM and document details separately.

### GM Service Information

The existing GM Service Information entry (`gm`) is **Reference only** for
authorized staff readers. Ingestion is inactive. GM offers its service manuals
by subscription through ACDelco. [GM service repair manuals](https://www.gmparts.com/trade-professionals/service-repair-manuals)

The [synthetic GM SI fixture](tests/fixtures/gm-si.json) tests the existing
2012 Chevrolet Traverse pilot for the United States. It uses a fabricated
engine code and document identifiers. The engine match requires independent
confirmation of the selected vehicle's engine code. The fixture retains the
service manual revision, citation and prerequisite procedure reference. An
unverified prerequisite target produces a review gap and blocks completion.

Before enabling production import, obtain an approved agreement, confirm a
supported delivery route that it authorizes and verify a representative sample
for the intended market. Check the exact engine applicability, document ID,
revision, citation and prerequisite targets. Record the agreement, route and
separate grants for raw retention, derived retention, publication and any
proposed AI use in the source registry.

### Ford Motorcraft Service

The Motorcraft Service Workshop Manual entry (`ford-motorcraft`) is
**Reference only** for authorized staff readers. Ingestion is inactive.
Motorcraft lists repair manuals among its technical resources and notes that
some resources may require a subscription or fee. [Motorcraft technical resources](https://www.motorcraft.com/us/en_us/home/technical-resources.html/1000)

The [synthetic Ford fixture](tests/fixtures/ford-motorcraft.json) maps two
inclusive build-date ranges for the same fictional vehicle and engine.
Tests verify each range boundary, reject a different engine or a date outside
both ranges, and surface gaps for a missing selected build date or incomplete
source applicability. Both endpoints are required for each fixture range.

Before enabling an import source, obtain a signed agreement for the intended
market and use a delivery route that Ford supports and the agreement authorizes.
When Ford provides the approved delivery format, record it with the route,
market and agreement in the import source's **License or agreement** field.
Record each usage grant separately for raw retention, derived retention,
publication and any proposed AI use. Verify a representative sample from that
route for the intended market, including document ID, revision, citation,
engine and build dates.

### Nissan & INFINITI TechInfo

The TechInfo publications entry (`nissan-techinfo`) is **Reference only** for
authorized staff readers. Ingestion is inactive. Online Viewing includes
service manuals and technical service bulletins. TechInfo's conversational
search returns an answer with links to its sources. The terms restrict
reproduction and distribution of protected material. [TechInfo Help](https://www.nissan-techinfo.com/help) · [Terms of Use](https://www.nissan-techinfo.com/terms)

The [synthetic TechInfo fixture](tests/fixtures/nissan-techinfo.json) maps a
service manual procedure to shared intake with its original document ID,
revision, citation and exact vehicle and engine applicability. Bulletins and
conversational results retain their own evidence type, identity, citation and
any manual reference for review. Only the underlying service manual procedure
can produce a complete service manual record.

Before enabling import, obtain an approved agreement for the intended market
and confirm a delivery route that TechInfo supports and the agreement
authorizes. Record the agreement, market, route and separate grants for
raw retention, derived retention, publication and any proposed AI use in the
source registry. Verify a representative service manual sample from that market
against its exact vehicle and engine applicability, document ID, revision and
citation.

### MOTOR Service Procedures

MOTOR offers API and bulk-file delivery and indexes procedures by vehicle
system, component and operation. [MOTOR Service Procedures](https://www.motor.com/products-services/data-products/service-procedures/)

The [synthetic MOTOR fixture](tests/fixtures/motor-service-procedures.json)
exercises vehicle lookup, procedure selection and cross-references. It
matches the confirmed engine and catalog fitment, then looks up the
operation by the provider vehicle identifier. It resolves cross-references
within that vehicle's results and keeps each reference's source citation
separate from its target's citation. Missing or ambiguous results produce
coverage gaps. The fixture uses invented keys and content. Confirm the
actual licensed formats against the [MOTOR developer resources](https://www.motor.com/developer-hub/)
and a representative sample before integrating either delivery route.

The `motor-service-procedures` import source starts inactive with both
delivery permissions disabled. Record the approved agreement, intended
market, supported delivery route and verified sample in the source registry
before activation. Verify that the sample preserves the exact vehicle and
engine, operation, document ID, revision, citation and cross-reference targets.

- Enable **Authorized API** (`procedure_api`) only with API approval
  and an approved server-side connector for the current registry source.
- Enable **Approved files** (`procedure_file`) only with bulk-file
  approval and a verified file format. Convert approved files to canonical
  procedure JSON before import.

Both routes require permission to retain normalized records. Record raw
retention, publication and any proposed AI use as separate rights. This
repair import workflow keeps evidence out of Gemini.

### TecRMI Manuals

The [TecRMI Manuals interface](https://tecrmi-services.tecalliance.net/docs/PDF/REST/ServiceTm_REST.pdf)
uses a vehicle `TypeId`. Check that type and country with
`VehicleHasManuals`, select a `ManualId` from the country and language
topic tree returned by `ManualList`, and retrieve the manual as an HTML
string with `ManualHtml`.

The [synthetic fixture](tests/fixtures/tecrmi-manuals.json) tests this
sequence and maps selected HTML into shared intake for approved files.
It keeps the lookup's vehicle applicability, the document ID and any
available revision, citation and OEM attribution. It reads procedure
evidence from one marked article directly under the HTML body. Within
that article, it preserves ordered steps and checks linked manuals
against the selected topic tree. It accepts marked article and step
sections, inline link labels and empty bookmarks. Missing or ambiguous
results, unsupported article placement or visibility controls, and
unsupported markup within the article produce coverage gaps. The
fixture envelope, added provenance and HTML markers are test data.
Verify the actual response format and markup on an approved sample
before use.

The `tecrmi-manuals` source starts inactive in **API only** mode with
caching off and no corpus rights. Before enabling live access, record a
signed agreement, an approved connector and a verified sample for the
intended market. Confirm the agreement's end-user identification rules.
The published terms require a distinct identifier for each end user when
they use the data, and the Manuals API documents `ConsumerId` for this
purpose. The current live connector uses vehicle inputs and static
credentials. Keep the source inactive until an approved connector can
send the required identifier for each authenticated end user, or the
signed agreement expressly allows a different identification method that
the connector supports. If per-user identification applies, verify with
two users looking up the same vehicle that their provider requests carry
distinct approved identifiers. [TecRMI terms §3.1.2.5](https://a.storyblok.com/f/297549/x/00d0febb87/gtc-en.pdf#page=17)
and [ManualHtml request §13](https://tecrmi-services.tecalliance.net/docs/PDF/REST/ServiceTm_REST.pdf#page=16).

The no-cache smoke test wraps the synthetic HTML string
in an object for the existing live connector's result pointer. It
verifies that each repeated lookup returns fresh HTML from the provider
without saving the manual or creating a procedure.

Keep `cache_hours` at zero unless the signed agreement explicitly allows
retention for that route and data. TecAlliance's published terms make
caching conditional and restrict caching under usage-based pricing and
for RMI Notes. Confirm each grant against the actual agreement.
[General terms §§1.6.6 and 1.9](https://a.storyblok.com/f/297549/x/00d0febb87/gtc-en.pdf#page=2)
and [TecRMI terms](https://a.storyblok.com/f/297549/x/00d0febb87/gtc-en.pdf#page=17).

Use a separately approved **Import** route for any permitted durable
procedure intake. Verify the market and delivery format and convert the
approved material to canonical procedure JSON before import. Record
separate approvals for raw retention, normalized retention, publication
and any proposed Gemini processing. The API-only source grants none of
these rights, and the procedure import workflow keeps evidence out of
Gemini.

## Local development

Start a disposable PostgreSQL server over loopback or a local Unix socket.

```sh
export BACKOFFICE_DATABASE_URL='host=127.0.0.1 port=5432 user=postgres dbname=garageaid_backoffice'
export BACKOFFICE_DEV_LOGIN=true
cargo run --locked --manifest-path backoffice/Cargo.toml
```

Open `http://127.0.0.1:8080/onboarding`. The local development sign-in is restricted to
loopback. Production uses Google sign-in and role-based access. The portal and API use the
same HTTPS hostname. See the [GCP deployment runbook](../deploy/gcp/README.md) for infrastructure and secrets.

The smoke test creates fixture records and needs a disposable database and
`psql`. It starts both binaries and checks exact-engine repair imports,
private storage, retention restrictions, the human review gate, lease
recovery, revocation and the planner's outbound data boundary. Provider,
storage and Gemini requests use loopback fixtures.

```sh
cargo build --locked --manifest-path backend/Cargo.toml --bin garageaid-backend
cargo build --locked --manifest-path backoffice/Cargo.toml
python3 backoffice/tests/smoke.py \
  backoffice/target/debug/garageaid-backoffice backend/target/debug/garageaid-backend
```
