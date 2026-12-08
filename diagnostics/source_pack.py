"""Prepare a pinned public test pack offline; activate immutable versions safely."""
import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import platform
import sqlite3
import subprocess
import tempfile

from . import catalog, standard_core, vehicle_pack

LOCK = catalog.PACKAGE / 'source-pack-lock.json'
INPUTS = catalog.PACKAGE / 'public-standard-v1'
MANIFEST = 'source-pack-manifest.json'
INDEXES = ('catalog.sqlite3', 'references.sqlite3', 'read-plans.sqlite3',
           'vehicle-context.sqlite3', 'readiness.sqlite3', 'coverage-cards.sqlite3',
           'fixture-evidence.sqlite3')


def encoded(value):
    return (json.dumps(value, sort_keys=True, indent=2, ensure_ascii=False) + '\n').encode()


def fingerprint(data):
    return hashlib.sha256(data).hexdigest()


def pins(data):
    return {'sha256': fingerprint(data), 'bytes': len(data)}


def recipe():
    """Pin tracked diagnostic recipes and their native/Android evidence inputs."""
    result = subprocess.run(['git', 'ls-files', '-z', '--', 'diagnostics', 'backend/src',
                             'backend/Cargo.toml', 'android/app/src/main/java'],
                            cwd=catalog.PACKAGE.parent, check=True, capture_output=True)
    files = {}
    for name in sorted(result.stdout.decode().split('\0')):
        if not name or name.startswith('diagnostics/public-standard-v1/'):
            continue
        path = catalog.PACKAGE.parent / name
        files[name] = pins(vehicle_pack.checked_bytes(path.parent, path.name, pins(path.read_bytes())))
    return files


def optional_state(root):
    """Report exact missing reviewed prerequisites, never infer availability by count."""
    result = {}
    for name in ('emission-fault', 'standard-identity', 'readiness', 'honda-suite',
                 'toyota-catalog', 'toyota-legacy-read', 'toyota-vehicle'):
        review = json.loads((catalog.PACKAGE / (name + '-reviews.json')).read_bytes())
        expected = dict(review.get('source_sha256', {}))
        for key in ('hashes', 'additional_hashes'):
            expected.update({review['folder'] + '/' + path: digest
                             for path, digest in review.get(key, {}).items()})
        missing, corrupt = [], []
        for path, digest in sorted(expected.items()):
            candidate = root / path
            if not candidate.is_file():
                missing.append(path)
            elif candidate.is_symlink() or any(p.is_symlink() for p in candidate.parents):
                corrupt.append(path)
            elif candidate.stat().st_size > 64 * 1024 * 1024 or fingerprint(candidate.read_bytes()) != digest:
                corrupt.append(path)
        result[name] = {'state': 'unavailable' if missing or corrupt else 'verified_prerequisites',
                        'review': name + '-reviews.json', 'expected_sha256': expected,
                        'missing': missing, 'corrupt': corrupt,
                        'limits': 'Prerequisites only; not installed vehicle compatibility or physical validation.'}
    # All other registered research sources remain optional and are not silently fetched.
    result['other-research-sources'] = {
        'state': 'unavailable',
        'source_ids': [s['id'] for s in json.loads((catalog.PACKAGE / 'sources.json').read_bytes())['sources']
                       if s['url'] not in ('https://github.com/brendan-w/python-OBD', 'https://github.com/secdev/scapy')],
        'reason': 'Not included in the public standard test pack; use each reviewed source preparation procedure.'}
    return result


def changes(old, new):
    result = {}
    for key in ('sources', 'files', 'recipe', 'optional_packs'):
        before, after = old.get(key), new[key]
        if before != after:
            result[key] = {'before': before, 'after': after}
    return result


def verify(root):
    """Verify all members and the content-addressed version, including no extra files."""
    if root.is_symlink():
        raise ValueError('Resolve active via status; verify an immutable version directory')
    manifest_path = root / MANIFEST
    if manifest_path.is_symlink() or manifest_path.stat().st_size > 8 * 1024 * 1024:
        raise ValueError('Invalid source-pack manifest')
    manifest = json.loads(manifest_path.read_bytes())
    if manifest.get('schema_version') != 1:
        raise ValueError('Unsupported source-pack manifest')
    identity = {k: manifest[k] for k in ('lock', 'recipe', 'build_environment')}
    version = fingerprint(encoded(identity))
    if root.name != version or manifest['version'] != version:
        raise ValueError('Pack identity mismatch')
    expected_names = set(manifest['files']) | {MANIFEST}
    actual_names = {p.relative_to(root).as_posix() for p in root.rglob('*') if p.is_file() or p.is_symlink()}
    if expected_names != actual_names:
        raise ValueError('Pack contains missing or unlisted members')
    for name, expected in manifest['files'].items():
        vehicle_pack.checked_bytes(root, name, expected)
    for name in INDEXES:
        if name not in manifest['files']:
            raise ValueError('Missing required compiled index: ' + name)
    if manifest['sources'] != manifest['lock']['sources']:
        raise ValueError('Source/reuse policy disagrees with pinned lock')
    if manifest['optional_packs'] != json.loads((root / 'optional-packs.json').read_bytes()):
        raise ValueError('Optional state disagrees with verified member')
    # Input integrity is anchored in the retained lock, not just the member list.
    for name, expected in manifest['lock']['files'].items():
        if manifest['files'].get(name) != expected:
            raise ValueError('Source member disagrees with pinned lock')
    return {'status': 'verified', 'version': version, 'files': len(manifest['files']),
            'optional_packs': manifest['optional_packs']}


