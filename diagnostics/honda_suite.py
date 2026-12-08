"""Selected local numeric facts; never execute source code or export OEM prose."""
from bisect import bisect_right
from contextlib import closing, contextmanager
import hashlib
import json
import math
import re
import sqlite3

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'honda-suite-reviews.json'
LIMITS = ('Selected supplied-response interpretation from retained local source facts. No installed '
          'ECU/engine/model-year binding, healthy verdict, route discovery, automatic scan or vehicle '
          'connection. VCAN/VKWP/HONDA/VVAG are separate source families. No bulk OEM prose or database '
          'redistribution grant is asserted. Source null/default behavior is not a trusted measurement.')


@contextmanager
def source(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    for name, digest in review['hashes'].items():
        path = folder / name
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 32 * 1024 * 1024
                or hashlib.sha256(path.read_bytes()).hexdigest() != digest):
            raise ValueError('Honda source/license evidence changed or is missing: ' + name)
    metadata = json.loads((folder / 'metadata.json').read_bytes())
    if (metadata.get('repository'), metadata.get('commit'), metadata.get('hashes')) != (
            review['repository'], review['commit'], review['hashes']):
        raise ValueError('Honda source snapshot disagrees with reviewed provenance')
    try:
        with closing(sqlite3.connect((folder / review['database']).resolve().as_uri() + '?mode=ro&immutable=1', uri=True)) as db:
            db.execute('PRAGMA trusted_schema=OFF')
            db.execute('PRAGMA query_only=ON')
            yield db, review
    except sqlite3.DatabaseError as error:
        raise ValueError('Invalid retained Honda source database') from error


