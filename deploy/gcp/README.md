# GarageAid on Google Cloud

One HTTPS hostname serves the backoffice, its vehicle onboarding workspace and
the app API. Caddy sends `/v1/*` and `/api/obd/scripts/v1/*` to the main API
and serves the browser portal and its staff API on the same origin. Staff sign
in with Google. The mobile API accepts the existing app bearer token.

A Compute Engine VM in `us-central1` runs the API, Live voice worker and backoffice. The app keeps SQLite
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
   install updated service definitions, including the Live voice unit and its
   dedicated Linux account. Use the hostname registered with Google.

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
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_LIVE_VOICE_ENV < /private/live-voice.env
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_GOOGLE_CLIENT_ID < /private/google-client-id
gh secret set --repo bluegrain-llc/bob --env production GARAGEAID_GOOGLE_CLIENT_SECRET < /private/google-client-secret
```

Use systemd `EnvironmentFile` syntax with one assignment per line. Use the same
random `BACKOFFICE_CONSUMER_KEY` of at least 32 characters in both bundles.

| Secret | Variable | Value |
| --- | --- | --- |
| `GARAGEAID_MAIN_ENV` | `GARAGEAID_BEARER_TOKEN` | App API bearer token with at least 32 characters. |
| `GARAGEAID_MAIN_ENV` | `GARAGEAID_CONVERSATION_PROVIDER` | A provisioned provider such as `gemini`. |
| Main and backoffice | `GEMINI_API_KEY` | Server-side key for those services when they use Gemini. |
| `GARAGEAID_LIVE_VOICE_ENV` | `GEMINI_API_KEY` | Optional separate Gemini Live key. The rollout otherwise copies only the Gemini key and Live settings from the main bundle. |
| `GARAGEAID_LIVE_VOICE_ENV` | `GARAGEAID_GEMINI_LIVE_MODEL`, `GARAGEAID_GEMINI_LIVE_VOICE` | Optional model and voice overrides. |
| Both | `BACKOFFICE_CONSUMER_KEY` | Shared key for the two loopback services. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_DATABASE_URL` | `"host=127.0.0.1 port=5432 dbname=garageaid_backoffice user=garageaid_app password=GENERATED_PASSWORD"`. |
| `GARAGEAID_GOOGLE_CLIENT_ID` | `BACKOFFICE_GOOGLE_CLIENT_ID` | Google OAuth Web application client ID. |
| `GARAGEAID_GOOGLE_CLIENT_SECRET` | `BACKOFFICE_GOOGLE_CLIENT_SECRET` | Google OAuth Web application client secret. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_STAFF` | Quoted JSON map of Google subjects to role arrays, for example `'{"GOOGLE_SUB":["admin"]}'`. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_RAW_BUCKET` | The provisioned archive bucket name without `gs://`. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_API_CACHE_BUCKET` | Private API-response cache bucket name without `gs://`. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_API_CONNECTORS` | Server-side JSON map of approved API-only connectors and credentials. |
| `GARAGEAID_BACKOFFICE_ENV` | `BACKOFFICE_GEMINI_MODEL` | Optional model override for AI stage selection. |

Credentials are available to the rollout job through the production
environment. The build artifact contains the tested binaries. The rollout
transfers the private environment files over IAP and installs root-owned
mode-0600 runtime copies. The installer restores the previous release and
environment files on failure. Retire old release directories after the rollback
window, and rotate credentials previously used by an older deployment.

## API cache on an existing deployment

New installations provision a separate cache bucket. For an existing project,
run these commands once from the repository root with its administrator account.

```sh
gcloud storage buckets create "gs://PROJECT-api-cache" --project=PROJECT \
  --location=us-central1 --uniform-bucket-level-access --public-access-prevention \
  --soft-delete-duration=0 --lifecycle-file=deploy/gcp/api-cache-lifecycle.json
gcloud storage buckets add-iam-policy-binding "gs://PROJECT-api-cache" --project=PROJECT \
  --member="serviceAccount:garageaid-runtime@PROJECT.iam.gserviceaccount.com" \
  --role=roles/storage.objectUser
```

