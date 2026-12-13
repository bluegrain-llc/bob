#!/usr/bin/env python3
"""Validate version refs and publish complete, checksum-verified GitHub releases."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time


VERSION = r'(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?'


def metadata(root, ref, dry_run=False):
    config = (root / 'android/app/build.gradle.kts').read_text()
    version = re.search(r'versionName\s*=\s*"([^"]+)"', config).group(1)
    if not re.fullmatch(VERSION, version):
        raise ValueError('App version must be a release version')
    tag = 'v' + version
    if ref != 'refs/tags/' + tag and not (dry_run and ref == 'refs/heads/main'):
        raise ValueError('Release requires a tag matching versionName; only dry runs accept main')
    return {'version': version, 'tag': tag, 'publish': str(not dry_run).lower()}


def run(*args):
    return subprocess.run(args, check=True, capture_output=True, text=True).stdout


def wait_for_checks(repo, run_id, attempt, wait_seconds=1500):
    # Poll this run's declarative gate without moving unsigned APKs or credentials
    # out of the Android build job.
    endpoint = f'repos/{repo}/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100'
    deadline = time.monotonic() + wait_seconds
    while time.monotonic() < deadline:
        pages = json.loads(run('gh', 'api', '--paginate', '--slurp', endpoint))
        gates = [job for page in pages for job in page['jobs']
                 if job['name'] == 'Release checks passed']
        if len(gates) > 1:
            raise ValueError('Multiple release check gates in this workflow attempt')
        if gates and gates[0]['status'] == 'completed':
            if gates[0]['conclusion'] != 'success':
                raise ValueError('Release checks did not pass: ' + gates[0]['conclusion'])
            return
        time.sleep(max(0, min(15, deadline - time.monotonic())))
    raise TimeoutError('Timed out waiting for required release checks')


def checked_assets(directory, version):
    names = {f'garageaid-{version}.apk', f'garageaid-{version}.aab',
             f'garageaid-obd-montero-traverse-{version}-linux-x86_64.tar.gz'}
    manifest = directory / 'SHA256SUMS'
    hashes = {}
    for line in manifest.read_text().splitlines():
        digest, name = line.split()
        name = name.removeprefix('./')
        if name not in names or name in hashes or not re.fullmatch(r'[0-9a-f]{64}', digest):
            raise ValueError('Unexpected or duplicate checksum entry')
        path = directory / name
        if path.is_symlink():
            raise ValueError('Release assets must not be symlinks')
        with path.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                raise ValueError('Release asset checksum mismatch: ' + name)
        hashes[name] = 'sha256:' + digest
    if set(hashes) != names or {p.name for p in directory.iterdir()} != names | {'SHA256SUMS'}:
        raise ValueError('Release must contain exactly the APK, AAB, backend pack and checksums')
    hashes['SHA256SUMS'] = 'sha256:' + hashlib.sha256(manifest.read_bytes()).hexdigest()
    return hashes


def find_release(repo, tag):
    pages = json.loads(run('gh', 'api', '--paginate', '--slurp',
                           f'repos/{repo}/releases?per_page=100'))
    releases = [release for page in pages for release in page if release['tag_name'] == tag]
    if len(releases) > 1:
        raise ValueError('Multiple releases have the requested tag')
    return releases[0] if releases else None


def publish(root, tag, commit):
    version = metadata(root, 'refs/tags/' + tag)['version']
    if not re.fullmatch(r'[0-9a-f]{40}', commit):
        raise ValueError('Release commit must be a full SHA')
    directory = root / 'artifacts/releases'
    hashes = checked_assets(directory, version)
    # Listing distinguishes a missing release from authentication/network failures.
    repo = json.loads(run('gh', 'repo', 'view', '--json', 'nameWithOwner'))['nameWithOwner']
    if run('gh', 'api', f'repos/{repo}/commits/{tag}', '--jq', '.sha').strip() != commit:
        raise ValueError('Release tag moved away from the verified commit')
    release = find_release(repo, tag)
    if release:
        if not release['draft']:
            raise ValueError('Refusing to modify an already published release')
        if release['target_commitish'] != commit:
            raise ValueError('Existing draft targets a different commit')
    else:
        run('gh', 'release', 'create', tag, '--repo', repo, '--verify-tag', '--target', commit,
            '--draft', '--title', f'GarageAid {version}', '--generate-notes',
            '--notes', 'Signed release APK and AAB with preconfigured server access. '
            'The APK is not debuggable. Fresh installs connect without entering a server address or token. '
            'The Linux archive includes the rebuilt backend and verified Montero/Traverse catalog. '
            'Verify downloads using SHA256SUMS. No backend service is deployed. '
            'Play upload still requires matching Play Console signing configuration.')
        release = find_release(repo, tag)
        if not release or not release['draft'] or release['target_commitish'] != commit:
            raise ValueError('Created draft does not match the verified commit')
    run('gh', 'release', 'upload', tag, '--repo', repo, '--clobber',
        *(str(directory / name) for name in sorted(hashes)))
    # The tag endpoint can omit drafts; use the ID returned by the authenticated list.
    uploaded = json.loads(run('gh', 'api', f"repos/{repo}/releases/{release['id']}"))
    if (not uploaded['draft'] or uploaded['target_commitish'] != commit
            or {asset['name']: asset.get('digest') for asset in uploaded['assets']} != hashes):
        raise ValueError('Uploaded release asset digests do not match; release remains a draft')
    if run('gh', 'api', f'repos/{repo}/commits/{tag}', '--jq', '.sha').strip() != commit:
        raise ValueError('Release tag moved during upload; release remains a draft')
    run('gh', 'release', 'edit', tag, '--repo', repo, '--draft=false',
        '--prerelease=' + str('-' in version).lower())
    print(uploaded['html_url'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    prepare = commands.add_parser('metadata')
    prepare.add_argument('--ref', required=True)
    prepare.add_argument('--dry-run', action='store_true')
    wait = commands.add_parser('wait-for-checks')
    wait.add_argument('--repo', required=True)
    wait.add_argument('--run', type=int, required=True)
    wait.add_argument('--attempt', type=int, required=True)
    release = commands.add_parser('publish')
    release.add_argument('--tag', required=True)
    release.add_argument('--commit', required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    if args.command == 'metadata':
        for key, value in metadata(root, args.ref, args.dry_run).items():
            print(f'{key}={value}')
    elif args.command == 'wait-for-checks':
        wait_for_checks(args.repo, args.run, args.attempt)
    else:
        publish(root, args.tag, args.commit)
