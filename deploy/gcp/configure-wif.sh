#!/usr/bin/env bash
# Allow only this repository's production workflow to impersonate the deployer.
set -euo pipefail

[[ $# == 2 && $1 =~ ^[a-z][a-z0-9-]{4,28}[a-z0-9]$ ]]
project=$1
account=$2
pool=garageaid-github
deployer="garageaid-deploy@$project.iam.gserviceaccount.com"
cloud() { gcloud --quiet --project="$project" --account="$account" "$@"; }

if ! cloud iam workload-identity-pools describe "$pool" --location=global --format='value(name)' >/dev/null; then
    cloud iam workload-identity-pools create "$pool" --location=global --display-name="GarageAid GitHub"
fi

provider_args=(
    --location=global
    --workload-identity-pool="$pool"
    --issuer-uri=https://token.actions.githubusercontent.com
    --attribute-mapping="google.subject=assertion.sub,attribute.repository_id=assertion.repository_id"
    --attribute-condition="assertion.repository_id == '1484506275' && assertion.repository_owner_id == '354142279' && assertion.workflow_ref == 'bluegrain-llc/bob/.github/workflows/gcp-deploy.yml@refs/heads/prod' && assertion.ref == 'refs/heads/prod' && assertion.environment == 'production'"
)
if cloud iam workload-identity-pools providers describe deploy --location=global --workload-identity-pool="$pool" --format='value(name)' >/dev/null; then
    cloud iam workload-identity-pools providers update-oidc deploy "${provider_args[@]}"
else
    cloud iam workload-identity-pools providers create-oidc deploy "${provider_args[@]}"
fi
number=$(cloud projects describe "$project" --format='value(projectNumber)')
principal="principalSet://iam.googleapis.com/projects/$number/locations/global/workloadIdentityPools/$pool/attribute.repository_id/1484506275"
cloud iam service-accounts add-iam-policy-binding "$deployer" --role=roles/iam.workloadIdentityUser --member="$principal"
printf 'WIF provider projects/%s/locations/global/workloadIdentityPools/%s/providers/deploy\n' "$number" "$pool"
