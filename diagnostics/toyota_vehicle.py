"""Bounded source vehicle/installation/route discovery without vehicle I/O."""
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import sqlite3

from . import catalog, toyota_catalog, toyota_did

REVIEW_PATH = catalog.PACKAGE / 'toyota-vehicle-reviews.json'
PAGE = 20
ROUTE_FIELDS = ('address_extension', 'change_comm_if_case', 'functional_address', 'functional_address_field',
    'legislated_request_address', 'protocol_info_id', 'request_address', 'request_address_field',
    'request_mask', 'response_mask', 'route_selector', 'functional_request_address',
    'physical_request_address', 'physical_response_address')


def fetch(root=catalog.DEFAULT_ROOT):
    """Fetch only extra evidence; base/P5 preparation is a separate operator step."""
    review=json.loads(REVIEW_PATH.read_bytes())
    with toyota_did.source(root):
        pass
    folder=root/review['folder']
    for name,digest in review['additional_hashes'].items():
        path=folder/name
        if any(p.is_symlink() for p in (path,*path.parents)):
            raise ValueError('Symlink in Toyota vehicle evidence')
        if path.exists():
            if not path.is_file() or path.stat().st_size>2*1024*1024 or toyota_catalog.sha(path)!=digest:
                raise ValueError('Existing Toyota vehicle evidence changed')
        else:
            data=catalog.download(f'https://raw.githubusercontent.com/{review["repository"]}/{review["commit"]}/{name}')
            if len(data)>2*1024*1024 or hashlib.sha256(data).hexdigest()!=digest:
                raise ValueError('Toyota vehicle download disagrees with review')
            catalog.save(path,data)
    return inventory(root)


@contextmanager
def source(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if (review['kind'] != 'vehicle-install-route-v1'
            or review['base_review_sha256'] != toyota_catalog.sha(toyota_catalog.REVIEW_PATH)
            or review['did_review_sha256'] != toyota_catalog.sha(toyota_did.REVIEW_PATH)):
        raise ValueError('Toyota vehicle source review disagrees with prepared reviews')
    with toyota_did.source(root) as (db, base, did, _):
        if any(review[k] != base[k] for k in ('source_id', 'repository', 'commit', 'folder')):
            raise ValueError('Toyota vehicle provenance disagrees with base')
        folder = root / base['folder']
        for name, digest in review['additional_hashes'].items():
            path = folder / name
            if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                    or path.stat().st_size > 2 * 1024 * 1024 or toyota_catalog.sha(path) != digest):
                raise ValueError('Toyota vehicle evidence changed or is missing: ' + name)
        provenance = {**toyota_did.provenance(base, did), 'vehicle_review_sha256': toyota_catalog.sha(REVIEW_PATH),
                      'vehicle_evidence_sha256': review['additional_hashes']}
        yield db, review, provenance


def _validated(operation, region, query, vehicle_type, offset):
    if (operation not in ('vehicles', 'connections') or region not in ('NA', 'EU', 'JP')
            or not isinstance(query, str) or len(query.encode('utf-8')) > 128
            or len(query.split()) > 8 or type(offset) is not int or not 0 <= offset <= 100000
            or (vehicle_type is not None and (type(vehicle_type) is not int or not 1 <= vehicle_type <= 65535))
            or (operation == 'vehicles' and vehicle_type is not None)
            or (operation == 'connections' and (vehicle_type is None or query))):
        raise ValueError('Expected bounded exact Toyota vehicle source selectors')


def _vehicle(row):
    vehicle_type, name, count = row
    if not isinstance(name, str) or len(name.encode('utf-8')) > 256 or not 0 <= count <= 16:
        raise ValueError('Invalid source vehicle name/install count')
    return {'vehicle_type': vehicle_type, 'source_name': name, 'source_install_set_count': count,
            'model_year': None, 'engine': None, 'metric_configuration_binding': 'not_established'}


