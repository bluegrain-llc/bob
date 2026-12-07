"""Bounded older Toyota layout facts from ignored local source evidence.

This module reads SQLite and a hash-pinned numeric membership extraction. It
does not import upstream code, decompress OEM documents, interpret measurements
or infer a request/service from a source PID number.
"""
from contextlib import closing, contextmanager
import hashlib
import json
import os
import sqlite3
import zlib

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'toyota-catalog-reviews.json'


def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def build_memberships(root):
    """Reproduce numeric memberships from pinned blobs, with no source program.

    The public catalog uses Zstandard. Python3.14 is needed for this one-time
    extraction; runtime queries continue to use the Python3.10 standard library.
    Existing files are replaced only by bytes matching the reviewed digest.
    """
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    for name, digest in review['hashes'].items():
        path = folder / name
        if path.is_symlink() or not path.is_file() or sha(path) != digest:
            raise ValueError('Toyota extraction source changed or is missing: ' + name)
    categories, bodies = {}, {}
    with closing(sqlite3.connect((folder / review['database']).resolve().as_uri() + '?mode=ro', uri=True)) as db:
        db.execute('PRAGMA trusted_schema=OFF')
        db.execute('PRAGMA query_only=ON')
        sql = '''SELECT e.region,e.category_id,b.definition_id,d.data FROM ecus e
            JOIN source_documents s ON s.member=e.catalog_member
            JOIN ecu_catalog_bindings b ON b.document_id=s.id
            JOIN ecu_catalog_definitions d ON d.id=b.definition_id ORDER BY e.region,e.category_id'''
        for region, category, definition, blob in db.execute(sql):
            if definition not in bodies:
                if blob[:4] == bytes.fromhex('28B52FFD'):
                    try:
                        from compression import zstd
                    except ImportError as error:
                        raise ValueError('Python3.14 is required only to build Toyota memberships') from error
                    decoder = zstd.ZstdDecompressor()
                else:
                    decoder = zlib.decompressobj()
                raw = decoder.decompress(blob, 8 * 1024 * 1024 + 1)
                if len(raw) > 8 * 1024 * 1024 or not decoder.eof or decoder.unused_data:
                    raise ValueError('Invalid or oversized Toyota source body')
                body = json.loads(raw)
                bodies[definition] = [x['$legacy_freeze_signal'] for x in body.get('legacy_records', [])
                                      if isinstance(x, dict) and '$legacy_freeze_signal' in x]
            if bodies[definition]:
                categories[f'{region}:{category}'] = bodies[definition]
    document = {'schema_version': 1, 'source_db_sha256': review['hashes'][review['database']],
                'categories': categories,
                'limits': 'Source memberships only; repeated categories/regions do not establish independent definitions, model-year or ECU availability.'}
    data = (json.dumps(document, separators=(',', ':')) + '\n').encode()
    if hashlib.sha256(data).hexdigest() != review['membership_sha256']:
        raise ValueError('Toyota membership extraction disagrees with reviewed digest')
    path = folder / review['membership_file']
    temporary = path.with_suffix('.build.json')
    temporary.write_bytes(data)
    os.replace(temporary, path)
    return {'categories': len(categories), 'bytes': len(data), 'source_code_executed': False}


def fetch(root):
    """Explicit operator preparation only; no network operation is an MCP tool."""
    from urllib.request import Request, urlopen
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    for name, digest in review['hashes'].items():
        path = folder / name
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Symlink in Toyota source snapshot')
        if path.exists():
            if sha(path) != digest:
                raise ValueError('Existing Toyota source changed: ' + name)
            continue
        origin = f"https://raw.githubusercontent.com/{review['repository']}/{review['commit']}/"
        if name == review['database']:
            origin = f"https://media.githubusercontent.com/media/{review['repository']}/{review['commit']}/"
            upstream_path = 'catalog/catalog.sqlite'
        elif name == 'tree.json':
            origin = f"https://api.github.com/repos/{review['repository']}/git/trees/{review['commit']}?recursive=1"
            upstream_path = ''
        else:
            upstream_path = name
        path.parent.mkdir(parents=True, exist_ok=True)
        temporary = path.with_suffix(path.suffix + '.download')
        bound = 400 * 1024 * 1024 if name == review['database'] else 2 * 1024 * 1024
        size = 0
        try:
            with urlopen(Request(origin + upstream_path, headers={'User-Agent': 'diagnostic-source-research'}), timeout=30) as response, temporary.open('wb') as out:
                for block in iter(lambda: response.read(1024 * 1024), b''):
                    size += len(block)
                    if size > bound:
                        raise ValueError('Oversized Toyota source download')
                    out.write(block)
            if name == 'tree.json':
                temporary.write_bytes(json.dumps(json.loads(temporary.read_bytes())).encode())
            if sha(temporary) != digest:
                raise ValueError('Toyota download disagrees with reviewed digest: ' + name)
            os.replace(temporary, path)
        finally:
            temporary.unlink(missing_ok=True)
    metadata = {key: review[key] for key in ('repository', 'commit', 'hashes')}
    metadata_path = folder / 'metadata.json'
    if metadata_path.exists() and json.loads(metadata_path.read_bytes()) != metadata:
        raise ValueError('Existing Toyota metadata disagrees with review')
    if not metadata_path.exists():
        catalog.save(metadata_path, metadata)
    return build_memberships(root)


