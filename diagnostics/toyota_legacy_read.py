"""Supplied Toyota P3/P4 live PID interpretation; no upstream or vehicle I/O.

Arithmetic research: Kai Kozlov, MIT; see NOTICE-Toyota-Legacy-Runtime.txt.
"""
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import re
import zlib

from . import catalog, toyota_catalog

REVIEW_PATH = catalog.PACKAGE / 'toyota-legacy-read-reviews.json'
SPECIAL = (6, 7, 8, 9, 10, 11, 19, 24)


def fetch(root=catalog.DEFAULT_ROOT):
    """Explicit operator preparation of MIT evidence; base catalog is separate."""
    review = json.loads(REVIEW_PATH.read_bytes())
    with toyota_catalog.source(root):
        pass
    for name, digest in review['hashes'].items():
        path = root / review['folder'] / name
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Unsafe Toyota legacy runtime evidence')
        if path.exists():
            if not path.is_file() or path.stat().st_size > 2*1024*1024 or toyota_catalog.sha(path) != digest:
                raise ValueError('Existing Toyota legacy runtime evidence changed')
        else:
            raw = catalog.download(f'https://raw.githubusercontent.com/{review["repository"]}/{review["commit"]}/{name}')
            if len(raw) > 2*1024*1024 or hashlib.sha256(raw).hexdigest() != digest:
                raise ValueError('Toyota legacy runtime download disagrees with review')
            catalog.save(path, raw)
    build_frames(root)
    return inventory(root)


@contextmanager
def source(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if review['kind'] != 'legacy-p3-p4-supplied-read-v2' or review['base_review_sha256'] != toyota_catalog.sha(toyota_catalog.REVIEW_PATH):
        raise ValueError('Toyota legacy runtime/base reviews disagree')
    for name, digest in review['hashes'].items():
        path = root / review['folder'] / name
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 2*1024*1024 or toyota_catalog.sha(path) != digest):
            raise ValueError('Toyota legacy runtime evidence missing or changed')
    with toyota_catalog.source(root) as (db, base, memberships):
        path = root / base['folder'] / review['frame_membership_file']
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 2*1024*1024 or toyota_catalog.sha(path) != review['frame_membership_sha256']):
            raise ValueError('Toyota frame membership evidence missing or changed')
        frames = json.loads(path.read_bytes())
        if frames.get('source_db_sha256') != base['hashes'][base['database']] or frames.get('schema_version') != 1:
            raise ValueError('Toyota frame membership provenance disagrees')
        provenance = {**toyota_catalog.provenance(base), 'legacy_read_review_sha256': toyota_catalog.sha(REVIEW_PATH),
            'frame_membership_sha256': review['frame_membership_sha256'],
            'decoder_source': {k: review[k] for k in ('decoder_source_id', 'repository', 'commit', 'hashes', 'reuse')}}
        yield db, base, review, memberships, frames, provenance


def _hex(value, minimum, maximum):
    return isinstance(value, str) and re.fullmatch(r'(?:[0-9a-fA-F]{2}){' + str(minimum) + ',' + str(maximum) + '}', value) is not None


def validated(region, category_id, entry_id, protocol_family, request_hex, application_response_hex, support_hex,
              frame_id, conversion_context, vehicle_type, connection_id):
    if (region not in ('NA', 'EU', 'JP') or type(category_id) is not int or not 1 <= category_id <= 65535
            or type(entry_id) is not int or not 1 <= entry_id <= 10000000 or protocol_family not in ('p3', 'p4')
            or not _hex(request_hex, 2, 255) or not _hex(application_response_hex, 1, 4098)
            or (support_hex is not None and not _hex(support_hex, 1, 255))
            or (protocol_family == 'p3' and support_hex is not None)
            or (protocol_family == 'p4' and (len(request_hex) != 4 or support_hex is None))
            or request_hex[:2].lower() not in ('01', '21')
            or type(frame_id) is not int or not 1 <= frame_id <= 10000000
            or conversion_context not in ('live_pid', 'freeze_basic')
            or (vehicle_type is None) != (connection_id is None)
            or (vehicle_type is not None and (type(vehicle_type) is not int or not 1 <= vehicle_type <= 65535))
            or (connection_id is not None and (type(connection_id) is not int or not 1 <= connection_id <= 10000000))):
        raise ValueError('Expected exact source selectors/frame and paired source vehicle/connection; bounded supplied bytes')


