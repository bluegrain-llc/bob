# Vehicle knowledge and provisioning

[Downloadable car knowledge](car-knowledge-packages.md) describes the phone's
persistent packages, shared components, automatic updates and package issue reports.

New model knowledge and individual car registrations are data. After deploying
this backend and Android version once, adding another model or car does not
require rebuilding the APK within the capabilities described below.

## Storage and isolation

| Data | Persistence | Isolation |
| --- | --- | --- |
| Source definitions, provenance, formula evidence, vehicle/year cards | SQLite/JSON files under `GARAGEAID_DIAGNOSTICS_ROOT` | Shared, deployment-owned knowledge; native lookups open indexes read-only |
| Individual cars | `vehicles` table in GarageAid's existing application SQLite database (`GARAGEAID_DB_PATH`, or the work-root path with `.sqlite3` extension) | Every lookup and registration binds the authenticated owner; `(owner,id)` is the key |
| Phone captures, imported observations, saved measurements | `GARAGEAID_DIAGNOSTICS_DATA_ROOT`, defaulting to the work-root path with `.diagnostics` extension | Owner-filtered indexes, private raw files, content hashes; registered car references also bind dataset/year |
| Phone car cache and capture archive | Private app storage `obd/<account hash>/` | Account key includes configured server/account; changing account opens another directory |

Previously, the phone had eight compiled model names, accepted only years
2000–2026, and labelled every snapshot `phone snapshot`. Private capture indexes
and source knowledge also used one configured root. Owner filtering existed,
but there was no persistent individual-car registry or capture binding to it.

The model is a shared dataset identifier such as `Toyota-Camry`; a car is a
UUID and a user-chosen name. Two cars of the same model/year have different
`vehicle:<uuid>` references. Upload checks the registered reference against
the authenticated owner's car and its model/year. A missing or foreign car is
rejected. Legacy free-text references remain accepted as unverified labels;
they are not retroactively assigned to a registered car.

Registrations and captures survive backend restarts and catalog replacement.
Neither registration nor a user-entered model/year establishes physical VIN,
engine, ECU identity, supported sensors or vehicle health. Formula definitions
are shared; actual replies and derived observations stay private.

## Provisioning a model

Build and verify the existing attributed catalog pipeline for the new dataset
and its exact supported source years, including `coverage-cards.sqlite3`.
Deploy the resulting data under `GARAGEAID_DIAGNOSTICS_ROOT`. Stage a complete
release directory. Activate it with an atomic directory exchange at the
configured real path, or restart the backend against the new release path.
Source-integrity checks reject symlinks. Do not modify a live set of
interdependent source files individually.

`GET /v1/diagnostics/models` reads distinct dataset/year pairs from the currently
deployed cards on each request. It returns `schema_version:1`, `models`, a
content-derived `revision`, and an explicit unverified-fitment flag. A missing
catalog returns an empty list with `catalog_available:false`; a broken database
fails the request. Android refreshes the list when opening OBD-II and on
**Refresh from the server**. Manual dataset entry allows a car to be registered
before its source knowledge is available. Card presence is not complete model
support, and accepting a year in 2000–2099 does not create source evidence for it.

This removes the APK model allowlist. It does not make the reader universal:
Android still uses the existing finite standard-emissions TCP snapshot and
acquires six scalar quantities. The backend's native phone analysis still
supports its 24 reviewed Service01 formulas. New catalog definitions and
references can be deployed as data, but a new phone polling sequence, OEM
session/route, decoder implementation, Bluetooth or USB transport requires
code. Server-side decoder work does not require an APK update unless phone
acquisition also changes. No downloaded executable or arbitrary adapter command
is introduced.

## Provisioning an individual car

In OBD-II settings, choose **Add a car**, enter a name, select or
enter the dataset identifier and model year, then save. The phone saves the
UUID locally first. When online it synchronizes with the server; offline cars
remain available for reading and synchronize when the list is refreshed or
their capture is uploaded. A failed synchronization preserves the local car
and snapshot. A second phone on the same account can refresh the registered
cars from the backend.

All endpoints require GarageAid's existing bearer authentication:

* `GET /v1/diagnostics/vehicles` lists this owner's registrations.
* `POST /v1/diagnostics/vehicles` registers the exact
  `{"id":"<canonical UUID>","name":"Customer / order","dataset":"Toyota-Camry","year":2015}`.
  Exact retries are idempotent; reusing an ID with different fields returns 409.
* `POST /v1/diagnostics/captures` retains the existing schema with
  `vehicle.reference="vehicle:<UUID>"`; callers cannot supply owner or paths.
* `GET /v1/diagnostics/vehicles/<UUID>/captures` lists the latest 100 receipts
  for that owner and exact car, without including another same-model car.

AI/helper `diagnostics.query(operation="vehicles",query="",dataset="",year="")`
lists up to ten owner registrations. Filter by name/ID, dataset or year to narrow
the result. Then query `phone_captures` with `query="vehicle:<UUID>"` to select
that car's receipts, and use a complete capture ID to retrieve hash-checked raw
events. Ordinary conversation history remains dialog-scoped; these tools do
not automatically inject another car's records into a conversation.

## Existing installations and offline tools

An installation that already has private capture files under the catalog root
must choose a data location explicitly. Startup fails with migration guidance
instead of silently showing an empty history. To retain the previous layout
temporarily, set `GARAGEAID_DIAGNOSTICS_DATA_ROOT` to the old catalog directory.

For separation, stop the backend and all offline capture writers. Move these
private items, if present, into a private writable directory: `captures/`,
`phone-captures.sqlite3`, `captures.sqlite3`, `capture-metrics/`, and
`capture-metrics.sqlite3`. Include any corresponding SQLite `-wal` and `-shm`
files; do not copy a live database without a SQLite backup/checkpoint. Keep the
application database containing owner identities and cars. Preserve raw JSON
bytes and hashes. Set `GARAGEAID_DIAGNOSTICS_DATA_ROOT` to the new directory and restart.
Use owner-only filesystem permissions; keep private files out of catalog packs.

Offline capture import/search uses `--root` for the private directory. Formula
derivation now accepts a separate catalog path:

```sh
python3 -m diagnostics.capture_metrics --root /srv/garageaid/private-obd \
  --catalog-root /srv/garageaid/catalog derive CAPTURE_ID --owner OWNER_UUID \
  --event-index 1 --message-index 0 --definition-dataset SAEJ1979 \
  --definition-pointer /commands/0/signals/0 --source-sha256 SOURCE_SHA256 --save

python3 -m diagnostics.mcp --root /srv/garageaid/catalog \
  --capture-root /srv/garageaid/private-obd --capture-owner OWNER_UUID
```

Those selector values are placeholders, not a valid formula binding. Select
the actual pointer and source hash from the deployed catalog. MCP's private
path and owner are process configuration, never model tool arguments.

Verification covers dynamic catalog replacement, persistence, owner and
same-model-car isolation, registration retries/conflicts, future-year claims,
separate source/private roots and unchanged raw capture hashes. These are
software checks; vehicle/adapter compatibility requires live evidence.

Deployment settings also accept the legacy BOB_* names when the corresponding GARAGEAID_* name is absent.