def provenance(review):
    return {'id': review['source_id'], 'repository': review['repository'], 'commit': review['commit'],
            'url': 'https://github.com/' + review['repository'] + '/tree/' + review['commit'],
            'database_sha256': review['hashes'][review['database']],
            'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest(), 'reuse': review['reuse']}


def inventory(root):
    with source(root) as (db, review):
        counts = {table: db.execute('SELECT COUNT(*) FROM ' + table).fetchone()[0]
                  for table in review['source_counts']}
        families = dict(db.execute('SELECT family,COUNT(*) FROM systems GROUP BY family'))
        selectors = db.execute('SELECT COUNT(*) FROM (SELECT DISTINCT system,did,signal FROM can_signal_parts)').fetchone()[0]
        signal_ids = db.execute('SELECT COUNT(*) FROM (SELECT DISTINCT system,signal FROM can_signal_parts)').fetchone()[0]
        if (counts, families, selectors, signal_ids) != (review['source_counts'], review['families'],
                review['unique_wire_selectors'], review['unique_system_signal_ids']):
            raise ValueError('Honda inventory disagrees with inspected source')
        systems = []
        for name, family, props in db.execute('SELECT name,family,props FROM systems ORDER BY name'):
            properties = json.loads(props)
            count, identifiers = db.execute('SELECT COUNT(*),COUNT(DISTINCT did) FROM '
                '(SELECT DISTINCT did,signal FROM can_signal_parts WHERE system=?)', [name]).fetchone()
            systems.append({'system': name, 'family': family,
                'protocol_type_source_id': properties.get('PROTOCOL_TYPE'),
                'KWP_target_address': properties.get('ADDRESS') if family == 'VKWP' else None,
                'source_wire_selectors': count, 'source_identifiers': identifiers,
                'generic_ELM_lane': ('conditional_CAN' if family == 'VCAN' else
                    'conditional_KWP_not_DIAG_H' if family == 'VKWP' else 'not_implemented_by_generic_ELM_path'),
                'model_year_binding': None, 'auto_execute': False})
        return {'counts': counts, 'families': families, 'unique_wire_selectors': selectors,
                'unique_system_signal_ids': signal_ids, 'systems': systems,
                'source': provenance(review), 'limits': LIMITS, 'live_vehicle_connection': False}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder']).exists():
        return
    data = inventory(root)
    for row in data['systems']:
        yield {'kind': 'honda_system_family_reference', 'key': 'honda-suite:' + row['system'],
            'scope': 'Honda:' + row['family'], 'definition': {**row, 'limits': LIMITS},
            'provenance': data['source'], 'vehicle_verified': False}
    yield {'kind': 'honda_source_inventory_reference', 'key': 'honda-suite:inventory',
        'scope': 'Honda:no_vehicle_year_binding', 'definition': {k: v for k, v in data.items() if k != 'systems'},
        'provenance': data['source'], 'vehicle_verified': False}


def _selector(system, identifier=None):
    if not isinstance(system, str) or not re.fullmatch(r'[A-Za-z0-9_()-]{1,64}', system):
        raise ValueError('Expected exact bounded source system identifier')
    if identifier is not None and (type(identifier) is not int or not 0 <= identifier <= 65535):
        raise ValueError('Expected source DID/LID integer')


def search(root, system, query='', identifier=None, limit=10):
    _selector(system, identifier)
    if (not isinstance(query, str) or len(query) > 128 or len(query.split()) > 8
            or type(limit) is not int or not 1 <= limit <= 20):
        raise ValueError('Expected bounded signal query')
    with source(root) as (db, review):
        filters, values = ['system=?'], [system]
        if identifier is not None:
            filters.append('did=?'); values.append(identifier)
        for word in query.split():
            # Search local descriptions without redistributing the description corpus.
            filters.append("(symbol LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\')")
            term = '%' + word.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%'
            values.extend([term, term])
        rows = db.execute('SELECT DISTINCT did,signal,symbol,unit FROM can_signal_parts WHERE ' +
            ' AND '.join(filters) + ' ORDER BY did,signal LIMIT ?', [*values, limit]).fetchall()
        return {'system': system, 'results': [{'identifier': did, 'signal': signal,
                'symbol': symbol, 'unit_claim': unit} for did, signal, symbol, unit in rows],
                'limit': limit, 'source': provenance(review), 'limits': LIMITS,
                'live_vehicle_connection': False}


def convert(equation, coefficients, points, inputs):
    """Independent numerical equations; invalid/default/missing input never becomes zero."""
    if not inputs or not all(math.isfinite(x) for x in [*inputs, *coefficients, *(x for p in points for x in p)]):
        raise ValueError('nonfinite_or_missing_numeric_input')
    if equation == 0 and len(coefficients) == 2 and len(inputs) == 1:
        result = coefficients[0] * inputs[0] + coefficients[1]
    elif equation == 1 and len(coefficients) == 3 and len(inputs) == 1:
        denominator = coefficients[0] * inputs[0] + coefficients[1]
        if denominator == 0: raise ValueError('zero_denominator')
        result = coefficients[2] / denominator
    elif equation == 2 and len(coefficients) == 3 and len(inputs) == 2:
        result = coefficients[0] * inputs[0] + coefficients[1] * inputs[1] + coefficients[2]
    elif equation == -1 and len(inputs) == 1 and len(points) >= 2:
        xs = [p[0] for p in points]
        if any(a > b for a, b in zip(xs, xs[1:])): raise ValueError('nonmonotonic_source_map')
        x = inputs[0]
        if x < xs[0] or x > xs[-1]: raise ValueError('outside_source_map_domain')
        right = bisect_right(xs, x)
        if right == len(points): result = points[-1][1]
        else:
            x0, y0 = points[right - 1]; x1, y1 = points[right]
            result = y0 + (x - x0) * (y1 - y0) / (x1 - x0)
    else:
        raise ValueError('unreviewed_equation_or_coefficient_input_count')
    if not math.isfinite(result): raise ValueError('nonfinite_numeric_result')
    return result


def inspect(root, system, identifier, signal, protocol, application_response, converter_id=None):
    _selector(system, identifier)
    if (type(signal) is not int or not 0 <= signal <= 1000000 or type(protocol) is not int
            or protocol not in range(1, 10) or not isinstance(application_response, str)
            or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}){1,4096}', application_response)
            or (converter_id is not None and (type(converter_id) is not int or converter_id < 0))):
        raise ValueError('Invalid supplied Honda signal selector/reply')
    with source(root) as (db, review):
        return _inspect(db, review, system, identifier, signal, protocol, application_response, converter_id)