Keep versioning and soft delete disabled on this disposable cache bucket so
expired responses can be removed. The backoffice removes expired or revoked
entries. The bucket lifecycle rule bounds storage if cleanup cannot run. The
application archives remain in the separate raw bucket. Update the backoffice
environment secret and redeploy. See the [connector setup and verification
flow](../../backoffice/README.md#api-only-sources).

## Release

Push the desired commit to `prod`. GitHub Actions runs the backend and
backoffice checks, then installs the versioned service units and binaries.
The rollout verifies the API's connection to the worker, a real Gemini audio
reply, onboarding, public access gates, and Google sign-in. It rolls back the
binaries if those checks fail. On success the workflow applies the Cloud
Monitoring dashboard and availability policy. Run **GCP backend and backoffice**
from `prod` to reapply a release after rotating secrets.

Open `https://GARAGEAID_HOST/onboarding` for the staff portal. Configure app
clients with the same base URL and their app bearer token. Published vehicle
information is available at `/v1/vehicle-information/{scope-id}`, with optional
`q` and `stage` query parameters.

Back up the Cloud SQL database and snapshot the main API's attached disk.

## Internal Android builds

After production verification, CI signs two Android packages. The `prod`
package uses `https://garageaid.bluegrain.org`. The `testenv` package uses
`http://100.83.203.0:18787` and needs access to the local deployment on
Tailscale. Its package ID is `com.bluegrain.garageaid.testenv`, so it can
be installed alongside production. Both use the same app screens and setup flow.

Install links are in the **Internal Android builds** job summary for the
production run. CI writes the credential-bearing APK and AAB to a private
Cloud Storage bucket. The `release` GitHub environment supplies
`GARAGEAID_PROD_APP_BEARER_TOKEN` for production and
`GARAGEAID_TESTENV_APP_BEARER_TOKEN` for testenv. Use
`configure-internal-android.sh PROJECT GCLOUD_ACCOUNT` to provision the private
bucket and its separate CI publisher identity.

For a local test build, set `GARAGEAID_TESTENV_APP_BEARER_TOKEN` and run
`android/gradlew -p android -PgarageaidEnvironment=testenv assembleDebug`.
Choose `-PgarageaidEnvironment=prod` with `GARAGEAID_APP_BEARER_TOKEN` for a
local production build.

## Live voice monitoring

`garageaid-live-voice` owns the Gemini Live connection and credentials. The app
uses the usual authenticated API WebSocket. The API sends validated turns to
`/run/garageaid-voice/session.sock` and retains dialog history and device
action receipts. `sudo systemctl restart garageaid-live-voice` restarts only
voice. In-flight Live turns can fail during a restart. The phone keeps its
drafts and can use Vosk for subsequent questions.

### Activate Cloud Monitoring

The production pipeline installs and configures the Ops Agent, dashboard and
availability policy. For an existing project, enable the Monitoring and Logging
APIs and give the VM runtime account `roles/monitoring.metricWriter` and
`roles/logging.logWriter`. Give the deploy account
`roles/monitoring.dashboardEditor` and `roles/monitoring.alertPolicyEditor`.
`provision.sh` sets these up for new projects.

The [scrape configuration](ops-agent-live-voice.yaml) uses loopback endpoints.
Add a notification channel to the **GarageAid Live voice unavailable** policy
when notifications are needed. Subsequent deployments preserve the channels.
See [Prometheus collection on Compute Engine](https://docs.cloud.google.com/monitoring/agent/ops-agent/prometheus).

### Investigate a slow or failed turn

Open **GarageAid Live voice** in Cloud Monitoring. Check both scrape targets
and backend reachability first. A successful readiness check uses a local
handshake and makes no Google request. Google authorization, quota and service
errors appear under worker outcomes after real turns. Compare active requests,
CPU and memory for the two processes when latency rises.

| What to inspect | What the timer includes |
| --- | --- |
| API `request_prepare`, `server_tool`, `save_response` | Validation and context loading, server-side tool evaluation, and the dialog write |
| API `worker_connect`, `worker_setup`, `worker_step` | Private transport handshake, worker plus Google setup, and a model step including relay overhead |
| API `prepared_worker_claim`, `prepared_worker_miss` | Claiming a ready Gemini session or falling back to setup before any input is sent |
| API `device_action` | Time from dispatching a device action until the phone reply is received |
| Worker `upstream_connect`, `upstream_setup`, `upstream_input`, `upstream_response` | Google WebSocket connection, Gemini setup, sending input and waiting for each tool call or final response |
| Worker `upstream_first_audio`, API `first_audio_received` | First audio from Gemini after the initial input was sent, and first audio received by the API since it accepted the request |
| Worker `worker_event_write`, API `app_event_enqueue`, `app_socket_write` | Time to relay each audio or text event across the socket, through the API queue and onto the public WebSocket |

Recent Android builds prepare a fresh Gemini session on wake or speech
onset. It accepts only one turn and expires after 25 seconds without use.
Compare `prepared_worker_claim` with cold `worker_setup` timings.
Tool turns can include several model steps. First-audio timings include any
tool waits before the first audio. The charts show server timing through
WebSocket writes. Phone audio capture, network transit outside the backend and
speaker playback are outside that measurement. Percentiles are estimates from
histogram buckets and need enough traffic to be representative.

For an individual turn, search the two unit journals by the request UUID.
Both log the outcome, final processing stage and elapsed milliseconds by stage.
Repeated stage timings are summed for that request. Metrics use only stage and
outcome labels. Voice monitoring contains no credentials, transcripts, prompts,
photos or audio.

```sh
curl -fsS http://127.0.0.1:18788/metrics
curl -fsS http://127.0.0.1:18789/metrics
sudo journalctl -u garageaid-live-voice -u garageaid-main --since '30 minutes ago' |
  grep -F "$REQUEST_ID"
```