def _route(db, region_id, category, selector):
    rows = list(db.execute('''SELECT d.id,''' + ','.join('d.' + f for f in ROUTE_FIELDS) + ''',
        c.value,s.value,t.value FROM vehicle_route_owners o
        LEFT JOIN vehicle_route_definitions d ON d.id=o.definition_id
        LEFT JOIN text_values c ON c.id=d.controller_id
        LEFT JOIN text_values s ON s.id=d.request_address_field_semantics_id
        LEFT JOIN text_values t ON t.id=d.transport_kind_id
        WHERE o.region_id=? AND o.category_id=? AND o.route_selector=?''', (region_id, category, selector)))
    if not rows: return 'route_owner_missing', None
    if len(rows) != 1 or rows[0][0] is None:
        raise ValueError('Ambiguous or missing source route definition')
    row = rows[0]
    route = {'definition_id': row[0], **dict(zip(ROUTE_FIELDS, row[1:15])),
             'controller': row[15], 'request_address_field_semantics': row[16], 'transport_kind': row[17]}
    if route['route_selector'] != selector:
        raise ValueError('Source route selector disagrees with exact owner')
    if any(not isinstance(route[k], str) or len(route[k].encode('utf-8')) > 256
           for k in ('request_address_field_semantics', 'transport_kind')):
        raise ValueError('Missing source transport semantics')
    if route['controller'] is not None and (not isinstance(route['controller'], str)
                                            or len(route['controller'].encode('utf-8')) > 256):
        raise ValueError('Invalid source route controller')
    return 'source_route_descriptor', route


def _connections(db, region_id, region, vehicle_id, count):
    refs = list(db.execute('SELECT position,install_set_id FROM vehicle_install_references '
                           'WHERE vehicle_id=? ORDER BY position', (vehicle_id,)))
    if len(refs) != count or [r[0] for r in refs] != list(range(count)):
        raise ValueError('Missing or reordered source install references')
    entries = []
    for ref_position, install_id in refs:
        owners = list(db.execute('SELECT o.definition_id,d.member_count FROM install_set_owners o '
            'LEFT JOIN install_set_definitions d ON d.id=o.definition_id WHERE o.region_id=? AND o.install_set_id=?',
            (region_id, install_id)))
        prefix = {'install_reference_position': ref_position, 'install_set_id': install_id}
        if not owners:
            entries.append({**prefix, 'status': 'install_set_owner_missing', 'connection': None})
            continue
        if len(owners) != 1 or owners[0][1] is None or not 0 <= owners[0][1] <= 128:
            raise ValueError('Ambiguous or invalid source install set')
        definition, expected_count = owners[0]
        members = list(db.execute('''SELECT m.position,c.id,c.category_id,c.comm_set_id,c.frame_id,
            c.route_selector,c.has_route FROM install_set_members m LEFT JOIN vehicle_connections c
            ON c.id=m.connection_id WHERE m.definition_id=? ORDER BY m.position''', (definition,)))
        if (len(members) != expected_count or [m[0] for m in members] != list(range(expected_count))
                or any(m[1] is None or m[6] not in (0, 1) for m in members)):
            raise ValueError('Missing, reordered or invalid source connections')
        for position, cid, category, comm, frame, selector, has_route in members:
            categories = list(db.execute('SELECT key,name,database_name,generation FROM ecus '
                                         'WHERE region=? AND category_id=?', (region, category)))
            if len(categories) > 1:
                raise ValueError('Ambiguous exact source ECU category')
            category_data = None
            if categories:
                key, name, database, generation = categories[0]
                if any(not isinstance(v, str) or len(v.encode('utf-8')) > 256 for v in (key, name, database)):
                    raise ValueError('Invalid source category label')
                category_data = {'key': key, 'source_name': name, 'source_database': database, 'source_generation': generation}
            status, route = _route(db, region_id, category, selector) if has_route else ('connection_has_no_route', None)
            entries.append({**prefix, 'install_definition_id': definition, 'member_position': position,
                'status': 'source_connection', 'connection': {'connection_id': cid, 'category_id': category,
                'comm_set_id': comm, 'frame_id': frame, 'route_selector': selector, 'has_route': bool(has_route),
                'category_status': 'source_category' if category_data else 'category_missing',
                'category': category_data, 'route_status': status, 'route': route,
                'phone_route_binding_implemented': False, 'installed_ECU_binding': None}})
    return entries


