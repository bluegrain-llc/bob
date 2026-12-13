# GarageAid backoffice

The browser backoffice includes vehicle information onboarding at `/onboarding`.
Staff start runs manually or with AI. It maintains exact vehicle scopes, source access and retention
permissions, individual jobs, review, coverage gaps and versioned publication.
Car and motorcycle records use the same workflow. The initial automated
connectors cover US NHTSA VIN decoding and model-level recalls. Other stages
can receive permitted manual evidence. Paid and API-only sources remain visible
with their access restrictions.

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
