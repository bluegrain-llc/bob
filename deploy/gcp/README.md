# GarageAid on Google Cloud

One HTTPS hostname serves the backoffice, its vehicle onboarding workspace and
the app API. Caddy sends `/v1/*` and `/api/obd/scripts/v1/*` to the main API
and serves the browser portal and its staff API on the same origin. Staff sign
in with Google. The mobile API accepts the existing app bearer token.

A Compute Engine VM in `us-central1` runs both services. The app keeps SQLite
on its attached disk. Cloud SQL holds onboarding state, and a private regional
Cloud Storage bucket holds permitted source files. GitHub Actions uses workload
identity federation and IAP to reach the VM.

## Provision once

1. From the owner account of a dedicated billing-enabled GCP project, run
   `deploy/gcp/provision.sh PROJECT PERSONAL_GCLOUD_ACCOUNT`. This command
   creates billable resources. If provisioning stops partway through, check
   what exists before resuming the remaining commands.
2. Point the production hostname's DNS A record to the reported VM address.
   Create a Google OAuth **Web application** client and register
   `https://GARAGEAID_HOST/auth/google/callback` as the authorized redirect URI.
   Configure the consent screen for the intended staff. The backoffice
   authorizes Google subjects from verified ID tokens.
3. In Cloud SQL, create an application user with a generated password and grant
   it `USAGE, CREATE` on the `public` schema in `garageaid_backoffice`. Keep
   authorized networks empty. The VM uses its Cloud SQL Auth Proxy and attached
   service account.
4. Format the new blank `garageaid-data` disk as ext4, mount it at
   `/var/lib/garageaid` and add its filesystem UUID to `/etc/fstab`. When
   migrating a VM with an existing filesystem, mount that filesystem.
5. Install the [Cloud SQL Auth Proxy v2](https://docs.cloud.google.com/sql/docs/postgres/connect-auth-proxy)
   Linux amd64 binary at `/usr/local/bin/cloud-sql-proxy`. Copy `deploy/gcp`
   to the VM over IAP and run
   `sudo ./setup-vm.sh GARAGEAID_HOST PROJECT:us-central1:garageaid-backoffice`.
   Rerun setup to migrate a VM from the earlier two-host configuration or to
   install updated service definitions. Use the hostname registered with Google.

## GitHub production environment

Use [the production environment](https://github.com/bluegrain-llc/bob/settings/environments)
and allow deployments from the `prod` branch. For an existing GCP identity
provider, run `deploy/gcp/configure-wif.sh PROJECT PERSONAL_GCLOUD_ACCOUNT` to
authorize the `prod` workflow and update its printed provider identifier in
GitHub if necessary.

| Environment variable | Value |
| --- | --- |
| `GARAGEAID_GCP_PROJECT` | Project ID |
| `GARAGEAID_GCP_ZONE` | `us-central1-a` |
| `GARAGEAID_GCP_VM` | `garageaid` |
| `GARAGEAID_WIF_PROVIDER` | Provider resource name printed by provisioning |
| `GARAGEAID_DEPLOY_SERVICE_ACCOUNT` | `garageaid-deploy@PROJECT.iam.gserviceaccount.com` |

Store the systemd environment bundles and Google OAuth credentials as
**environment secrets**. Add the OAuth client ID and secret as individual
values so they can be rotated without editing the backoffice bundle. For
command-line uploads, use private files outside the repository and pass their
contents over standard input.

```sh
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_MAIN_ENV < /private/main.env
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_BACKOFFICE_ENV < /private/backoffice.env
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_GOOGLE_CLIENT_ID < /private/google-client-id
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_GOOGLE_CLIENT_SECRET < /private/google-client-secret
```

Use systemd `EnvironmentFile` syntax with one assignment per line. Use the same
random `BACKOFFICE_CONSUMER_KEY` of at least 32 characters in both bundles.

| Secret | Variable | Value |
| --- | --- | --- |
| `GARAGEAID_MAIN_ENV` | `GARAGEAID_BEARER_TOKEN` | App API bearer token with at least 32 characters. |
| `GARAGEAID_MAIN_ENV` | `GARAGEAID_CONVERSATION_PROVIDER` | A provisioned provider such as `gemini`. |
| Both | `GEMINI_API_KEY` | Server-side Gemini key for the app and AI onboarding. |
| Both | `BACKOFFICE_CONSUMER_KEY` | Shared key for the two loopback services. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_DATABASE_URL` | `"host=127.0.0.1 port=5432 dbname=garageaid_backoffice user=garageaid_app password=GENERATED_PASSWORD"`. |
| `GARAGEAID_GOOGLE_CLIENT_ID` | `BACKOFFICE_GOOGLE_CLIENT_ID` | Google OAuth Web application client ID. |
| `GARAGEAID_GOOGLE_CLIENT_SECRET` | `BACKOFFICE_GOOGLE_CLIENT_SECRET` | Google OAuth Web application client secret. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_STAFF` | Quoted JSON map of Google subjects to role arrays, for example `'{"GOOGLE_SUB":["admin"]}'`. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_RAW_BUCKET` | The provisioned bucket name without `gs://`. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_GEMINI_MODEL` | Optional model override for AI stage selection. |

Credentials are available to the rollout job through the production
environment. The build artifact contains the tested binaries. The rollout
transfers the private environment files over IAP and installs root-owned
mode-0600 runtime copies. The installer restores the previous release and
environment files on failure. Retire old release directories after the rollback
window, and rotate credentials previously used by an older deployment.

## Release

Push the desired commit to `prod`. Every push builds and tests both services,
then deploys the tested binaries. Missing environment variables or secrets fail
the deployment with the setting names. The rollout checks both services,
`/onboarding`, the public staff and mobile API access gates, and the Google
sign-in redirect before keeping the release. You can also run **GCP backend and
backoffice** manually from `prod` to apply rotated secrets.

Open `https://GARAGEAID_HOST/onboarding` for the staff portal. Configure app
clients with the same base URL and their app bearer token. Published vehicle
information is available at `/v1/vehicle-information/{scope-id}`, with optional
`q` and `stage` query parameters.

Back up the Cloud SQL database and snapshot the main API's attached disk.
