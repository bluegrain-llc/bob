"""Selected P5 Toyota supplied-DID arithmetic; no source program or car I/O."""
from contextlib import contextmanager
from decimal import Decimal
import hashlib
import json
import os
import re
import zlib

from . import catalog, toyota_catalog

REVIEW_PATH = catalog.PACKAGE / 'toyota-did-reviews.json'


@contextmanager
def source(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if (review['decoder'] != 'p5-linear-msb0-v1' or review['allowed_protocols'] != [6, 7, 8, 9]
            or review['integer_division'] != 'truncate_toward_zero_before_offset_and_decimal_point'):
        raise ValueError('Unreviewed Toyota DID decoder policy')
    if toyota_catalog.sha(toyota_catalog.REVIEW_PATH) != review['base_review_sha256']:
        raise ValueError('Toyota base source review changed')
    with toyota_catalog.source(root) as (db, base, _):
        if (base['repository'], base['commit'], base['folder']) != (
                review['repository'], review['commit'], review['folder']):
            raise ValueError('Toyota DID and base provenance disagree')
        folder = root / review['folder']
        pins = {**review['additional_hashes'], review['membership_file']: review['membership_sha256']}
        for name, digest in pins.items():
            path = folder / name
            if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                    or path.stat().st_size > 2 * 1024 * 1024 or toyota_catalog.sha(path) != digest):
                raise ValueError('Toyota DID evidence changed or is missing: ' + name)
        document = json.loads((folder / review['membership_file']).read_bytes())
        if (document.get('schema_version') != 1
                or document.get('source_db_sha256') != base['hashes'][base['database']]
                or not isinstance(document.get('categories'), dict)
                or len(document['categories']) != review['membership_categories']):
            raise ValueError('Invalid Toyota DID membership provenance')
        yield db, base, review, document['categories']


def provenance(base, review):
    return {**toyota_catalog.provenance(base), 'did_review_sha256': toyota_catalog.sha(REVIEW_PATH),
            'did_membership_sha256': review['membership_sha256'], 'did_limits': review['limits'],
            'did_reuse': review['reuse']}


