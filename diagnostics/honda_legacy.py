"""Selected proprietary Honda source facts; no ELM transport or upstream execution."""
import argparse
import csv
from decimal import Decimal, localcontext
import hashlib
import io
import json
from pathlib import Path
import re

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'honda-legacy-reviews.json'
VARIANTS = ('source_obd1', 'source_obd2')


def _sha(data):
    return hashlib.sha256(data).hexdigest()


def _read(path, maximum=512 * 1024):
    if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
            or path.stat().st_size > maximum):
        raise ValueError('Missing, oversized or symlink Honda legacy evidence')
    return path.read_bytes()


def source(root):
    review_bytes = REVIEW_PATH.read_bytes()
    review = json.loads(review_bytes)
    folder = root / review['folder']
    for name, digest in review['hashes'].items():
        if _sha(_read(folder / name)) != digest:
            raise ValueError('Honda legacy evidence changed: ' + name)
    metadata = json.loads(_read(folder / 'metadata.json'))
    if any(metadata.get(k) != review[k] for k in ('repository', 'commit', 'hashes')):
        raise ValueError('Honda legacy provenance does not match reviewed snapshot')
    tree = json.loads(_read(folder / 'tree.json'))
    if (tree.get('sha') != review['commit'] or tree.get('truncated') is not False
            or any(x.get('path', '').rsplit('/', 1)[-1].lower().startswith(('license', 'copying'))
                   for x in tree['tree'])):
        raise ValueError('Honda source tree no longer matches inspected license inventory')
    if (review['framing'] != {'baud': 9600, 'request_bytes': 5, 'read_command': 32,
            'request_length_field': 5, 'allowed_rows': [0, 16, 32, 48], 'data_bytes': 16,
            'reply_header': 0, 'reply_length': 19, 'checksum': 'sum_all_bytes_mod256_is_zero',
            'reply_echoes_row': False} or len(review['metrics']) != 17
            or len({m['id'] for m in review['metrics']}) != 17):
        raise ValueError('Unreviewed Honda framing or metric inventory')
    for metric in review['metrics']:
        if (metric['row'] not in review['framing']['allowed_rows'] or metric['width'] not in (1, 2)
                or not 0 <= metric['data_offset'] <= 16 - metric['width']
                or metric['rpm_variant'] not in (None, *VARIANTS)
                or any(i not in review['source_issues'] for i in metric['source_issues'])):
            raise ValueError('Unreviewed Honda metric layout')
    return review, folder, {'id': review['source_id'], 'repository': review['repository'],
        'commit': review['commit'], 'url': 'https://github.com/' + review['repository'] + '/tree/' + review['commit'],
        'review_sha256': _sha(review_bytes), 'source_sha256': review['hashes'], 'reuse': review['reuse']}


def fetch(root=catalog.DEFAULT_ROOT):
    """Reproduce only this small pinned snapshot; never replace changed evidence."""
    review = json.loads(REVIEW_PATH.read_bytes())
    folder = root / review['folder']
    for name, digest in review['hashes'].items():
        path = folder / name
        if path.exists() or path.is_symlink():
            data = _read(path)
        else:
            url = (f'https://api.github.com/repos/{review["repository"]}/git/trees/{review["commit"]}?recursive=1'
                   if name == 'tree.json' else
                   f'https://raw.githubusercontent.com/{review["repository"]}/{review["commit"]}/{name}')
            data = catalog.download(url)
        if _sha(data) != digest:
            raise ValueError('Pinned Honda legacy evidence mismatch: ' + name)
        if not path.exists():
            catalog.save(path, data)
    metadata = {k: review[k] for k in ('repository', 'commit', 'hashes', 'reuse')}
    path = folder / 'metadata.json'
    if path.exists() or path.is_symlink():
        if json.loads(_read(path)) != metadata:
            raise ValueError('Existing Honda legacy provenance changed')
    else:
        catalog.save(path, metadata)
    return inventory(root)