@contextmanager
def source(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    pins = {**review['hashes'], review['membership_file']: review['membership_sha256']}
    for name, digest in pins.items():
        path = folder / name
        bound = 400 * 1024 * 1024 if name == review['database'] else 2 * 1024 * 1024
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > bound or sha(path) != digest):
            raise ValueError('Toyota source evidence changed or is missing: ' + name)
    metadata = json.loads((folder / 'metadata.json').read_bytes())
    if (metadata.get('repository'), metadata.get('commit'), metadata.get('hashes')) != (
            review['repository'], review['commit'], review['hashes']):
        raise ValueError('Toyota source metadata disagrees with review')
    membership = json.loads((folder / review['membership_file']).read_bytes())
    if (membership.get('schema_version') != 1 or membership.get('source_db_sha256') != review['hashes'][review['database']]
            or not isinstance(membership.get('categories'), dict)
            or len(membership['categories']) != review['membership_categories']):
        raise ValueError('Toyota numeric membership provenance is invalid')
    try:
        with closing(sqlite3.connect((folder / review['database']).resolve().as_uri() + '?mode=ro', uri=True)) as db:
            db.execute('PRAGMA trusted_schema=OFF')
            db.execute('PRAGMA query_only=ON')
            schema = db.execute("SELECT value FROM meta WHERE key='schema'").fetchone()
            release = db.execute("SELECT value FROM meta WHERE key='release'").fetchone()
            if schema != (review['database_schema'],) or release != (review['source_release'],):
                raise ValueError('Unreviewed Toyota source schema/release')
            yield db, review, membership['categories']
    except sqlite3.DatabaseError as error:
        raise ValueError('Invalid retained Toyota catalog') from error


def provenance(review):
    return {'id': review['source_id'], 'repository': review['repository'], 'commit': review['commit'],
            'url': 'https://github.com/' + review['repository'] + '/tree/' + review['commit'],
            'database_sha256': review['hashes'][review['database']],
            'membership_sha256': review['membership_sha256'],
            'review_sha256': sha(REVIEW_PATH), 'reuse': review['reuse']}


def inventory(root):
    with source(root) as (db, review, memberships):
        counts = {table: db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
                  for table in review['source_counts']}
        regions = dict(db.execute('SELECT region,COUNT(*) FROM ecus GROUP BY region'))
        if (counts, regions) != (review['source_counts'], review['region_ECU_rows']):
            raise ValueError('Toyota source inventory disagrees with review')
        return {'source_counts': counts, 'region_ECU_rows': regions,
                'categories_with_legacy_layout_memberships': len(memberships),
                'membership_appearances': sum(len(v) for v in memberships.values()),
                'unique_legacy_entry_ids': len({i for v in memberships.values() for i in v}),
                'source_region_is_vehicle_fitment': False, 'generation_is_model_year': False,
                'model_year_binding': None, 'metric_configuration_binding': 'not_established',
                'measurement_interpretation_implemented': False, 'auto_execute': False,
                'vehicle_verified': False, 'source': provenance(review), 'limits': review['limits']}


