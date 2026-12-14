#!/usr/bin/env bash
# Provision private APK/AAB delivery without granting Android CI access to the VM.
set -euo pipefail
[[ $# == 2 && $1 =~ ^[a-z][a-z0-9-]{4,28}[a-z0-9]$ ]]
project=$1
account=$2
bucket="$project-internal-android"
pool=garageaid-android
publisher="garageaid-android@$project.iam.gserviceaccount.com"
cloud() { gcloud --quiet --project="$project" --account="$account" "$@"; }

if ! cloud storage buckets describe "gs://$bucket" --format='value(name)' >/dev/null 2>&1; then
    cloud storage buckets create "gs://$bucket" --location=us-central1 \
        --uniform-bucket-level-access --public-access-prevention
fi
cloud storage buckets update "gs://$bucket" --uniform-bucket-level-access --public-access-prevention
if ! cloud iam service-accounts describe "$publisher" --format='value(email)' >/dev/null 2>&1; then
    cloud iam service-accounts create garageaid-android --display-name='GarageAid internal Android publisher'
fi
cloud storage buckets add-iam-policy-binding "gs://$bucket" --member="serviceAccount:$publisher" \
    --role=roles/storage.objectCreator --format=none

if ! cloud iam workload-identity-pools describe "$pool" --location=global --format='value(name)' >/dev/null 2>&1; then
    cloud iam workload-identity-pools create "$pool" --location=global --display-name='GarageAid internal Android'
fi
repo=bluegrain-llc/bob
branch=refs/heads/prod
workflow="$repo/.github/workflows/internal-android.yml@$branch"
caller="$repo/.github/workflows/gcp-deploy.yml@$branch"
provider_args=(
    --location=global
    --workload-identity-pool="$pool"
    --issuer-uri=https://token.actions.githubusercontent.com
    --attribute-mapping='google.subject=assertion.sub,attribute.repository_id=assertion.repository_id'
    --attribute-condition="assertion.repository_id == '1484506275' && assertion.repository_owner_id == '354142279' && assertion.ref == '$branch' && assertion.environment == 'release' && (assertion.workflow_ref == '$workflow' || (assertion.workflow_ref == '$caller' && assertion.job_workflow_ref == '$workflow'))"
)
if cloud iam workload-identity-pools providers describe publish --location=global --workload-identity-pool="$pool" --format='value(name)' >/dev/null 2>&1; then
    cloud iam workload-identity-pools providers update-oidc publish "${provider_args[@]}"
else
    cloud iam workload-identity-pools providers create-oidc publish "${provider_args[@]}"
fi
number=$(cloud projects describe "$project" --format='value(projectNumber)')
principal="principalSet://iam.googleapis.com/projects/$number/locations/global/workloadIdentityPools/$pool/attribute.repository_id/1484506275"
cloud iam service-accounts add-iam-policy-binding "$publisher" --role=roles/iam.workloadIdentityUser --member="$principal" --format=none

provider="projects/$number/locations/global/workloadIdentityPools/$pool/providers/publish"
gh variable set GARAGEAID_INTERNAL_ANDROID_BUCKET --repo "$repo" --env release --body "$bucket"
gh variable set GARAGEAID_INTERNAL_ANDROID_SERVICE_ACCOUNT --repo "$repo" --env release --body "$publisher"
gh variable set GARAGEAID_INTERNAL_ANDROID_WIF_PROVIDER --repo "$repo" --env release --body "$provider"
