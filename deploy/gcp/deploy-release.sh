#!/usr/bin/env bash
# Runtime credentials come from environment-scoped GitHub secrets.
set +x
set -euo pipefail
umask 077

[[ $# == 1 && -s $1 && $PROJECT =~ ^[a-z0-9-]+$ && $ZONE =~ ^[a-z0-9-]+$ && $INSTANCE =~ ^[a-z0-9-]+$ ]]
release="$GITHUB_SHA-$GITHUB_RUN_NUMBER-$GITHUB_RUN_ATTEMPT"
[[ $release =~ ^[a-f0-9]{40}-[0-9]+-[0-9]+$ ]]
[[ -n $GARAGEAID_MAIN_ENV && -n $GARAGEAID_BACKOFFICE_ENV ]]
if [[ ! ${GARAGEAID_GOOGLE_CLIENT_ID:-} =~ ^[A-Za-z0-9._-]+\.apps\.googleusercontent\.com$ ||
    ! ${GARAGEAID_GOOGLE_CLIENT_SECRET:-} =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo '::error::Invalid production Google OAuth credentials.' >&2
    exit 1
fi

stage=$(mktemp -d)
remote="${stage##*.}"
[[ $remote =~ ^[A-Za-z0-9]+$ ]]
remote=".garageaid-$release.$remote"
args=(--project="$PROJECT" --zone="$ZONE" --quiet --tunnel-through-iap --ssh-key-expire-after=15m)
ssh() { gcloud compute ssh "${args[@]}" "$INSTANCE" --command="$1" </dev/null; }
remote_created=false

cleanup() {
    rm -rf -- "$stage"
    if "$remote_created"; then
        ssh "rm -rf -- '$remote'" || echo "::warning::Could not remove the deployment staging directory on the VM."
    fi
}
trap cleanup EXIT

printf '%s\n' "$GARAGEAID_MAIN_ENV" > "$stage/main.env"
{
    printf '%s\n' "$GARAGEAID_BACKOFFICE_ENV"
    printf 'BACKOFFICE_GOOGLE_CLIENT_ID=%s\n' "$GARAGEAID_GOOGLE_CLIENT_ID"
    printf 'BACKOFFICE_GOOGLE_CLIENT_SECRET=%s\n' "$GARAGEAID_GOOGLE_CLIENT_SECRET"
} > "$stage/backoffice.env"
unset GARAGEAID_MAIN_ENV GARAGEAID_BACKOFFICE_ENV GARAGEAID_GOOGLE_CLIENT_ID GARAGEAID_GOOGLE_CLIENT_SECRET
cp -- "$1" "$stage/garageaid.tar.gz"
ssh "mkdir -m 0700 -- '$remote'"
remote_created=true
gcloud compute scp "${args[@]}" "$stage/"{garageaid.tar.gz,main.env,backoffice.env} "$INSTANCE:$remote/" </dev/null
ssh "sudo /usr/local/sbin/garageaid-install-release '$remote' '$release'"
