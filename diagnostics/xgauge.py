"""Selected vendor numeric recipes, independently interpreted without a car.

Original copyrighted documents stay in ignored local evidence. This is rational
engineering arithmetic, not an emulator of ScanGauge integer/display behavior.
"""
import argparse
from fractions import Fraction
import hashlib
from html.parser import HTMLParser
import json
from pathlib import Path
import re

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'xgauge-reviews.json'
REVIEW = json.loads(REVIEW_PATH.read_bytes())
FOLDER = 'scangauge-references'
LIMITS = ('Explicit source-recipe interpretation of supplied application bytes. Exact US model-year, '
          'installed engine/ECU, bus speed, session needs and sensor availability remain unestablished. '
          'No healthy limits, diagnosis, connection, scan or programming action. Numeric results use '
          'rational arithmetic; device integer division, rounding and wraparound are not emulated. '
          'Physical validation is deferred to live users, not required for catalog preparation.')


class _Rows(HTMLParser):
    def __init__(self):
        super().__init__()
        self.rows, self.row, self.field, self.parts = [], None, None, []

    def handle_starttag(self, tag, attrs):
        classes = dict(attrs).get('class', '').split()
        if tag == 'ul' and 'xg_data_row' in classes:
            if self.row is not None:
                raise ValueError('Nested vendor recipe row')
            self.row = {}
        elif tag == 'li' and self.row is not None:
            self.field = next((k for k in ('txd', 'rxf', 'rxd', 'mth') if 'xg_' + k in classes), None)
            self.parts = []

    def handle_data(self, data):
        if self.field:
            self.parts.append(data)

    def handle_endtag(self, tag):
        if tag == 'li' and self.field:
            if self.field in self.row:
                raise ValueError('Duplicate vendor recipe field')
            self.row[self.field] = ''.join(self.parts).strip()
            self.field = None
        elif tag == 'ul' and self.row is not None:
            self.rows.append(self.row)
            self.row = None


def recipe(recipe_id):
    if not isinstance(recipe_id, str):
        raise ValueError('Expected explicit reviewed recipe ID')
    rows = [r for r in REVIEW['recipes'] if r['id'] == recipe_id]
    if len(rows) != 1:
        raise ValueError('No unique reviewed XGauge recipe')
    return rows[0]


def evidence(root, names):
    if json.loads(REVIEW_PATH.read_bytes()) != REVIEW:
        raise ValueError('XGauge review changed; reload before interpreting evidence')
    folder = root / FOLDER
    for name in sorted(set(names)):
        spec = REVIEW['evidence_documents'][name]
        path = folder / name
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 8 * 1024 * 1024):
            raise ValueError('Missing or invalid bounded XGauge evidence')
        if hashlib.sha256(path.read_bytes()).hexdigest() != spec['sha256']:
            raise ValueError('XGauge evidence integrity failure')
    return True


def verify_recipe(root, row):
    evidence(root, ['coding.pdf', row['evidence'], row['detail_evidence'], *row.get('additional_evidence', [])])
    expected = {k: row[k] for k in ('txd', 'rxf', 'rxd', 'mth')}
    for name in (row['evidence'], row['detail_evidence']):
        parser = _Rows()
        parser.feed((root / FOLDER / name).read_text())
        if expected not in parser.rows:
            raise ValueError('Reviewed recipe disagrees with original vendor row')