def lookup(db, review, provenance, operation, region, query, vehicle_type, offset):
    """Pure bounded relational lookup; preserve duplicates and unresolved edges."""
    _validated(operation, region, query, vehicle_type, offset)
    region_row = db.execute('SELECT id FROM search_regions WHERE name=?', (region,)).fetchone()
    if region_row is None:
        raise ValueError('Unknown source region')
    region_id = region_row[0]
    result = {'operation': operation, 'region': region, 'source': provenance, 'limits': review['limits'],
              'live_vehicle_connection': False, 'auto_execute': False, 'offset': offset}
    if operation == 'vehicles':
        term = '%' + query.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%'
        sql = ' FROM vehicle_definitions v JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND n.value LIKE ? ESCAPE \'\\\''
        total = db.execute('SELECT COUNT(*)' + sql, (region_id, term)).fetchone()[0]
        results = [_vehicle(r) for r in db.execute('SELECT v.vehicle_type,n.value,v.install_count' + sql +
            ' ORDER BY v.vehicle_type LIMIT ? OFFSET ?', (region_id, term, PAGE, offset))]
        result.update(query=query, total_entries=total, results=results)
    else:
        rows = list(db.execute('SELECT v.id,v.vehicle_type,n.value,v.install_count FROM vehicle_definitions v '
            'JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND v.vehicle_type=?', (region_id, vehicle_type)))
        if len(rows) != 1:
            raise ValueError('Unknown or ambiguous exact region/vehicle type')
        vehicle_id, *fields = rows[0]
        vehicle = _vehicle(fields)
        entries = _connections(db, region_id, region, vehicle_id, vehicle['source_install_set_count'])
        result.update(vehicle=vehicle, total_entries=len(entries), results=entries[offset:offset + PAGE],
                      association='source_vehicle_install_connection_only_no_model_year_or_engine_binding')
    result['next_offset'] = offset + len(result['results']) if offset + len(result['results']) < result['total_entries'] else None
    return result


def inspect(root, operation, region, query='', vehicle_type=None, offset=0):
    _validated(operation, region, query, vehicle_type, offset)
    with source(root) as (db, review, provenance):
        return lookup(db, review, provenance, operation, region, query, vehicle_type, offset)


def inventory(root):
    with source(root) as (db, review, provenance):
        counts = {table: db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0] for table in
            ('vehicle_definitions', 'vehicle_install_references', 'install_set_definitions', 'install_set_owners',
             'install_set_members', 'vehicle_connections', 'vehicle_route_owners', 'vehicle_route_definitions')}
        regions = dict(db.execute('SELECT r.name,COUNT(*) FROM vehicle_definitions v JOIN search_regions r ON r.id=v.region_id GROUP BY r.name'))
        return {'counts': counts, 'source_vehicle_rows_by_region': regions, 'source': provenance,
                'vehicle_type_is_model_year': False, 'installed_ECU_binding': None, 'limits': review['limits']}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder']).exists(): return
    data = inventory(root)
    yield {'kind': 'toyota_vehicle_route_inventory_reference', 'scope': 'Toyota:source_vehicle_install_routes',
        'key': 'toyota-source-vehicles:inventory', 'definition': data, 'provenance': data['source'], 'vehicle_verified': False}
    for example in review['selected_examples']:
        data = inspect(root, 'connections', example['region'], vehicle_type=example['vehicle_type'])
        yield {'kind': 'toyota_vehicle_route_reference', 'scope': 'Toyota:source_selector_only',
            'key': f'toyota-source-vehicle:{example["region"]}:{example["vehicle_type"]}',
            'definition': data, 'provenance': data['source'], 'vehicle_verified': False}


if __name__=='__main__':
    import argparse
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command',choices=('fetch','inventory'))
    parser.add_argument('--root',type=Path,default=catalog.DEFAULT_ROOT)
    args=parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command=='fetch' else inventory(args.root),indent=2))