def status(store):
    active = store / 'active'
    attempt = json.loads((store / 'last-attempt.json').read_bytes()) if (store / 'last-attempt.json').is_file() else None
    if not active.is_symlink():
        return {'status': 'unavailable', 'reason': 'No successfully prepared active pack',
                'versions': [], 'last_attempt': attempt}
    target = os.readlink(active)
    # Never follow an arbitrary store symlink outside its version directory.
    if not target.startswith('versions/') or len(Path(target).parts) != 2:
        raise ValueError('Invalid active pack pointer')
    root = store / target
    result = verify(root)
    result['root'] = str(root.absolute())
    result['versions'] = sorted(p.name for p in (store / 'versions').iterdir() if p.is_dir())
    result['last_attempt'] = attempt
    return result


@contextmanager
def store_lock(store):
    store.mkdir(parents=True, exist_ok=True)
    if store.is_symlink() or (store / '.prepare.lock').is_symlink():
        raise ValueError('Source-pack store must not be a symlink')
    with (store / '.prepare.lock').open('a') as stream:
        fcntl.flock(stream, fcntl.LOCK_EX)
        yield


def prepare(store):
    """Reuse an intact version or stage all indexes before atomic activation."""
    with store_lock(store):
        before, version = None, None
        try:
            lock = json.loads(LOCK.read_bytes())
            if (lock.get('schema_version') != 1 or lock.get('distribution') != 'redistributable'
                    or not 1 <= len(lock['files']) <= 2000):
                raise ValueError('Expected a reviewed redistributable source lock')
            identity = {'lock': lock, 'recipe': recipe(),
                        'build_environment': {'python': platform.python_version(),
                                              'implementation': platform.python_implementation(),
                                              'sqlite': sqlite3.sqlite_version}}
            version = fingerprint(encoded(identity))
            versions = store / 'versions'
            versions.mkdir(exist_ok=True)
            output = versions / version
            if (store / 'active').is_symlink():
                old_status = status(store)
                before = json.loads((Path(old_status['root']) / MANIFEST).read_bytes())
            reused = output.exists()
            if reused:
                verify(output)
            else:
                with tempfile.TemporaryDirectory(prefix='.prepare-', dir=store) as temporary:
                    root = Path(temporary) / version
                    root.mkdir()
                    for name, expected in lock['files'].items():
                        data = vehicle_pack.checked_bytes(INPUTS, name, expected)
                        target = root / name
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_bytes(data)
                    # Existing builders consume only the clean stage plus reviewed tracked evidence.
                    vehicle_pack.compile_catalog(root)
                    standard_core.audit(root)
                    for notice in ('NOTICE-Standard-Core.txt', 'NOTICE-Public-Standard-Errata.txt'):
                        (root / notice).write_bytes((catalog.PACKAGE / notice).read_bytes())
                    optional = optional_state(root)
                    (root / 'optional-packs.json').write_bytes(encoded(optional))
                    manifest = {'schema_version': 1, 'version': version, **identity,
                                'sources': lock['sources'], 'optional_packs': optional,
                                'files': {p.relative_to(root).as_posix(): pins(p.read_bytes())
                                          for p in sorted(root.rglob('*')) if p.is_file()}}
                    (root / MANIFEST).write_bytes(encoded(manifest))
                    verify(root)
                    root.rename(output)
            current = json.loads((output / MANIFEST).read_bytes())
            receipt = {'status': 'prepared', 'version': version, 'reused': reused,
                       'previous_version': before['version'] if before else None,
                       'changes': changes(before or {}, current),
                       'optional_packs': current['optional_packs']}
            # Publish the successful attempt before activation; failed attempts never switch readers.
            catalog.save(store / 'last-attempt.json', receipt)
            pointer = store / '.active-next'
            if pointer.exists() or pointer.is_symlink():
                pointer.unlink()
            pointer.symlink_to('versions/' + version)
            os.replace(pointer, store / 'active')
            return receipt
        except (OSError, ValueError, KeyError, RuntimeError, sqlite3.Error) as error:
            catalog.save(store / 'last-attempt.json', {'status': 'unavailable', 'requested_version': version,
                         'active_version': before['version'] if before else None,
                         'active_preserved': (store / 'active').is_symlink(), 'error': str(error)})
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('prepare', 'status', 'verify'))
    parser.add_argument('--store', type=Path, default=catalog.PACKAGE.parent / 'artifacts/diagnostic-packs')
    parser.add_argument('--root', type=Path, help='Immutable version directory for verify')
    args = parser.parse_args()
    if args.operation == 'verify' and args.root is None:
        parser.error('verify requires --root')
    try:
        result = prepare(args.store) if args.operation == 'prepare' else status(args.store) if args.operation == 'status' else verify(args.root)
    except (OSError, ValueError, KeyError, RuntimeError, sqlite3.Error) as error:
        print(json.dumps({'status': 'unavailable', 'error': str(error)}, indent=2))
        raise SystemExit(1) from error
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
