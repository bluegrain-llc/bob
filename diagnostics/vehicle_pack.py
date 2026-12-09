"""Build a redistributable Montero/Traverse catalog from pinned public evidence.

External catalog inputs are limited to vehicle-pack-lock.json. The checked
repository Montero and Traverse evidence selections is also retained. Owner captures,
credentials, other OEM databases and unrelated local research are never inputs.
"""
import argparse
from contextlib import closing
import hashlib
import json
from pathlib import Path, PurePosixPath
import shutil
import sqlite3
import tempfile

from . import applicability, catalog, coverage_cards, fixtures, plans, readiness, references, montero_recipes, traverse_recipes

LOCK_PATH = catalog.PACKAGE / 'vehicle-pack-lock.json'
MANIFEST = 'vehicle-pack-manifest.json'
MAX_MANIFEST_FILES = 20000


def digest(data):
    return hashlib.sha256(data).hexdigest()


def checked_bytes(root, name, expected):
    parts = PurePosixPath(name).parts
    if not parts or PurePosixPath(name).is_absolute() or any(p in ('.', '..') for p in parts):
        raise ValueError('Invalid pack member path')
    path = root.joinpath(*parts)
    if any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError('Pack evidence must not contain symlinks')
    size = expected['bytes']
    if type(size) is not int or not 0 <= size <= 64 * 1024 * 1024:
        raise ValueError('Invalid pack member size')
    with path.open('rb') as stream:
        data = stream.read(size + 1)
    if len(data) != size or digest(data) != expected['sha256']:
        raise ValueError('Pack member integrity failure: ' + name)
    return data


def verify(root):
    manifest = json.loads((root / MANIFEST).read_bytes())
    if manifest.get('schema_version') != 1 or not 1 <= len(manifest['files']) <= MAX_MANIFEST_FILES:
        raise ValueError('Unsupported pack manifest')
    for name, expected in manifest['files'].items():
        checked_bytes(root, name, expected)
    return {'status': 'verified', 'files': len(manifest['files']), 'pack': manifest['pack']}


def compile_catalog(root):
    catalog.build(root)
    fixtures.audit(root)
    plans.build(root)
    references.index(root)
    applicability.build(root)
    readiness.build(root)
    coverage_cards.build(root)
    from . import knowledge_pack
    knowledge_pack.build(root, root / 'knowledge',
                         root / 'knowledge-components.json' if (root / 'knowledge-components.json').exists() else None)


