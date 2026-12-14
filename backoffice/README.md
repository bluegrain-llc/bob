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

The smoke test creates fixture records and needs a disposable database. It starts
both binaries and checks that records require review, published procedures can be
searched through the main API, records survive a restart, and a revoked source
disappears from the published feed.

```sh
cargo build --locked --manifest-path backend/Cargo.toml --bin garageaid-backend
cargo build --locked --manifest-path backoffice/Cargo.toml
python3 backoffice/tests/smoke.py \
  backoffice/target/debug/garageaid-backoffice backend/target/debug/garageaid-backend
```