def _bits(folder):
    rows = list(csv.DictReader(io.StringIO(_read(folder / 'torque/HOBD.csv').decode('utf-8'))))
    if len(rows) != 18:
        raise ValueError('Honda emulator bit inventory changed')
    result = []
    for row in rows:
        match = re.fullmatch(r'\{B:([0-7])\}', row['Equation'])
        command = row['ModeAndPID']
        if (not re.fullmatch(r'210[89A-F]', command) or not match
                or row['Min Value'] != '0' or row['Max Value'] != '1' or row['Header']):
            raise ValueError('Unreviewed Honda emulator bit mapping')
        # The custom response is60,address,value. CSV B selects the second
        # data byte after60; this is an emulator protocol, not Honda service21.
        result.append({'id': row['ShortName'], 'emulator_request': command,
                       'emulator_positive_prefix': '60' + command[2:], 'value_bit': int(match[1]),
                       'source_unit': row['Units'] or None, 'selected_vehicle_sensor_mapping': False,
                       'source_issue': 'emulator_bit_mappings_disagree'})
    return result


def inventory(root):
    review, folder, provenance = source(root)
    return {'source_scope_claim': review['source_scope_claim'], 'primary_variant': review['primary_variant'],
        'framing': review['framing'], 'metrics': review['metrics'], 'emulator_bits': _bits(folder),
        'initialization_source_claim': review['initialization_source_claim'],
        'timing_source_claim': review['timing_source_claim'],
        'external_sensor_channels_not_OBD_measurements': review['external_sensor_channels_not_OBD_measurements'],
        'source_issues': review['source_issues'], 'source': provenance, 'limits': review['limits'],
        'model_year_engine_binding': None, 'generic_ELM_vehicle_access_established': False,
        'live_vehicle_connection': False}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder']).exists():
        return
    data = inventory(root)
    common = {'provenance': data['source'], 'vehicle_verified': False, 'scope': 'Honda:proprietary_pre2002_source_claim'}
    yield {**common, 'kind': 'honda_legacy_protocol_reference', 'key': 'honda-legacy:protocol',
           'definition': {k: v for k, v in data.items() if k not in ('source', 'metrics', 'emulator_bits', 'source_issues')}}
    for metric in data['metrics']:
        yield {**common, 'kind': 'honda_legacy_metric_reference', 'key': 'honda-legacy:' + metric['id'],
               'definition': {**metric, 'source_variant': data['primary_variant'], 'auto_execute': False,
                              'model_year_engine_binding': None, 'limits': data['limits']}}
    for bit in data['emulator_bits']:
        yield {**common, 'kind': 'honda_legacy_emulator_bit_reference', 'key': 'honda-legacy:emulator:' + bit['id'],
               'definition': {**bit, 'auto_execute': False, 'limits': data['limits']}}
    for issue, detail in data['source_issues'].items():
        yield {**common, 'kind': 'honda_legacy_source_issue', 'key': 'honda-legacy:issue:' + issue,
               'definition': {'issue': issue, 'detail': detail, 'source_candidate_is_verified_measurement': False}}


def _hex(text, maximum):
    if not isinstance(text, str) or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}){1,' + str(maximum) + r'}', text):
        raise ValueError('Expected bounded complete hex bytes without echo, spaces or framing removal')
    return bytes.fromhex(text)


