"""Publish deduplicated car knowledge from a prepared, attributed catalog.

No source fetching or vehicle I/O. Objects are immutable; catalog publication is
the final atomic operation. Re-run build (or the supplied timer) after preparing
new source data. Explicit engine/transmission bindings are optional data inputs.
"""
import argparse
from collections import defaultdict
from contextlib import closing
import fcntl
import hashlib
import json
from pathlib import Path
import re
import sqlite3

from . import catalog, standard_core

OBJECT_LIMIT = 8 * 1024 * 1024
CATALOG_LIMIT = 2 * 1024 * 1024
KINDS = {'engine', 'transmission', 'ecu', 'manufacturer'}


def encoded(value):
    return (json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False,
                       allow_nan=False) + '\n').encode()


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_rows(root, filename, statement):
    path = root / filename
    if not path.is_file():
        raise ValueError('Missing prepared knowledge index: ' + filename)
    with closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True)) as db:
        return list(db.execute(statement))


def strings(value):
    if isinstance(value, str):
        yield value
    elif isinstance(value, dict):
        for item in value.values():
            yield from strings(item)
    elif isinstance(value, list):
        for item in value:
            yield from strings(item)


def build(root, output, bindings=None):
    output.mkdir(parents=True, exist_ok=True)
    with (output / '.publish.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        return _build(root, output, bindings)


def _build(root, output, bindings):
    inputs = [root / name for name in ('catalog.sqlite3', 'references.sqlite3', 'read-plans.sqlite3',
              'coverage-cards.sqlite3', 'vehicle-context.sqlite3', 'readiness.sqlite3')]
    inputs += list((root / 'sources').glob('*/*'))
    attribution_files = sorted((root / 'references').glob('*/LICENSE')) + sorted(catalog.PACKAGE.glob('NOTICE-*.txt'))
    inputs += attribution_files
    inputs += [standard_core.REVIEW_PATH] + ([bindings] if bindings else [])
    def fingerprint(path):
        if not path.is_file() or any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Invalid knowledge source: ' + str(path))
        digest = hashlib.sha256()
        with path.open('rb') as stream:
            for chunk in iter(lambda: stream.read(65536), b''):
                digest.update(chunk)
        return digest.hexdigest()
    before = {path: fingerprint(path) for path in inputs if not path.is_dir()}
    if any(Path(str(path) + '-wal').exists() for path in inputs if path.suffix == '.sqlite3'):
        raise ValueError('Publish a complete offline catalog snapshot, not live WAL indexes')
    objects = output / 'objects'
    objects.mkdir(exist_ok=True)

    def put(value):
        data = encoded(value)
        if len(data) > OBJECT_LIMIT:
            raise ValueError('Knowledge object exceeds limit: ' + value.get('id', 'manifest'))
        digest = sha(data)
        path = objects / (digest + '.json')
        if path.exists():
            if path.read_bytes() != data:
                raise ValueError('Changed immutable knowledge object: ' + digest)
        else:
            catalog.save(path, data)
        return {'sha256': digest, 'bytes': len(data)}

    def component(kind, identity, data):
        return dict(put({'schema_version': 1, 'kind': kind, 'id': identity, 'data': data}),
                    kind=kind, id=identity)

    # Retain exact reviewed source bytes and license text. The phone uses this
    # component instead of an APK source snapshot for vehicle-bound readings.
    review_json = standard_core.REVIEW_PATH.read_text()
    review = json.loads(review_json)
    standard = root / 'sources/SAEJ1979'
    for name, digest in review['sources']['obdb']['hashes'].items():
        if sha((standard / name).read_bytes()) != digest:
            raise ValueError('Standard source disagrees with reviewed evidence: ' + name)
    core = component('standard_core', 'SAEJ1979', {
        'review_json': review_json, 'source_json': (standard / 'default.json').read_text(),
        'license': (standard / 'LICENSE').read_text(),
        'provenance': json.loads((standard / 'provenance.json').read_bytes())})
    attribution = component('references', 'source-attribution', {'records': [
        {'kind': 'source_notice_or_license', 'source': str(path.relative_to(root)) if path.is_relative_to(root) else path.name,
         'text': path.read_text()} for path in attribution_files]})

    definitions = defaultdict(list)
    for dataset, raw in read_rows(root, 'catalog.sqlite3',
                                  'SELECT dataset,definition FROM definitions ORDER BY dataset,signal_id,id'):
        definitions[dataset].append(json.loads(raw))
    sources = {}
    for raw, in read_rows(root, 'catalog.sqlite3', 'SELECT metadata FROM sources ORDER BY id'):
        meta = json.loads(raw)
        folder = root / 'sources' / meta['dataset']
        for name, digest in meta['hashes'].items():
            if name not in ('default.json', 'LICENSE') or sha((folder / name).read_bytes()) != digest:
                raise ValueError('Source integrity failure: ' + meta['dataset'])
        sources[meta['dataset']] = {'provenance': meta, 'license': (folder / 'LICENSE').read_text()}
    definition_components = {dataset: component('definitions', dataset, {
        'definitions': rows, **sources[dataset]}) for dataset, rows in definitions.items()}

    references = defaultdict(list)
    by_key = defaultdict(set)
    for scope, key, raw in read_rows(root, 'references.sqlite3',
                                    'SELECT scope,key,definition FROM records ORDER BY scope,kind,key'):
        references[scope].append(json.loads(raw))
        by_key[key].add(scope)
    reference_components = {scope: component('references', 'references:' + scope, {'records': rows})
                            for scope, rows in references.items()}
    per_year = defaultdict(dict)
    for filename, table, column, section in (
            ('coverage-cards.sqlite3', 'cards', 'card', 'coverage'),
            ('vehicle-context.sqlite3', 'contexts', 'context', 'context'),
            ('readiness.sqlite3', 'readiness', 'audit', 'readiness')):
        for dataset, year, raw in read_rows(root, filename,
                                           f'SELECT dataset,year,{column} FROM {table} ORDER BY dataset,year'):
            per_year[dataset, year][section] = json.loads(raw)
    for dataset, year, raw in read_rows(root, 'read-plans.sqlite3',
                                       'SELECT dataset,year,plan FROM plans ORDER BY dataset,year,signal_id,command_id'):
        per_year[dataset, year].setdefault('plans', []).append(json.loads(raw))

    # These records are deliberately supplied by the catalog maintainer, never
    # inferred from matching engine names or displacement. A conditional
    # component is knowledge only until its exact identity predicates match.
    extra = json.loads(bindings.read_bytes()) if bindings else {'schema_version': 1, 'components': [], 'bindings': []}
    if extra['schema_version'] != 1:
        raise ValueError('Unsupported knowledge binding schema')
    shared = {}
    for row in extra['components']:
        if row['kind'] not in KINDS or row['id'] in shared or not row.get('provenance'):
            raise ValueError('Invalid or unattributed shared component')
        shared[row['id']] = component(row['kind'], row['id'], {
            'records': row['records'], 'provenance': row['provenance']})
    assignments = defaultdict(list)
    for row in extra['bindings']:
        if row['component'] not in shared or not row.get('requires'):
            raise ValueError('Shared component requires an explicit applicability binding')
        if set(row['requires']) - {'engine', 'transmission', 'ecu', 'calibration', 'market'}:
            raise ValueError('Unsupported applicability predicate')
        if any(not isinstance(v, str) or not v.strip() for v in row['requires'].values()):
            raise ValueError('Empty applicability predicate')
        assignments[row['dataset'], row['year']].append(dict(shared[row['component']], requires=row['requires']))

    entries = []
    for (dataset, year), data in sorted(per_year.items()):
        if 'coverage' not in data:
            continue  # Research-only contexts are not published vehicle packages.
        if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,127}', dataset) or not 2000 <= year <= 2099:
            raise ValueError('Invalid vehicle knowledge selector')
        if not {'coverage', 'context', 'readiness'} <= set(data):
            raise ValueError('Incomplete vehicle knowledge: ' + dataset)
        data.setdefault('plans', [])
        selected = {scope for scope in references if scope in ('', '*', 'SAEJ1979', dataset)}
        # Follow exact cross-reference keys to a fixed point. Grouping by source
        # scope keeps the same reference component reusable across model years.
        pending = list(strings(data)) + list(strings([references[s] for s in selected]))
        while pending:
            for scope in by_key.get(pending.pop(), ()):
                if scope not in selected:
                    selected.add(scope)
                    pending.extend(strings(references[scope]))
        components = [core, attribution]
        for name in dict.fromkeys(('SAEJ1979', dataset)):
            if name in definition_components:
                components.append(definition_components[name])
        components.extend(reference_components[s] for s in sorted(selected))
        components.append(component('vehicle', f'{dataset}:{year}', data))
        components.extend(assignments[dataset, year])
        manifest = {'schema_version': 1, 'kind': 'car_manifest', 'dataset': dataset, 'year': year,
                    'reader_version': 1, 'components': components,
                    'fitment_verified': False}
        descriptor = put(manifest)
        entries.append(dict(descriptor, dataset=dataset, year=year))
    if not entries:
        raise ValueError('No prepared car knowledge')
    if any(fingerprint(path) != expected for path, expected in before.items()):
        raise ValueError('Knowledge inputs changed during publication; the previous catalog is retained')
    old_path = output / 'catalog.json'
    old = json.loads(old_path.read_bytes()) if old_path.exists() else {}
    if old.get('packages') == entries:
        return old
    current = {'schema_version': 1, 'sequence': old.get('sequence', 0) + 1, 'packages': entries}
    payload = encoded(current)
    if len(payload) > CATALOG_LIMIT:
        raise ValueError('Knowledge catalog exceeds limit')
    catalog.save(old_path, payload)
    return current


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=['build'])
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--bindings', type=Path)
    args = parser.parse_args()
    result = build(args.root, args.output or args.root / 'knowledge', args.bindings)
    print(json.dumps({'sequence': result['sequence'], 'packages': len(result['packages'])}))


if __name__ == '__main__':
    main()
