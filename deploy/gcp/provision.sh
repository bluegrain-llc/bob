#!/usr/bin/env bash
# First-time provisioning for a dedicated GarageAid project with billing enabled.
set -euo pipefail
project=${1:?Usage: provision.sh PROJECT PERSONAL_GCLOUD_ACCOUNT}
account=${2:?Specify the authenticated Google Cloud account}
region=us-central1
zone=us-central1-a
runtime="garageaid-runtime@$project.iam.gserviceaccount.com"
deployer="garageaid-deploy@$project.iam.gserviceaccount.com"
bucket="$project-raw"
network=garageaid
internal_ip=10.20.0.8
subnet=garageaid-central
vm=garageaid
disk=garageaid-data
sql=garageaid-backoffice

[[ "$project" =~ ^[a-z][a-z0-9-]{4,28}[a-z0-9]$ ]]
cloud() { gcloud --quiet --project="$project" --account="$account" "$@"; }
billing=$(cloud billing projects describe "$project" --format='value(billingEnabled)')
[[ $billing == True || $billing == true ]] || {
    printf 'Billing must be enabled on %s before provisioning.\n' "$project" >&2
    exit 1
}

cloud services enable compute.googleapis.com sqladmin.googleapis.com iam.googleapis.com \
    iamcredentials.googleapis.com sts.googleapis.com secretmanager.googleapis.com storage.googleapis.com \
    iap.googleapis.com oslogin.googleapis.com
cloud iam service-accounts create garageaid-runtime
cloud iam service-accounts create garageaid-deploy
cloud projects add-iam-policy-binding "$project" --member="serviceAccount:$runtime" --role=roles/cloudsql.client
cloud iam service-accounts add-iam-policy-binding "$runtime" --member="serviceAccount:$deployer" \
    --role=roles/iam.serviceAccountUser
cloud compute networks create "$network" --subnet-mode=custom
cloud compute networks subnets create "$subnet" --network="$network" --region="$region" --range=10.20.0.0/24
cloud compute firewall-rules create garageaid-web --network="$network" --allow=tcp:80,tcp:443 \
    --source-ranges=0.0.0.0/0 --target-tags=garageaid-web
cloud compute firewall-rules create garageaid-iap-ssh --network="$network" --allow=tcp:22 \
    --source-ranges=35.235.240.0/20 --target-tags=garageaid-web
cloud compute addresses create garageaid-web --region="$region" --network-tier=STANDARD
ip=$(cloud compute addresses describe garageaid-web --region="$region" --format='value(address)')

cloud compute disks create "$disk" --zone="$zone" --type=pd-balanced --size=20GB
cloud compute instances create "$vm" --zone="$zone" --machine-type=e2-small \
    --subnet="$subnet" --private-network-ip="$internal_ip" --tags=garageaid-web --network-tier=STANDARD --address="$ip" \
    --image-family=ubuntu-2404-lts-amd64 --image-project=ubuntu-os-cloud \
    --boot-disk-size=20GB --boot-disk-type=pd-balanced \
    --disk="name=$disk,device-name=$disk,mode=rw,auto-delete=no" \
    --service-account="$runtime" --scopes=cloud-platform --shielded-secure-boot \
    --metadata=enable-oslogin=TRUE,serial-port-enable=FALSE,block-project-ssh-keys=TRUE \
    --deletion-protection

cloud storage buckets create "gs://$bucket" --location="$region" --uniform-bucket-level-access --public-access-prevention
for role in roles/storage.objectCreator roles/storage.objectViewer; do
    cloud storage buckets add-iam-policy-binding "gs://$bucket" --member="serviceAccount:$runtime" --role="$role"
done
for name in garageaid-main-env garageaid-backoffice-env; do
    cloud secrets create "$name" --replication-policy=user-managed --locations="$region"
    cloud secrets add-iam-policy-binding "$name" --member="serviceAccount:$runtime" --role=roles/secretmanager.secretAccessor
done

cloud sql instances create "$sql" --database-version=POSTGRES_16 --edition=ENTERPRISE \
    --region="$region" --tier=db-f1-micro --storage-size=10 --storage-auto-increase \
    --backup-start-time=05:00 --ssl-mode=ENCRYPTED_ONLY --deletion-protection --assign-ip
cloud sql databases create garageaid_backoffice --instance="$sql"

# OS Login requires project visibility for gcloud and OS privileges on this VM.
cloud projects add-iam-policy-binding "$project" --member="serviceAccount:$deployer" --role=roles/compute.viewer
cloud compute instances add-iam-policy-binding "$vm" --zone="$zone" --member="serviceAccount:$deployer" \
    --role=roles/compute.osAdminLogin
cloud projects add-iam-policy-binding "$project" --member="serviceAccount:$deployer" \
    --role=roles/iap.tunnelResourceAccessor \
    --condition="expression=destination.port == 22 && destination.ip == '$internal_ip',title=GarageAid SSH only"

cloud iam workload-identity-pools create garageaid-github --location=global --display-name="GarageAid GitHub"
cloud iam workload-identity-pools providers create-oidc deploy --location=global \
    --workload-identity-pool=garageaid-github --issuer-uri=https://token.actions.githubusercontent.com \
    --attribute-mapping="google.subject=assertion.sub,attribute.repository_id=assertion.repository_id" \
    --attribute-condition="assertion.repository_id == '1484506275' && assertion.repository_owner_id == '354142279' && assertion.workflow_ref == 'bluegrain-llc/bob/.github/workflows/gcp-deploy.yml@refs/heads/main' && assertion.environment == 'production'"
number=$(cloud projects describe "$project" --format='value(projectNumber)')
principal="principalSet://iam.googleapis.com/projects/$number/locations/global/workloadIdentityPools/garageaid-github/attribute.repository_id/1484506275"
cloud iam service-accounts add-iam-policy-binding "$deployer" --role=roles/iam.workloadIdentityUser --member="$principal"
printf 'VM address %s\nRaw bucket %s\nSQL connection %s:%s:%s\n' "$ip" "$bucket" "$project" "$region" "$sql"
printf 'WIF provider projects/%s/locations/global/workloadIdentityPools/garageaid-github/providers/deploy\n' "$number"