def build_frames(root):
    """Prepare a hash-pinned numeric selector index; OEM source stays local.

    Source JSON bodies are decompressed only during explicit preparation. The
    interpreter reads this small index and never runs upstream code.
    """
    review = json.loads(REVIEW_PATH.read_bytes())
    categories = {}
    with toyota_catalog.source(root) as (db, base, _):
        bodies = {}
        sql = ("SELECT e.region,e.category_id,e.database_name,d.id,d.data FROM ecus e "
               "JOIN source_documents s ON s.member=e.catalog_member "
               "JOIN ecu_catalog_bindings b ON b.document_id=s.id "
               "JOIN ecu_catalog_definitions d ON d.id=b.definition_id ORDER BY e.region,e.category_id")
        for region, category, database, definition, blob in db.execute(sql):
            family = 'p3' if database.endswith('_P3.ddb') else 'p4' if database.endswith('_P4.ddb') else None
            if family is None:
                continue
            if definition not in bodies:
                if blob[:4] == bytes.fromhex('28B52FFD'):
                    try:
                        from compression import zstd
                    except ImportError as error:
                        raise ValueError('Python3.14 required only for Toyota frame preparation') from error
                    decoder = zstd.ZstdDecompressor()
                else:
                    decoder = zlib.decompressobj()
                raw = decoder.decompress(blob, 8*1024*1024+1)
                if len(raw) > 8*1024*1024 or not decoder.eof or decoder.unused_data:
                    raise ValueError('Invalid Toyota selector source body')
                bodies[definition] = json.loads(raw)
            selected = [v for v in bodies[definition].get('selectors', []) if v.get('selector') == '0x6B']
            if len(selected) != 1 or selected[0].get('resolved') is not True:
                continue
            frames = []
            for ref in selected[0]['frames']:
                frame_id = ref['$operation_frame']
                rows = list(db.execute("SELECT w.comm_set,hex(w.send),hex(w.mask),hex(w.check_bytes),"
                    "w.receive_timeout,w.retry_count,f.value,s.value FROM operation_frames o "
                    "JOIN operation_wire_frames w ON w.id=o.wire_id JOIN text_values f ON f.id=o.frame_id "
                    "JOIN text_values s ON s.id=w.selector_id WHERE o.id=?", (frame_id,)))
                if len(rows) != 1 or rows[0][7] != '0x6B':
                    raise ValueError('Missing exact Toyota selector/frame relationship')
                row = rows[0]
                frames.append(dict(frame_id=frame_id, comm_set=row[0], request_template_hex=row[1],
                    response_mask_hex=row[2], positive_check_hex=row[3], timeout=row[4], retry_count=row[5],
                    source_frame_id=row[6], native_selector=107))
            categories[f'{region}:{category}'] = {'protocol_family':family, 'source_database':database, 'frames':frames}
        document = {'schema_version':1, 'source_db_sha256':base['hashes'][base['database']], 'categories':categories}
        data = (json.dumps(document, separators=(',', ':'), sort_keys=True)+'\n').encode()
        if hashlib.sha256(data).hexdigest() != review['frame_membership_sha256']:
            raise ValueError('Toyota frame extraction disagrees with reviewed digest')
        catalog.save(root / base['folder'] / review['frame_membership_file'], data)
    return {'categories':len(categories), 'bytes':len(data), 'upstream_code_executed':False}


def frame_descriptor(frames, region, category_id, protocol_family, frame_id):
    category = frames['categories'].get(f'{region}:{category_id}')
    if not category or category['protocol_family'] != protocol_family:
        raise ValueError('Exact source category does not select this protocol family')
    selected = [f for f in category['frames'] if f['frame_id'] == frame_id]
    if len(selected) != 1:
        raise ValueError('Frame is missing or ambiguous in exact category selector0x6B')
    frame = selected[0]
    request = bytes.fromhex(frame['request_template_hex'])
    if (len(request) < 2 or request[0] not in (1, 0x21) or frame['positive_check_hex'] != f'{request[0]+0x40:02X}'
            or frame['response_mask_hex'] or (protocol_family == 'p4' and len(request) != 2)):
        raise ValueError('Source PID frame geometry is not reviewed')
    return frame