def _search(db, review, memberships, region, category_id, query='', entry_id=None, limit=10):
    if (region not in ('NA', 'EU', 'JP') or type(category_id) is not int or not 1 <= category_id <= 65535
            or not isinstance(query, str) or len(query) > 128 or len(query.split()) > 8
            or type(limit) is not int or not 1 <= limit <= 20
            or (entry_id is not None and (type(entry_id) is not int or not 1 <= entry_id <= 10000000))):
        raise ValueError('Expected exact Toyota region/category, bounded query/entry and limit1..20')
    category = db.execute('SELECT key,database_name,generation FROM ecus WHERE region=? AND category_id=?',
                          (region, category_id)).fetchone()
    if category is None:
        raise ValueError('Unknown exact source region/category')
    members = memberships.get(f'{region}:{category_id}', [])
    if (not isinstance(members, list) or len(members) > 8192
            or any(type(i) is not int or not 1 <= i <= 10000000 for i in members)
            or len(set(members)) != len(members)):
        raise ValueError('Invalid or oversized exact category membership')
    if entry_id is not None:
        if entry_id not in members:
            raise ValueError('Entry is not a member of this exact region/category')
        members = [entry_id]
    if not members:
        return []
    where = ['e.id IN (' + ','.join('?' for _ in members) + ')']
    args = list(members)
    for word in query.split():
        where.append("n.value LIKE ? ESCAPE '\\'")
        args.append('%' + word.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%')
    sql = '''SELECT e.id,e.record_number,e.table_number,src.value,n.value,l.value,
        d.monitor_key,d.pid,d.bit_start,d.bit_end,d.data_type,d.live_member,d.freeze_member,
        d.support_policy,d.support_condition_key,d.support_condition_resolved,d.support_count,
        d.dynamic_count,d.exception_handler_flag,d.exception_handler_id,d.begin_condition,d.slope_condition,
        p.bit_width,p.mul,p.div,p.offset,p.decimal_point_count,p.sign_mode,u.value
        FROM legacy_freeze_entries e JOIN legacy_freeze_definitions d ON d.id=e.definition_id
        JOIN text_values src ON src.id=e.source_id LEFT JOIN text_values n ON n.id=d.name_id
        JOIN text_values l ON l.id=d.layout_id JOIN freeze_physical_defs p ON p.id=d.physical_id
        JOIN freeze_units fu ON fu.id=p.unit_id LEFT JOIN text_values u ON u.id=fu.text_id
        WHERE ''' + ' AND '.join(where) + ' ORDER BY e.id LIMIT ?'
    keys = ['entry_id', 'record', 'table', 'source_database', 'name', 'source_layout',
            'monitor_key', 'source_pid', 'bit_start', 'bit_end', 'data_type', 'live_member', 'freeze_member',
            'support_policy', 'support_condition_key', 'support_condition_resolved', 'support_count',
            'dynamic_count', 'exception_handler_flag', 'exception_handler_id', 'begin_condition', 'slope_condition',
            'physical_bit_width', 'mul', 'div', 'offset', 'decimal_point_count', 'sign_mode', 'unit']
    rows = []
    for raw in db.execute(sql, (*args, limit)):
        result = dict(zip(keys, raw))
        if any(value is not None and len(value) > 256 for value in (result['name'], result['unit'])):
            raise ValueError('Oversized Toyota selected label/unit')
        # These are recorded coefficients, not a resolved conversion program.
        # In particular, P5 integer arithmetic cannot be assigned to P3/P4.
        result.update(region=region, category_id=category_id, category_key=category[0],
                      category_database=category[1], source_generation=category[2],
                      bit_order=None, wire_request=None, response_prefix=None, value=None,
                      source_service_binding=None, conversion_execution=None,
                      support_condition_interpretation=None, metric_configuration_binding='not_established',
                      healthy_assessment=None, auto_execute=False, vehicle_verified=False,
                      status='source_layout_metadata_requires_runtime_semantics_review',
                      source=provenance(review), limits=review['limits'])
        rows.append(result)
    return rows


def search(root, region, category_id, query='', entry_id=None, limit=10):
    with source(root) as (db, review, memberships):
        return _search(db, review, memberships, region, category_id, query, entry_id, limit)


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder']).exists():
        return
    data = inventory(root)
    yield {'kind': 'toyota_catalog_inventory_reference', 'scope': 'Toyota:no_year_binding',
           'key': 'toyota-catalog:inventory', 'definition': data,
           'provenance': data['source'], 'vehicle_verified': False}
    with source(root) as (db, review, memberships):
        for selected in review['selected_entries']:
            rows = _search(db, review, memberships, **selected, limit=1)
            if len(rows) != 1:
                raise ValueError('Missing selected Toyota numeric fact')
            data = rows[0]
            yield {'kind': 'toyota_legacy_signal_reference', 'scope': 'Toyota:' + data['source_database'],
                   'key': f"toyota-catalog:{data['region']}:{data['category_id']}:{data['entry_id']}",
                   'definition': data, 'provenance': data['source'], 'vehicle_verified': False}


if __name__ == '__main__':
    import argparse
    from pathlib import Path
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('command', choices=('fetch', 'build-memberships'))
    args = parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command == 'fetch' else build_memberships(args.root), indent=2))
