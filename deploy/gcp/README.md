# GarageAid on Google Cloud

A Compute Engine VM in `us-central1` runs the main API and the separate
backoffice behind Caddy HTTPS. The main API keeps its existing SQLite format
on an attached persistent disk. Cloud SQL holds onboarding state and versioned
publications. A private, same-region Cloud Storage bucket holds permitted source
artifacts. GitHub Actions authenticates with Workload Identity Federation and
uses IAP and OS Login for deployments. There are two runtime environment
bundles in Secret Manager.

## Provision once

1. Use a dedicated billing-enabled GCP project. From its owner account, run
   `deploy/gcp/provision.sh PROJECT PERSONAL_GCLOUD_ACCOUNT`. This creates
   billable resources. If a command fails after provisioning has started,
   resume at the failed command after checking the resources already created.
2. Point two DNS A records, one for the API and one for the backoffice, to the
   reported VM address. Google sign-in needs an OAuth **Web application**
   client. Register `https://ADMIN_HOST/auth/google/callback` as an authorized
   redirect URI and configure the consent screen for the intended staff. The
   backoffice authorizes Google account subjects from verified ID tokens.
3. In Cloud SQL, create the built-in application user and grant it
   `USAGE, CREATE` on the `public` schema **in the `garageaid_backoffice`
   database**. Use a generated password. Keep Cloud SQL authorized networks
   empty. The VM's Cloud SQL Auth Proxy connects using its attached service
   account.
4. On the VM, initialize the new blank `garageaid-data` disk with an ext4
   filesystem, mount it at `/var/lib/garageaid`, and add its filesystem UUID
   to `/etc/fstab` so it remounts on reboot. If the disk is already formatted,
   mount the existing filesystem. The main API service checks that this
   directory is a mount point before opening SQLite.
5. Install the [Cloud SQL Auth Proxy v2](https://docs.cloud.google.com/sql/docs/postgres/connect-auth-proxy)
   Linux amd64 binary at `/usr/local/bin/cloud-sql-proxy`. Copy the
   `deploy/gcp` directory to the VM using `gcloud compute scp` through IAP.
   There, run `sudo ./setup-vm.sh API_HOST ADMIN_HOST PROJECT:us-central1:garageaid-backoffice`.
   The script configures the loopback services and HTTPS proxy.
6. Add both environment bundles to Secret Manager as their first versions,
   using the values below. Use the same generated `BACKOFFICE_CONSUMER_KEY`
   in both bundles. Keep the OAuth client secret, DB password, app bearer
   token and provider keys in Secret Manager. The installer reads the bundles
   on the VM into root-owned mode-0600 systemd environment files. GitHub
   Actions needs only the deployment metadata.

## Runtime environment

Use systemd `EnvironmentFile` syntax, one assignment per line. Keep local
files with actual values outside the checkout and restrict them to the owner.

| Secret | Variable | Value |
| --- | --- | --- |
| `garageaid-main-env` | `GARAGEAID_BEARER_TOKEN` | API bearer token, at least 32 characters. Existing clients must be configured for the production API host and token. |
| `garageaid-main-env` | `GARAGEAID_CONVERSATION_PROVIDER` | For a clean VM, use a configured hosted provider such as `gemini`. Choosing Codex also requires provisioning its CLI and authentication on the VM. |
| `garageaid-main-env` | `GEMINI_API_KEY` | Server-side Gemini key when using Gemini. |
| Both | `BACKOFFICE_CONSUMER_KEY` | Shared server-to-server secret, at least 32 characters. |
| `garageaid-backoffice-env` | `BACKOFFICE_DATABASE_URL` | `host=127.0.0.1 port=5432 dbname=garageaid_backoffice user=garageaid_app password=GENERATED_PASSWORD`. Quote the whole assignment value with double quotes. |
| `garageaid-backoffice-env` | `BACKOFFICE_GOOGLE_CLIENT_ID`, `BACKOFFICE_GOOGLE_CLIENT_SECRET` | OAuth Web application credentials. |
| `garageaid-backoffice-env` | `BACKOFFICE_STAFF` | JSON map of stable Google subjects to role arrays, e.g. `BACKOFFICE_STAFF='{"GOOGLE_SUB":["admin"]}'`. Admin can run and review stages and manage permissions. Operator and reviewer can be granted independently. |
| `garageaid-backoffice-env` | `BACKOFFICE_RAW_BUCKET` | The provisioned bucket name without `gs://`. |
| `garageaid-backoffice-env` | `GEMINI_API_KEY`, `BACKOFFICE_GEMINI_MODEL` | Gemini key and model for AI-assisted stage selection. |

Add versions using Secret Manager or `gcloud secrets versions add SECRET --data-file=PATH --project=PROJECT --account=ACCOUNT`. A deployment picks up the latest versions. On a failed rollout the previous binary pair and its environment files are restored. Old successful release directories retain the environment versions used for rollback. Remove retired directories and obsolete secret versions after the rollback window. Back office rows are backed up by Cloud SQL scheduled backups. Snapshot the main server's attached disk for recovery.

## Enable deployment

Create a GitHub environment named `production` with deployments from `main`.
Set these environment variables.

| Variable | Value |
| --- | --- |
| `GARAGEAID_GCP_PROJECT` | Project ID |
| `GARAGEAID_GCP_ZONE` | `us-central1-a` |
| `GARAGEAID_GCP_VM` | `garageaid` |
| `GARAGEAID_WIF_PROVIDER` | Provider resource name printed by provisioning |
| `GARAGEAID_DEPLOY_SERVICE_ACCOUNT` | `garageaid-deploy@PROJECT.iam.gserviceaccount.com` |

Set the **repository Actions variable** `GARAGEAID_GCP_DEPLOY_ENABLED` to
`true` when DNS, the VM and runtime secrets are ready. Run **GCP backend and
backoffice** from `main` for the first rollout. Subsequent backend, diagnostics,
backoffice or deployment changes on `main` run the pipeline automatically. The
workflow checks both local and public health endpoints before keeping a release.
VM service definitions are installed with `setup-vm.sh` when infrastructure is
provisioned. Rerun that script when updating the VM service configuration.

The API bridge is `GET /v1/vehicle-information/{scope-id}` on the main host,
with optional `q` and `stage` parameters. Use the existing main API bearer
token. The published response includes exact vehicle scope, individual records,
citations, ordered steps when supplied, and coverage gaps.