def association(db, region, category_id, frame, vehicle_type, connection_id):
    if vehicle_type is None:
        return None
    rows = list(db.execute("SELECT c.comm_set_id,c.route_selector,c.has_route,c.frame_id "
        "FROM vehicle_definitions v JOIN search_regions r ON r.id=v.region_id "
        "JOIN vehicle_install_references vr ON vr.vehicle_id=v.id "
        "JOIN install_set_owners o ON o.region_id=r.id AND o.install_set_id=vr.install_set_id "
        "JOIN install_set_members m ON m.definition_id=o.definition_id "
        "JOIN vehicle_connections c ON c.id=m.connection_id "
        "WHERE r.name=? AND v.vehicle_type=? AND c.id=? AND c.category_id=?",
        (region, vehicle_type, connection_id, category_id)))
    if not rows:
        raise ValueError('Source vehicle/connection/category association missing')
    return {'vehicle_type':vehicle_type,'connection_id':connection_id,'source_occurrences':len(rows),
        'connection_comm_set':rows[0][0], 'operation_comm_set':frame['comm_set'], 'comm_set_equivalence_established':False, 'route_selector':rows[0][1], 'has_route':bool(rows[0][2]),
        'connection_frame_id':rows[0][3], 'installed_ECU_binding':None,
        'association':'exact_source_graph_only_not_engine_year_or_address_fitment'}


def descriptor(db, base, memberships, region, category_id, entry_id):
    row = toyota_catalog._search(db, base, memberships, region, category_id, entry_id=entry_id, limit=1)[0]
    count = db.execute('SELECT l.entry_count FROM legacy_freeze_entries e JOIN legacy_freeze_definitions d ON d.id=e.definition_id '
        'JOIN freeze_physical_defs p ON p.id=d.physical_id JOIN freeze_pattern_lists l ON l.id=p.pattern_list_id WHERE e.id=?', (entry_id,)).fetchone()
    if count is None or type(count[0]) is not int or count[0] < 0:
        raise ValueError('Missing Toyota physical pattern relationship')
    keys = ('entry_id', 'record', 'table', 'source_database', 'name', 'source_layout', 'monitor_key', 'source_pid',
            'bit_start', 'bit_end', 'data_type', 'live_member', 'freeze_member', 'support_policy', 'support_condition_key',
            'support_condition_resolved', 'support_count', 'dynamic_count', 'exception_handler_flag', 'exception_handler_id',
            'begin_condition', 'slope_condition', 'physical_bit_width', 'mul', 'div', 'offset', 'decimal_point_count',
            'sign_mode', 'unit', 'source_generation', 'category_key', 'category_database')
    return {**{k:row[k] for k in keys}, 'pattern_count': count[0]}


def i32(value):
    return (value + 2**31) % 2**32 - 2**31


def trunc(value, divisor):
    quotient = abs(value) // abs(divisor)
    return -quotient if (value < 0) != (divisor < 0) else quotient


def scalar(value, width, mul, div, offset, sign_mode):
    value &= 0xFFFFFFFF
    bit = (width - 1) & 31
    if value & (1 << bit):
        if sign_mode == 1:
            value = i32(value | ((0xFFFFFFFF << bit) & 0xFFFFFFFF))
        elif sign_mode == 3:
            value = -(value & ((1 << bit) - 1))
    product = (value * i32(mul) + 2**63) % 2**64 - 2**63
    divisor = i32(div)
    if divisor & 0xFFFFFFFF >= 2:
        product = trunc(product, divisor)
    return i32(product + i32(offset))