def _rows(db, base, review, memberships, region, category_id, did=None, query='', definition_id=None, limit=10):
    if (region not in ('NA', 'EU', 'JP') or type(category_id) is not int or not 1 <= category_id <= 65535
            or (did is not None and (type(did) is not int or not 0 <= did <= 65535))
            or (definition_id is not None and (type(definition_id) is not int or not 1 <= definition_id <= 10000000))
            or not isinstance(query, str) or len(query) > 128 or len(query.split()) > 8
            or type(limit) is not int or not 1 <= limit <= 20):
        raise ValueError('Expected exact bounded Toyota source selector and limit1..20')
    category = db.execute('SELECT key,database_name,generation FROM ecus WHERE region=? AND category_id=?',
                          (region, category_id)).fetchone()
    if category is None:
        raise ValueError('Unknown exact Toyota region/category')
    set_id = memberships.get(f'{region}:{category_id}')
    if set_id is None:
        return []
    if type(set_id) is not int or set_id <= 0:
        raise ValueError('Invalid Toyota source membership set')
    clauses, args = ['g.set_id=?'], [set_id]
    if did is not None:
        clauses.append('g.key=?')
        args.append(f'0x{did:04X}')
    if definition_id is not None:
        clauses.append('d.id=?')
        args.append(definition_id)
    for word in query.split():
        clauses.append("n.value LIKE ? ESCAPE '\\'")
        args.append('%' + word.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%')
    sql = '''SELECT d.id,g.key,d.generation,decoder.value,l.monitor_key,n.value,l.bit_start,l.bit_end,
        d.alternate_did,d.mul,d.div,d.offset,d.decimal_point_count,d.signed,u.value,p.entry_count
        FROM did_membership_groups g JOIN did_membership_rows m
        ON m.set_id=g.set_id AND m.group_position=g.position
        JOIN signal_definitions d ON d.id=m.definition_id
        JOIN text_values decoder ON decoder.id=d.decoder_id
        LEFT JOIN signal_monitors sm ON sm.id=d.monitor_id
        LEFT JOIN signal_labels l ON l.id=COALESCE(d.label_id,sm.label_id)
        LEFT JOIN text_values n ON n.id=l.name_id LEFT JOIN text_values u ON u.id=d.unit_id
        LEFT JOIN signal_pattern_sets p ON p.id=d.pattern_id
        WHERE ''' + ' AND '.join(clauses) + ' ORDER BY g.key,m.position LIMIT ?'
    fields = ['definition_id', 'source_DID_key', 'signal_generation', 'decoder', 'monitor_key', 'name',
              'bit_start', 'bit_end', 'alternate_did', 'mul', 'div', 'offset', 'decimal_point_count',
              'signed', 'source_unit', 'pattern_count']
    rows = []
    for raw in db.execute(sql, (*args, limit)):
        row = dict(zip(fields, raw))
        if not isinstance(row['source_DID_key'], str) or not re.fullmatch(r'0x[0-9A-F]{4}', row['source_DID_key']):
            raise ValueError('Unreviewed Toyota source DID key')
        if any(v is not None and (not isinstance(v, str) or len(v) > 256) for v in (row['name'], row['source_unit'])):
            raise ValueError('Invalid Toyota source label/unit')
        wire_did = int(row['source_DID_key'], 16)
        row.update(region=region, category_id=category_id, category_key=category[0],
                   category_database=category[1], source_generation=category[2], did=wire_did,
                   source_application_request=f'22{wire_did:04X}', positive_prefix=f'62{wire_did:04X}',
                   alternate_DID_is_request=False, route_binding=None, session_binding=None,
                   metric_configuration_binding='not_established', model_year_binding=None,
                   auto_execute=False, value=None, healthy_assessment=None, vehicle_verified=False,
                   status='source_arithmetic_descriptor_not_installed_sensor', source=provenance(base, review))
        rows.append(row)
    return rows


def search(root, region, category_id, did=None, query='', limit=10):
    with source(root) as (db, base, review, memberships):
        return _rows(db, base, review, memberships, region, category_id, did, query, limit=limit)


def calculate(row, payload):
    """Independent bounded integer/decimal arithmetic; return a hold on gaps."""
    if row['signal_generation'] != 5 or row['decoder'] != 'p5-linear-msb0-v1':
        return 'unreviewed_decoder', None
    names = ('bit_start', 'bit_end', 'mul', 'div', 'offset', 'decimal_point_count', 'signed', 'pattern_count')
    if any(type(row.get(k)) is not int for k in names):
        return 'missing_or_invalid_physical_metadata', None
    start, end = row['bit_start'], row['bit_end']
    if start < 0 or end < start or end - start >= 64 or end > 32759:
        return 'unreviewed_field_width', None
    if row['pattern_count'] != 0:
        return 'state_mapping_held_no_engineering_value', None
    if not isinstance(row['source_unit'], str) or not row['source_unit'].strip():
        return 'missing_engineering_unit', None
    if (row['div'] <= 0 or row['signed'] not in (0, 1) or not 0 <= row['decimal_point_count'] <= 8
            or any(abs(row[k]) > 2**63 - 1 for k in ('mul', 'div', 'offset'))):
        return 'unreviewed_physical_metadata', None
    if end >= len(payload) * 8:
        return 'short_signal_data', None
    # MSB0, inclusive endpoints, after the complete 62 DID-high DID-low prefix.
    width = end - start + 1
    raw = (int.from_bytes(payload, 'big') >> (len(payload) * 8 - end - 1)) & ((1 << width) - 1)
    signed_raw = raw - (1 << width) if row['signed'] and raw & (1 << (width - 1)) else raw
    product = signed_raw * row['mul']
    quotient = abs(product) // row['div']
    if product < 0:
        quotient = -quotient
    scaled = quotient + row['offset']
    decimals = row['decimal_point_count']
    # An exact decimal string avoids float rounding and Python floor division.
    text = str(abs(scaled)).rjust(decimals + 1, '0')
    if decimals:
        text = text[:-decimals] + '.' + text[-decimals:]
    if scaled < 0:
        text = '-' + text
    unit = {'℃': 'degC', '°C': 'degC'}.get(row['source_unit'], row['source_unit'])
    return 'decoded_source_candidate', {'raw_unsigned': raw, 'raw_signed': signed_raw,
            'converted_integer': scaled, 'value_decimal': text, 'value': float(Decimal(text)),
            'unit': unit, 'division': 'truncate_toward_zero_before_offset_and_decimal_point'}


def inspect(root, region, category_id, did, definition_id, protocol, application_response):
    if (type(did) is not int or not 0 <= did <= 65535 or type(protocol) is not int
            or type(definition_id) is not int or not 1 <= definition_id <= 10000000
            or not isinstance(application_response, str)
            or not re.fullmatch(r'(?:[0-9a-fA-F]{2}){1,4098}', application_response)):
        raise ValueError('Expected exact DID, protocol and bounded complete application response')
    with source(root) as (db, base, review, memberships):
        rows = _rows(db, base, review, memberships, region, category_id, did,
                     definition_id=definition_id, limit=2)
        payload = bytes.fromhex(application_response)
        result = {'region': region, 'category_id': category_id, 'did': did, 'definition_id': definition_id,
                  'application_response': application_response.upper(), 'decoded': None,
                  'metric_configuration_binding': 'not_established', 'healthy_assessment': None,
                  'native_equivalence_established': False, 'vehicle_verified': False,
                  'live_vehicle_connection': False, 'source': provenance(base, review), 'limits': review['limits']}
        if len(rows) != 1:
            return {**result, 'status': 'selector_not_found' if not rows else 'ambiguous_source_membership'}
        result['definition'] = rows[0]
        if protocol not in review['allowed_protocols']:
            return {**result, 'status': 'unsupported_protocol'}
        if payload[:1] == b'\x7F':
            if len(payload) != 3 or payload[1] != 0x22:
                return {**result, 'status': 'malformed_or_unrelated_negative_response'}
            return {**result, 'status': 'response_pending' if payload[2] == 0x78 else 'negative_response',
                    'negative_response_code': f'{payload[2]:02X}'}
        if not payload.startswith(bytes([0x62, did >> 8, did & 255])):
            return {**result, 'status': 'response_echo_mismatch'}
        status, value = calculate(rows[0], payload[3:])
        return {**result, 'status': status, 'decoded': value}


def inventory(root):
    with source(root) as (db, base, review, memberships):
        sets = sorted(set(memberships.values()))
        if any(type(i) is not int or i <= 0 for i in sets):
            raise ValueError('Invalid Toyota DID membership sets')
        counts = {str(generation): count for generation, count in db.execute('SELECT d.generation,COUNT(DISTINCT d.id) FROM did_membership_rows m '
            'JOIN signal_definitions d ON d.id=m.definition_id WHERE m.set_id IN ('
            + ','.join('?' for _ in sets) + ') GROUP BY d.generation', sets)} if sets else {}
        return {'categories': len(memberships), 'unique_membership_sets': len(sets),
                'definition_records_by_signal_generation': counts,
                'prepared_vehicle_or_sensor_count': None, 'model_year_binding': None,
                'native_equivalence_established': False, 'source': provenance(base, review), 'limits': review['limits']}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder'] / review['membership_file']).exists():
        return
    data = inventory(root)
    yield {'kind': 'toyota_did_inventory_reference', 'scope': 'Toyota:no_year_binding',
           'key': 'toyota-did:inventory', 'definition': data, 'provenance': data['source'], 'vehicle_verified': False}
    with source(root) as (db, base, review, memberships):
        for selected in review['selected_examples']:
            rows = _rows(db, base, review, memberships, **selected, limit=2)
            if len(rows) != 1:
                raise ValueError('Missing or ambiguous selected Toyota DID fact')
            row = rows[0]
            yield {'kind': 'toyota_did_signal_reference', 'scope': 'Toyota:' + row['category_database'],
                   'key': f"toyota-did:{row['region']}:{row['category_id']}:{row['did']:04X}:{row['definition_id']}",
                   'definition': row, 'provenance': row['source'], 'vehicle_verified': False}


def build_memberships(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    with toyota_catalog.source(root) as (db, base, _):
        if toyota_catalog.sha(toyota_catalog.REVIEW_PATH) != review['base_review_sha256']:
            raise ValueError('Toyota base review changed before extraction')
        sizes = dict(db.execute('SELECT id,group_count FROM did_membership_sets'))
        categories, bodies = {}, {}
        sql = '''SELECT e.region,e.category_id,b.definition_id,d.data FROM ecus e
            JOIN source_documents s ON s.member=e.catalog_member JOIN ecu_catalog_bindings b ON b.document_id=s.id
            JOIN ecu_catalog_definitions d ON d.id=b.definition_id ORDER BY e.region,e.category_id'''
        for region, category, definition, blob in db.execute(sql):
            if definition not in bodies:
                if blob[:4] == bytes.fromhex('28B52FFD'):
                    try:
                        from compression import zstd
                    except ImportError as error:
                        raise ValueError('Python3.14 required only to build Toyota DID memberships') from error
                    decoder = zstd.ZstdDecompressor()
                else:
                    decoder = zlib.decompressobj()
                raw = decoder.decompress(blob, 8 * 1024 * 1024 + 1)
                if len(raw) > 8 * 1024 * 1024 or not decoder.eof or decoder.unused_data:
                    raise ValueError('Invalid Toyota DID source body')
                marker = json.loads(raw)['dids']
                if set(marker) != {'$did_membership'} or type(marker['$did_membership']) is not int:
                    raise ValueError('Invalid Toyota source membership marker')
                bodies[definition] = marker['$did_membership']
            if sizes[bodies[definition]]:
                categories[f'{region}:{category}'] = bodies[definition]
        document = {'schema_version': 1, 'source_db_sha256': base['hashes'][base['database']], 'categories': categories}
    data = (json.dumps(document, separators=(',', ':')) + '\n').encode()
    if hashlib.sha256(data).hexdigest() != review['membership_sha256']:
        raise ValueError('Toyota DID extraction disagrees with reviewed digest')
    path = root / review['folder'] / review['membership_file']
    temporary = path.with_suffix('.build.json')
    temporary.write_bytes(data)
    os.replace(temporary, path)
    return {'categories': len(categories), 'source_code_executed': False}


def fetch(root):
    toyota_catalog.fetch(root)
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    for name, digest in review['additional_hashes'].items():
        path = folder / name
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Symlink in Toyota DID evidence')
        if not path.exists():
            data = catalog.download(f"https://raw.githubusercontent.com/{review['repository']}/{review['commit']}/{name}")
            if len(data) > 2 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != digest:
                raise ValueError('Toyota DID download disagrees with review')
            catalog.save(path, data)
        elif toyota_catalog.sha(path) != digest:
            raise ValueError('Existing Toyota DID source changed')
    return build_memberships(root)


if __name__ == '__main__':
    import argparse
    from pathlib import Path
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('command', choices=('fetch', 'build-memberships'))
    args = parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command == 'fetch' else build_memberships(args.root), indent=2))