def fields(row):
    """Only reviewed simple read formats; unknown special flag behavior fails."""
    txd, rxf, rxd, mth = (row[k] for k in ('txd', 'rxf', 'rxd', 'mth'))
    optional_01 = txd.endswith('(01)')
    if optional_01:
        if row['profile'] not in ('gm-vpw', 'gm-can'):
            raise ValueError('Unreviewed optional request suffix')
        txd = txd[:-4]
    if (not re.fullmatch(r'(?:[0-9A-F]{2}){4,6}', txd)
            or not re.fullmatch(r'[0-9A-F]{12}', rxf)
            or not re.fullmatch(r'[0-9A-F]{4}', rxd)
            or not re.fullmatch(r'[0-9A-F]{8}(?:[0-9A-F]{4}|XXXX)', mth)):
        raise ValueError('Unsupported recipe encoding')
    if txd.startswith(('C410F1', '616AF1')):
        transmit, request, protocols = txd[:6], txd[6:], [1]
    elif txd.startswith(('6C10F1', '6C18F1')) and row['profile'] == 'gm-vpw':
        transmit, request, protocols = txd[:6], txd[6:], [2]
    elif txd.startswith('0') and int(txd[:4], 16) <= 0x7FF:
        transmit, request, protocols = f'{int(txd[:4], 16):03X}', txd[4:], [6, 8]
    else:
        raise ValueError('Unreviewed recipe transport')
    if not (re.fullmatch(r'01[0-9A-F]{2}', request) or re.fullmatch(r'22[0-9A-F]{4}', request)):
        raise ValueError('Recipe is not a supported read request')
    echo = bytes([int(request[:2], 16) + 0x40]) + bytes.fromhex(request[2:])
    filter_bytes = bytes.fromhex(rxf)
    if filter_bytes[0] >> 4 or filter_bytes[4] >> 4 or filter_bytes[2] >> 4 not in (0, 4, 8):
        raise ValueError('Unreviewed special/HEX/ON-OFF recipe flags')
    matches = {}
    for position, value in zip(filter_bytes[::2], filter_bytes[1::2]):
        offset = position & 15
        if offset == 0:
            if value:
                raise ValueError('Match value with no receive offset')
            continue
        offset -= 4  # one-based byte position, minus three internal header bytes
        if offset < 0 or offset >= len(echo) or offset in matches or echo[offset] != value:
            raise ValueError('Receive filter does not match request echo')
        matches[offset] = value
    if len(matches) != len(echo):
        raise ValueError('Recipe does not filter complete positive service/PID echo')
    start, width = bytes.fromhex(rxd)
    start -= 24  # vendor's three internal header bytes, not ISO-TP payload bytes
    if start < len(echo) * 8 or not 1 <= width <= 16:
        raise ValueError('Unreviewed recipe bit range')
    multiplier, divisor = int(mth[:4], 16), int(mth[4:8], 16)
    if not divisor:
        raise ValueError('Zero recipe divisor')
    if mth.endswith('XXXX') != bool(row.get('requires_boost_zero_calibration')):
        raise ValueError('Unreviewed calibration placeholder')
    add = None if mth.endswith('XXXX') else int(mth[8:], 16)
    if add is not None and add & 0x8000:
        add -= 65536
    return {'protocols': protocols, 'transmit_id': transmit, 'request': request,
            'request_variants': [request, request + '01'] if optional_01 else [request],
            'optional_01_is_not_automatically_selected_or_transmitted': optional_01,
            'positive_echo': echo.hex().upper(), 'application_bit_offset': start,
            'bit_length': width, 'bit_order': 'most_significant_first',
            'raw_signed': False, 'multiplier': multiplier, 'divisor': divisor,
            'signed_add': add, 'decimal_scale': {0: 1, 4: 100, 8: 10}[filter_bytes[2] >> 4]}


def provenance(row):
    return {'id': REVIEW['source_id'], 'provider': 'Linear Logic / ScanGauge',
            'url': row['detail_url'], 'evidence': [dict(filename=n, **REVIEW['evidence_documents'][n])
                   for n in ('coding.pdf', row['evidence'], row['detail_evidence'], *row.get('additional_evidence', []))],
            'review_file': REVIEW_PATH.name,
            'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest(),
            'reuse': 'copyrighted_reference_selected_engineering_facts_only'}


def records(root):
    if not (root / FOLDER).exists():
        return
    evidence(root, REVIEW['evidence_documents'])
    keys = set()
    for row in REVIEW['recipes']:
        if row['id'] in keys:
            raise ValueError('Duplicate reviewed recipe ID')
        keys.add(row['id'])
        verify_recipe(root, row)
        definition = dict(row, read_definition=fields(row), healthy_reference=None,
                          vehicle_fitment_verified=False, auto_execute=False,
                          physical_validation_required=False, limits=LIMITS)
        yield {'kind': 'xgauge_metric_reference', 'scope': row['profile'], 'key': row['id'],
               'definition': definition, 'provenance': provenance(row), 'vehicle_verified': False}
    for issue in REVIEW['source_issues']:
        yield {'kind': 'xgauge_source_issue', 'scope': 'selected XGauge format/source comparisons', 'key': issue['id'],
               'definition': issue, 'vehicle_verified': False,
               'provenance': {'id': REVIEW['source_id'], 'review_file': REVIEW_PATH.name,
                              'evidence': [dict(filename=n, **REVIEW['evidence_documents'][n]) for n in issue['evidence']]}}