def live(raw, row, basic):
    kind = row['data_type']
    if kind == 6:
        if raw == 0: return 0
        first = 30000 // raw
        return max(0, first - 50 if first < 623 else 240000 // raw - 4400)
    if kind == 19:
        value = scalar(raw, 32, row['mul'], row['div'], row['offset'], 0)
        hours = trunc(value, 60)
        return i32((value - hours * 60) | (hours * 256))
    if kind == 24:
        return raw >> 1 if raw < 3001 else i32(raw * 8 - 22500)
    if kind in (7, 8, 9, 10, 11):
        width = {7:10, 8:12, 9:10, 10:8, 11:16}[kind]
        bits = [((raw >> (i // 8 * 8)) >> (7 - i % 8)) & 1 for i in range(width)]
        signed = kind in (7, 8, 10)
        value = sum(b << i for i,b in enumerate(bits[:width-1] if signed else bits))
        if signed and bits[-1]: value = -value
        product = i32(value * row['mul'])
        if row['div']: product = trunc(product, row['div'])
        return i32(product + row['offset'])
    return basic


def eligible(row, conversion_context='live_pid'):
    if row['source_layout'] != 'gtsplus-104': return 'unreviewed_source_layout'
    if not row['live_member' if conversion_context == 'live_pid' else 'freeze_member']:
        return 'not_a_source_live_member' if conversion_context == 'live_pid' else 'not_a_source_freeze_member'
    if row['exception_handler_flag']: return 'source_exception_selection_required'
    if row['dynamic_count']: return 'dynamic_LSB_requires_runtime_context'
    if row['support_policy'] or row['support_count'] or not row['support_condition_resolved']:
        return 'source_support_conditions_unresolved'
    if row['pattern_count']: return 'state_mapping_held'
    width = row['bit_end'] - row['bit_start'] + 1
    if not 1 <= width <= 32 or row['physical_bit_width'] != width or row['bit_start'] < 0:
        return 'unreviewed_scalar_geometry'
    if not isinstance(row['unit'], str) or not row['unit'].strip(): return 'missing_engineering_unit'
    if (not 0 <= row['decimal_point_count'] <= 8 or not 0 <= row['sign_mode'] <= 255
            or any(type(row[k]) is not int or not -2**31 <= row[k] <= 2**31-1 for k in ('mul','div','offset'))):
        return 'unreviewed_physical_metadata'
    return None


def interpret(row, provenance, review, region, category_id, entry_id, protocol_family, request_hex, application_response_hex, support_hex, frame_id, conversion_context, vehicle_type, connection_id, frame, source_association=None):
    validated(region, category_id, entry_id, protocol_family, request_hex, application_response_hex, support_hex, frame_id, conversion_context, vehicle_type, connection_id)
    request, response = bytes.fromhex(request_hex), bytes.fromhex(application_response_hex)
    template = bytes.fromhex(frame['request_template_hex'])
    if request != template[:1] + bytes([row['source_pid']]) + template[2:]:
        raise ValueError('Supplied read does not select the exact source PID')
    result = {'region':region, 'category_id':category_id, 'entry_id':entry_id, 'protocol_family':protocol_family,
        'request_hex':request.hex().upper(), 'application_response_hex':response.hex().upper(),
        'support_hex':support_hex.upper() if support_hex is not None else None, 'definition':row, 'source':provenance,
        'source_frame_selector':107, 'source_frame':frame, 'source_vehicle_association':source_association,
        'request_template_verified':True, 'conversion_context':conversion_context, 'transport_validated':False,
        'support_cache_association_verified':False, 'decoder_context': 'live_PID_source_arithmetic' if conversion_context == 'live_pid' else 'freeze_basic_arithmetic_on_supplied_PID_payload_not_freeze_acquisition',
        'decoded':None, 'selected_value':None, 'installed_ECU_binding':None, 'healthy_assessment':None,
        'native_DLL_equivalence_established':False, 'live_vehicle_connection':False, 'limits':review['limits']}
    def finish(status): return {**result, 'status':status}
    if response[0] == 0x7F:
        if len(response) != 3 or response[1] != request[0]: return finish('malformed_or_unrelated_negative_response')
        result['negative_response_code'] = f'{response[2]:02X}'
        return finish('response_pending' if response[2] == 0x78 else 'negative_response')
    if response[:2] != bytes([request[0] + 0x40, request[1]]): return finish('response_echo_mismatch')
    if protocol_family == 'p3':
        payload = response[len(request):]
        unused = b''
    else:
        compact, support = response[2:], bytes.fromhex(support_hex)
        needed = sum(b != 0 for b in support)
        if not compact or len(compact) > len(support) or needed > len(compact):
            return finish('invalid_P4_compact_support_lengths')
        consumed = iter(compact[:needed])
        payload = bytes(next(consumed) if b else 0 for b in support)
        unused = compact[needed:]
    result.update(payload_hex=payload.hex().upper(), unused_trailing_response_hex=unused.hex().upper())
    held = eligible(row, conversion_context)
    if held: return finish(held)
    if row['bit_end'] >= len(payload) * 8: return finish('short_signal_data')
    width = row['bit_end'] - row['bit_start'] + 1
    raw = (int.from_bytes(payload,'big') >> (len(payload)*8-row['bit_end']-1)) & ((1 << width)-1)
    basic = scalar(raw, width, row['mul'], row['div'], row['offset'], row['sign_mode'])
    value = live(raw, row, basic) if conversion_context == 'live_pid' else basic
    decimals = row['decimal_point_count']
    text = str(abs(value)).rjust(decimals+1,'0')
    if decimals: text = text[:-decimals]+'.'+text[-decimals:]
    if value < 0: text = '-'+text
    packed = None
    if row['data_type'] == 19 and conversion_context == 'live_pid':
        minutes = scalar(raw, 32, row['mul'], row['div'], row['offset'], 0)
        hours = trunc(minutes, 60)
        remainder = minutes - hours * 60
        packed = {'total_minutes_before_packing': minutes, 'hours':hours, 'minutes':remainder,
            'packed_integer':value, 'text':('-' if minutes < 0 else '')+f'{abs(hours)}:{abs(remainder):02d}',
            'GUI_GetValueEx_equivalence_established':False}
    result['decoded'] = {'raw_unsigned':raw,'basic_converted_integer':basic,'live_converted_integer':value,
        'value_decimal':text if packed is None else None,'packed_time_display':packed,'unit':row['unit'],'bit_order':'MSB0_inclusive_after_protocol_placement',
        'special_live_format':conversion_context == 'live_pid' and row['data_type'] in SPECIAL,'integer_semantics':'u32_input_i64_product_i32_result_truncate_toward_zero'}
    return finish('decoded_source_candidate_unselected')


def inspect(root, region, category_id, entry_id, protocol_family, request_hex, application_response_hex, support_hex,
            frame_id, conversion_context, vehicle_type, connection_id):
    validated(region, category_id, entry_id, protocol_family, request_hex, application_response_hex, support_hex,
              frame_id, conversion_context, vehicle_type, connection_id)
    with source(root) as (db, base, review, memberships, frames, provenance):
        row = descriptor(db, base, memberships, region, category_id, entry_id)
        frame = frame_descriptor(frames, region, category_id, protocol_family, frame_id)
        source_association = association(db, region, category_id, frame, vehicle_type, connection_id)
        return interpret(row, provenance, review, region, category_id, entry_id, protocol_family, request_hex,
            application_response_hex, support_hex, frame_id, conversion_context, vehicle_type, connection_id, frame, source_association)


def inventory(root):
    with source(root) as (db, base, review, memberships, frames, provenance):
        data_types = dict(db.execute('SELECT data_type,COUNT(*) FROM legacy_freeze_definitions GROUP BY data_type'))
        return {'source':provenance,'source_legacy_definitions':sum(data_types.values()),'source_data_type_counts':{str(k):v for k,v in data_types.items()},
                'source_categories':len(memberships),'scalar_width_limit':32,'live_special_data_types':list(SPECIAL),
                'source_frame_categories':len(frames['categories']), 'numeric_candidate_count':None,'installed_ECU_binding':None,'limits':review['limits'],'vehicle_IO':False}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    base = json.loads(toyota_catalog.REVIEW_PATH.read_bytes())
    if not (root / base['folder'] / review['frame_membership_file']).exists(): return
    data = inventory(root)
    yield {'kind':'toyota_legacy_runtime_inventory_reference','scope':'Toyota:P3_P4_source_read_semantics',
        'key':'toyota-legacy-runtime:inventory','definition':data,'provenance':data['source'],'vehicle_verified':False}


if __name__ == '__main__':
    import argparse
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command',choices=('fetch','inventory','build-frames'))
    parser.add_argument('--root',type=Path,default=catalog.DEFAULT_ROOT)
    a=parser.parse_args()
    print(json.dumps(fetch(a.root) if a.command=='fetch' else build_frames(a.root) if a.command=='build-frames' else inventory(a.root),indent=2))