def build(source, output):
    if output.exists() or output.is_symlink():
        raise ValueError('Pack output already exists; use a new directory')
    lock_bytes = LOCK_PATH.read_bytes()
    lock = json.loads(lock_bytes)
    if lock['schema_version'] != 1 or not 1 <= len(lock['files']) <= 2000:
        raise ValueError('Unsupported source lock')
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.vehicle-pack-', dir=output.parent) as temporary:
        root = Path(temporary) / 'catalog'
        root.mkdir()
        for name, expected in lock['files'].items():
            data = checked_bytes(source, name, expected)
            target = root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        catalog.save(root / 'vehicle-pack-lock.json', lock_bytes)
        compile_catalog(root)
        with closing(sqlite3.connect(root / 'coverage-cards.sqlite3')) as db:
            vehicles = {}
            for dataset, years in lock['vehicles'].items():
                cards = [coverage_cards.query(root, dataset, year) for year in years]
                if any(c is None for c in cards):
                    raise ValueError('Missing required priority vehicle year card')
                vehicles[dataset] = {
                    'years': years,
                    'cards': len(cards),
                    'configuration_rows': sum(c['configuration_count'] for c in cards),
                    'installed_engine_ECU_binding': 'not_established',
                    'enhanced_source_year_candidates': sum(c['source_replayed_OEM_data']['enhanced_source_year_candidate_count'] for c in cards),
                }
            total_cards = db.execute('SELECT COUNT(*) FROM cards').fetchone()[0]
        summary = {'id': lock['id'], 'vehicles': vehicles, 'total_cards': total_cards,
                   'definition_records': json.loads((root / 'coverage.json').read_bytes())['definition_records'],
                   'source_lock_sha256': digest(lock_bytes),
                   'limits': 'Source-year candidates and EPA configurations are not installed ECU compatibility. Montero adds historical PCM/ROM facts and separately labeled source-only MUT formulas; exact Montero enhanced read definitions and installed bindings remain unresolved. Other OEM databases, owner records and vehicle I/O are absent.'}
        catalog.save(root / 'vehicle-pack-summary.json', summary)
        notices = [catalog.PACKAGE / 'NOTICE-Standard-Core.txt', catalog.PACKAGE / 'NOTICE-OBDb-Year-Filters.txt', catalog.PACKAGE / 'NOTICE-Montero.txt', catalog.PACKAGE / 'NOTICE-Traverse.txt']
        montero_manifest, montero_payloads = montero_recipes.inputs()
        evidence_root = root / 'montero-evidence'
        evidence_root.mkdir()
        catalog.save(evidence_root / 'manifest.json', montero_manifest)
        for name, data in montero_payloads.items():
            target = evidence_root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        traverse_manifest, traverse_payloads, _ = traverse_recipes.inputs()
        traverse_root = root / 'traverse-evidence'
        traverse_root.mkdir()
        catalog.save(traverse_root / 'manifest.json', traverse_manifest)
        for name, data in traverse_payloads.items():
            target = traverse_root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        for notice in notices:
            shutil.copyfile(notice, root / notice.name)
        (root / 'README.txt').write_text(
            'GarageAid Montero / Chevrolet Traverse diagnostic source pack\n\n'
            'Set GARAGEAID_DIAGNOSTICS_ROOT to this directory before starting garageaid-backend.\n'
            'AI/helper diagnostics.query supports coverage_card, metrics, plans, references, context and readiness.\n'
            'Use dataset Mitsubishi-Montero with years 2000..2006, or Chevrolet-Traverse with years 2009..2026.\n'
            'Montero enhanced read bindings are missing; standard quantities require actual ECU support.\n'
            'Historical PCM/ROM facts and source-only MUT formulas are available through references.\n'
            'For references use empty dataset/year and query montero_checkpoint_preparation or libmut:rpm.\n'
            'Traverse manufacturer matrix facts and held/source-only read recipes are available through references.\n'
            'For references use empty dataset/year and query traverse_checkpoint_preparation or traverse-source:TRAVERSE_ATF_T.\n'
            'Traverse source examples do not prove all engines, controllers or intervening years.\n'
            'No vehicle connection, coding, clearing or programming occurs.\n\n'
            'OBDb/SAEJ1979 and OBDb/Chevrolet-Traverse: CC-BY-SA-4.0.\n'
            'Original definitions, fixture evidence, provenance, LICENSE and source notices are retained.\n'
            'OBDb requests contact at support@clutch.engineering before product launch.\n'
            'python-OBD reference source: GPL-2.0-or-later; retained as unexecuted evidence with LICENSE.\n'
            'Scapy identity reference source: GPL-2.0-only; retained as unexecuted evidence with LICENSE.\n'
            'libmut reference source: GPL-2.0-or-later; originals, license and generated local oracle retained.\n'
            'Mitsubishi historical controller facts retain primary-document attribution, revision and digest.\n'
            'DOE/EPA configurations: public downloadable reference data; source and snapshot hashes retained.\n\n'
            'Verify: python3 -m diagnostics.vehicle_pack verify --root PATH\n'
            'Rebuild offline from a matching GarageAid source checkout (requires PyYAML):\n'
            'python3 -m diagnostics.vehicle_pack build --source PATH --output NEW_PATH\n'
        )
        files = {p.relative_to(root).as_posix(): {'bytes': p.stat().st_size, 'sha256': digest(p.read_bytes())}
                 for p in sorted(root.rglob('*')) if p.is_file()}
        catalog.save(root / MANIFEST, {'schema_version': 1, 'pack': lock['id'], 'files': files})
        verify(root)
        root.rename(output)
    return summary


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='operation', required=True)
    create = sub.add_parser('build')
    create.add_argument('--source', type=Path, required=True)
    create.add_argument('--output', type=Path, required=True)
    check = sub.add_parser('verify')
    check.add_argument('--root', type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(build(args.source, args.output) if args.operation == 'build' else verify(args.root), indent=2))


if __name__ == '__main__':
    main()