def _calculate(metric, raw):
    """Independent decimal equations with explicit integer steps, not AVR emulation."""
    x = Decimal(raw)
    eq = metric['equation']
    if eq == 'identity': return x
    if eq == 'word_div4': return Decimal(raw // 4)
    if eq == 'reciprocal_1875000': return Decimal(1875000 // (raw + 1))
    if eq == 'temperature_polynomial':
        coefficients = ['155.04149', '-3.0414878', '0.03952185', '-0.00029383913',
                        '0.0000010792568', '-0.0000000015618437']
        # Source uni2 assigns the mathematical result to int; keep its truncation.
        value = sum((Decimal(c) * (x ** i if i else Decimal(1)) for i, c in enumerate(coefficients)), Decimal(0))
        return Decimal(int(value))
    if eq == 'pressure_0716_minus5': return Decimal(int(x * Decimal('0.716') - 5))
    if eq == 'minus24_div2': return Decimal(int((x - 24) / 2))
    if eq == 'div51_3': return x / Decimal('51.3')
    if eq == 'div10_45': return x / Decimal('10.45')
    if eq == 'integer_trim': return Decimal((raw // 128 - 1) * 100)
    if eq == 'word_div250': return Decimal(raw // 250)
    if eq == 'minus24_div4': return Decimal(int((x - 24) / 4))
    if eq == 'div2_55_trunc': return Decimal(int(x / Decimal('2.55')))
    if eq == 'integer_div51': return Decimal(raw // 51)
    raise ValueError('Unreviewed Honda arithmetic equation')


def inspect(root, request_hex, reply_hex, rpm_variant):
    if rpm_variant not in VARIANTS:
        raise ValueError('Select source_obd1 or source_obd2 explicitly; no vehicle-year inference')
    request, reply = _hex(request_hex, 5), _hex(reply_hex, 19)
    review, _, provenance = source(root)
    if (len(request) != 5 or request[0:2] != bytes([32, 5]) or request[2] not in (0, 16, 32, 48)
            or request[3] != 16 or sum(request) % 256):
        raise ValueError('Expected one of four reviewed read rows with valid request checksum')
    result = {'request': request.hex().upper(), 'reply': reply.hex().upper(), 'rpm_variant': rpm_variant,
        'source_variant': review['primary_variant'], 'source': provenance, 'metrics': [],
        'status': 'raw_reply_held', 'blocked_reasons': [], 'request_response_association': 'caller_claim_no_selector_echo',
        'frame_validation': 'strict_header_length_checksum_beyond_upstream_checksum_only',
        'source_issue': 'no_reply_selector_echo', 'model_year_engine_binding': None,
        'healthy_assessment': None, 'AVR_float_or_compiler_equivalence': False,
        'arithmetic_model': 'independent_decimal_source_equations_with_source_integer_steps',
        'live_vehicle_connection': False, 'auto_execute': False, 'limits': review['limits']}
    if len(reply) != 19:
        result['blocked_reasons'].append('reply_length_mismatch')
    if reply[:2] != bytes([0, 19]):
        result['blocked_reasons'].append('reply_header_or_declared_length_mismatch')
    if sum(reply) % 256:
        result['blocked_reasons'].append('reply_checksum_mismatch')
    if result['blocked_reasons']:
        return result
    data = reply[2:-1]
    for metric in review['metrics']:
        if metric['row'] != request[2] or metric['rpm_variant'] not in (None, rpm_variant):
            continue
        offset, width = metric['data_offset'], metric['width']
        raw_bytes = data[offset:offset + width]
        raw = int.from_bytes(raw_bytes, 'big')
        held = []
        if width == 2 and raw > 32767:
            held.append('avr16_signed_intermediate_overflow_not_emulated')
        if metric['equation'] == 'reciprocal_1875000' and (raw == 32767 or 1875000 // (raw + 1) > 32767):
            held.append('avr16_reciprocal_intermediate_or_result_overflow_not_emulated')
        if metric['unit'] is None:
            held.append('missing_engineering_unit')
        value = None
        if not held:
            with localcontext() as ctx:
                ctx.prec = 40
                numeric = _calculate(metric, raw)
            value = {'value_decimal': format(numeric, 'f'), 'value': float(numeric), 'unit': metric['unit']}
        result['metrics'].append({'id': metric['id'], 'raw_hex': raw_bytes.hex().upper(), 'raw_integer': raw,
            'equation': metric['equation'], 'value_candidate': value,
            'source_issues': metric['source_issues'], 'blocked_reasons': held,
            'status': 'source_numeric_candidate' if value is not None else 'raw_channel_held'})
    result['status'] = 'source_row_interpreted'
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('fetch', 'inventory'))
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command == 'fetch' else inventory(args.root), indent=2))
