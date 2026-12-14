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
if [[ -n ${GARAGEAID_LIVE_VOICE_ENV:-} ]]; then
    printf '%s\n' "$GARAGEAID_LIVE_VOICE_ENV" > "$stage/live-voice.env"
else
    # First rollout can reuse the current Gemini key. Pass no other API settings
    # or credentials to the voice worker.
    awk '/^[[:space:]]*(GEMINI_API_KEY|GOOGLE_API_KEY|GARAGEAID_GEMINI_LIVE_MODEL|GARAGEAID_GEMINI_LIVE_VOICE)=/' \
        "$stage/main.env" > "$stage/live-voice.env"
fi
if ! grep -Eq '^[[:space:]]*(GEMINI_API_KEY|GOOGLE_API_KEY)=.+$' "$stage/live-voice.env"; then
    echo '::error::Set a Gemini key in GARAGEAID_LIVE_VOICE_ENV or GARAGEAID_MAIN_ENV.' >&2
    exit 1
fi
{
    printf '%s\n' "$GARAGEAID_BACKOFFICE_ENV"
    printf 'BACKOFFICE_GOOGLE_CLIENT_ID=%s\n' "$GARAGEAID_GOOGLE_CLIENT_ID"
    printf 'BACKOFFICE_GOOGLE_CLIENT_SECRET=%s\n' "$GARAGEAID_GOOGLE_CLIENT_SECRET"
} > "$stage/backoffice.env"
unset GARAGEAID_MAIN_ENV GARAGEAID_BACKOFFICE_ENV GARAGEAID_LIVE_VOICE_ENV GARAGEAID_GOOGLE_CLIENT_ID GARAGEAID_GOOGLE_CLIENT_SECRET
support=(install-release-support.sh install-release.sh verify-release.py
    garageaid-main.service garageaid-live-voice.service ops-agent-live-voice.yaml)
for file in "${support[@]}"; do
    cp -- "deploy/gcp/$file" "$stage/$file"
done
cp -- "$1" "$stage/garageaid.tar.gz"
ssh "mkdir -m 0700 -- '$remote'"
remote_created=true
upload=(garageaid.tar.gz main.env backoffice.env live-voice.env "${support[@]}")
gcloud compute scp "${args[@]}" "${upload[@]/#/$stage/}" "$INSTANCE:$remote/" </dev/null
ssh "sudo bash '$remote/install-release-support.sh'"
ssh "sudo /usr/local/sbin/garageaid-install-release '$remote' '$release'"