def _inspect(db, review, system, identifier, signal, protocol, application_response, converter_id=None):
    family_row = db.execute('SELECT family FROM systems WHERE name=?', [system]).fetchone()
    rows = db.execute('SELECT symbol,unit,part,offset,mask,converters FROM can_signal_parts '
                      'WHERE system=? AND did=? AND signal=? ORDER BY part', [system, identifier, signal]).fetchall()
    if family_row is None or not rows: raise ValueError('Source system/signal selector missing')
    family = family_row[0]
    result = {'selector': {'system': system, 'identifier': identifier, 'signal': signal},
        'family': family, 'symbol': rows[0][0], 'protocol_claim': protocol,
        'application_response': application_response.upper(), 'decoded': None,
        'status': 'blocked_source_review', 'blocked_reasons': [], 'source': provenance(review),
        'metric_configuration_binding': 'not_established', 'healthy_assessment': None,
        'live_vehicle_connection': False, 'limits': LIMITS}
    def blocked(reason):
        result['blocked_reasons'].append(reason)
        return result
    if not ((family == 'VCAN' and protocol in (6, 7, 8, 9)) or
            (family == 'VKWP' and protocol in (4, 5) and identifier <= 255)):
        return blocked('source_family_or_protocol_not_implemented_DIAG_H_is_separate')
    request = bytes([0x22, identifier >> 8, identifier & 255]) if family == 'VCAN' else bytes([0x21, identifier])
    result['request'] = request.hex().upper()
    payload = bytes.fromhex(application_response)
    if payload[0] == 0x7F:
        if len(payload) != 3 or payload[1] != request[0]: raise ValueError('Malformed or unrelated negative reply')
        result.update(status='response_pending' if payload[2] == 0x78 else 'negative_response', negative_response_code=payload[2])
        return result
    echo = bytes([request[0] + 0x40]) + request[1:]
    if not payload.startswith(echo): raise ValueError('Reply service/identifier does not match exact selector')
    data = payload[len(echo):]
    packet_sizes = {size for size, in db.execute('SELECT size FROM can_packets WHERE system=? AND did=?', [system, identifier])}
    result['source_packet_sizes'] = sorted(packet_sizes)
    if len(packet_sizes) > 1: return blocked('ambiguous_source_packet_size')
    if packet_sizes and len(data) != next(iter(packet_sizes)):
        return blocked('source_packet_length_mismatch')
    if (len({(r[0], r[1], r[5]) for r in rows}) != 1 or
            [r[2] for r in rows] != list(range(len(rows)))):
        return blocked('ambiguous_or_noncontiguous_source_parts')
    parts, raw = [], 0
    for _, _, _, offset, mask, _ in rows:
        if type(offset) is not int or not 0 <= offset < len(data): return blocked('short_or_invalid_source_offset')
        if type(mask) is not int or not 1 <= mask <= 255: return blocked('invalid_source_mask')
        shift = (mask & -mask).bit_length() - 1
        normalized = mask >> shift
        if normalized & (normalized + 1): return blocked('noncontiguous_source_mask_requires_review')
        value = (data[offset] & mask) >> shift
        parts.append(value); raw = (raw << mask.bit_count()) | value
    result['raw'] = raw
    result['layout'] = [{'offset': r[3], 'mask': r[4]} for r in rows]
    ids = rows[0][5].split()
    if not ids: return blocked('no_converter_raw_only_not_engineering_value')
    if any(not re.fullmatch(r'[0-9]{1,10}', v) for v in ids): return blocked('invalid_source_converter_id')
    converters = []
    for cid in dict.fromkeys(map(int, ids)):
        item = db.execute("SELECT c.equation,COALESCE(u.name,'') FROM converters c LEFT JOIN units u ON u.id=c.out_unit WHERE c.id=?", [cid]).fetchone()
        if item is None: return blocked('missing_source_converter')
        converters.append((cid, *item))
    choices = ([c for c in converters if c[0] == converter_id] if converter_id is not None else
               [c for c in converters if c[2] == rows[0][1]])
    if not choices and converter_id is None and len(converters) == 1: choices = converters
    if len(choices) != 1: return blocked('explicit_converter_selection_required')
    cid, equation, unit = choices[0]
    if db.execute('SELECT COUNT(*) FROM converter_states WHERE converter=?', [cid]).fetchone()[0]:
        return blocked('state_definition_held_no_engineering_number')
    coefficients = [v for v, in db.execute('SELECT value FROM converter_coefficients WHERE converter=? ORDER BY idx', [cid])]
    points = db.execute('SELECT x,y FROM converter_map WHERE converter=? ORDER BY idx', [cid]).fetchall()
    result['conversion'] = {'id': cid, 'equation': equation, 'coefficients': coefficients, 'points': points}
    inputs = parts if equation == 2 else [raw]
    if any(v.bit_length() > 53 for v in inputs): return blocked('wide_numeric_input_requires_review')
    if unit in ('', '-1', '<no units>'): return blocked('missing_engineering_unit')
    try: value = convert(equation, coefficients, points, inputs)
    except (ValueError, OverflowError) as error: return blocked(str(error))
    result.update(status='decoded_source_candidate', decoded={'value': value, 'unit': unit})
    return result