def decode_payload(recipe_id, protocol, transmit_id, response_ecu, application_response,
                   year=None, boost_zero_psi=None):
    row = recipe(recipe_id)
    fmt = fields(row)
    if type(protocol) is not int or protocol not in fmt['protocols'] or transmit_id != fmt['transmit_id']:
        raise ValueError('Recipe requires its explicit source transport and transmit header')
    if not isinstance(response_ecu, str) or not re.fullmatch(r'[0-9A-Fa-f]{3}|[0-9A-Fa-f]{6}', response_ecu):
        raise ValueError('Expected explicit CAN response ID or complete PWM response header')
    response_ecu = response_ecu.upper()
    if protocol == 1:
        prefix = 'C411' if transmit_id == 'C410F1' else '616B'
        route_ok = len(response_ecu) == 6 and response_ecu.startswith(prefix)
    elif protocol == 2:
        # Physical GM destination/source reversal is independently checked
        # against PCM Hammer's GetPid/ParsePidReply. The old vendor coding
        # PDF's generic6C11xx table is retained as a source issue, not used.
        route_ok = response_ecu == transmit_id[:2] + transmit_id[4:6] + transmit_id[2:4]
    else:
        route_ok = (len(response_ecu) == 3 and int(response_ecu, 16) <= 0x7FF
                    and int(response_ecu, 16) & 0x7F8 == (int(transmit_id, 16) ^ 8) & 0x7F8)
    if not route_ok:
        raise ValueError('Response route rejected by vendor header rule')
    if (not isinstance(application_response, str) or not 2 <= len(application_response) <= 1024
            or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}\s*)+', application_response)):
        raise ValueError('Expected bounded whole-byte application response without transport framing')
    if year is not None and (type(year) is not int or not 2000 <= year <= 2026):
        raise ValueError('Expected explicit US model year 2000..2026')
    raw = bytes.fromhex(application_response)
    result = {'recipe_id': recipe_id, 'protocol': protocol, 'transmit_id': transmit_id,
              'response_ecu': response_ecu, 'application_response_hex': raw.hex().upper(),
              'request': fmt['request'], 'year_claim': year, 'value': None, 'unit': row['unit'],
              'source_recipe': row, 'source': provenance(row), 'read_definition': fmt,
              'status': 'source_recipe_candidate', 'warnings': row['warnings'],
              'healthy_assessment': None, 'vehicle_fitment_verified': False,
              'live_vehicle_connection': False, 'observation_origin': 'supplied_unverified',
              'limits': LIMITS}
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != int(fmt['request'][:2], 16):
            raise ValueError('Malformed or mismatched negative response')
        return dict(result, status='negative_response', negative_response_code=f'{raw[2]:02X}')
    if not raw.startswith(bytes.fromhex(fmt['positive_echo'])):
        raise ValueError('Positive response service/PID echo differs from recipe')
    end = fmt['application_bit_offset'] + fmt['bit_length']
    if len(raw) * 8 < end:
        raise ValueError('Truncated source quantity')
    raw_value = int.from_bytes(raw, 'big') >> (len(raw) * 8 - end) & ((1 << fmt['bit_length']) - 1)
    result['raw_unsigned'] = raw_value
    if row.get('blocked_reason'):
        return dict(result, status='blocked_source_review', blocked_reason=row['blocked_reason'])
    if row.get('block_raw_msb_set') and raw_value & (1 << (fmt['bit_length'] - 1)):
        return dict(result, status='blocked_signedness_source_review',
                    source_issue_ids=row.get('source_issue_ids', []))
    if row.get('minimum_source_model_year') and (year is None or year < row['minimum_source_model_year']):
        return dict(result, status='blocked_model_year_qualification', required_minimum_year=row['minimum_source_model_year'])
    add = fmt['signed_add']
    if row.get('requires_boost_zero_calibration'):
        if boost_zero_psi is None:
            return dict(result, status='requires_explicit_boost_zero_calibration')
        if type(boost_zero_psi) not in (int, float):
            raise ValueError('Expected numeric supplied boost-zero calibration')
        baseline = Fraction(str(boost_zero_psi))
        if not Fraction(108, 10) <= baseline <= 15 or (baseline * 10).denominator != 1:
            raise ValueError('Vendor baseline table requires 10.8..15.0 psi in 0.1 psi steps')
        add = -int(baseline * 10)
        result['calibration'] = {'supplied_zero_psi': boost_zero_psi, 'signed_add': add,
                                 'hex_add': f'{add & 0xFFFF:04X}', 'origin': 'supplied_unverified',
                                 'scope': 'Same selected engine key-on/engine-off baseline; altitude changes may require recalibration.'}
    elif boost_zero_psi is not None:
        raise ValueError('Calibration supplied for a recipe without that parameter')
    product = raw_value * fmt['multiplier']
    scaled = Fraction(product, fmt['divisor']) + add
    if product > 0x7FFFFFFF or not -32768 <= scaled <= 32767:
        return dict(result, status='blocked_device_integer_range_requires_review')
    value = scaled / fmt['decimal_scale']
    result.update(value=float(value), exact_rational={'numerator': value.numerator, 'denominator': value.denominator},
                  numeric_interpretation='exact_rational_no_device_rounding_or_wrap_emulation')
    return result


def inspect(root, **arguments):
    verify_recipe(root, recipe(arguments.get('recipe_id')))
    return decode_payload(**arguments)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('operation', choices=['audit', 'fetch', 'decode'])
    parser.add_argument('--arguments', help='JSON object for supplied-response interpretation')
    args = parser.parse_args()
    if args.operation == 'fetch':
        for name, spec in REVIEW['evidence_documents'].items():
            data = catalog.download(spec['url'])
            if hashlib.sha256(data).hexdigest() != spec['sha256']:
                raise ValueError('Vendor reference changed; review before updating evidence')
            catalog.save(args.root / FOLDER / name, data)
        result = {'evidence_documents': len(REVIEW['evidence_documents'])}
    elif args.operation == 'audit':
        result = list(records(args.root))
    else:
        result = inspect(args.root, **json.loads(args.arguments))
    print(json.dumps(result, indent=2, allow_nan=False))
