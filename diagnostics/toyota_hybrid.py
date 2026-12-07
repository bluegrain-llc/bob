"""Selected BETSY NHW20 layouts, preserving unverified source/vehicle scope.

Adapted under MIT; see NOTICE-BETSY.txt and betsy-pins.json. No source project
is executed. Decoding supplied bytes opens no connection and performs no writes.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re

from . import catalog

PINS = json.loads((catalog.PACKAGE / 'betsy-pins.json').read_bytes())
PROFILE = 'betsy-nhw20-14'
POLICY = 'betsy_nhw20_14_v1'
FOLDER = Path('reader-app-references/betsy')
GEN2 = 'app/src/main/java/org/betsy/decode/Gen2Decoder.kt'
INF = 'app/src/main/java/org/betsy/decode/InfDecoder.kt'
PROTOCOL = 'docs/PROTOCOL.md'
REQUESTS = {'21CE': ('7E3', '7EB', 33), '21D0': ('7E3', '7EB', 31),
            '21CF': ('7E3', '7EB', 18), '21CED0CF': ('7E3', '7EB', 80),
            **{f'21{x:02X}': ('7E2', '7EA', 50) for x in range(0xC6, 0xCB)}}
LIMITS = ('Explicitly selected source-layout candidate only. BETSY reports a stock US 2009 Prius; '
          'its 2004..2009 scope does not bind every engine/ECU. No Gen1, Gen3, 7E2 battery '
          'or inferred 15-block/spillover decoding. INF page fields do not identify DTC ownership. '
          'No health, SOH, fault diagnosis, trusted measurement, session entry or programming verdict. '
          'Physical validation is deferred to live use and does not gate data preparation.')


def provenance(name):
    return {'repository': PINS['repository'], 'commit': PINS['commit'], 'path': name,
            'url': f"https://github.com/{PINS['repository']}/blob/{PINS['commit']}/{name}",
            'sha256': PINS['hashes'][name], 'license': 'MIT',
            'license_sha256': PINS['hashes']['LICENSE']}


def snapshot(root, full=False):
    folder = root / FOLDER
    if not folder.exists():
        if folder.is_symlink():
            raise ValueError('Invalid BETSY evidence folder')
        return False
    names = PINS['hashes'] if full else ['LICENSE', 'NOTICE', 'README.md', PROTOCOL, GEN2, INF]
    for name in names:
        path = folder / name
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 2 * 1024 * 1024):
            raise ValueError('Missing or invalid bounded BETSY evidence')
        if hashlib.sha256(path.read_bytes()).hexdigest() != PINS['hashes'][name]:
            raise ValueError('BETSY evidence integrity failure')
    return True


def fetch(root):
    for name, digest in PINS['hashes'].items():
        payload = catalog.download(f"https://raw.githubusercontent.com/{PINS['repository']}/{PINS['commit']}/{name}")
        if hashlib.sha256(payload).hexdigest() != digest:
            raise ValueError('Downloaded BETSY evidence integrity failure')
        catalog.save(root / FOLDER / name, payload)
    return {'files': len(PINS['hashes']), 'commit': PINS['commit'], 'static_only': True}


def metric_definitions():
    """Payload offsets after the 61/local-ID bytes, never ECU/ISO-TP headers."""
    rows = []
    def add(signal_id, request, offset, length, formula, unit, **extra):
        rows.append({'id': signal_id, 'request': request, 'payload_offset': offset,
                     'byte_length': length, 'byte_order': 'big', 'formula': formula,
                     'unit': unit, **extra})
    add('soc', '21CE', 0, 1, 'raw/2', '%')
    add('pack_current', '21CE', 1, 2, '(raw-32768)/100', 'A',
        sign_convention='Source: negative discharge, positive charge')
    for i in range(14):
        add(f'block_voltage_{i+1:02}', '21CE', 3 + 2*i, 2, '(raw-32768)/100', 'V')
        add(f'block_resistance_{i+1:02}', '21D0', 15 + i, 1, 'raw', 'mOhm')
    add('reported_block_count', '21D0', 0, 1, 'raw', 'count')
    for name, offset, formula, unit in [('auxiliary_voltage', 3, '(2*raw-256)/10', 'V'),
            ('charge_control_limit', 4, 'raw/2-64', 'kW'),
            ('discharge_control_limit', 5, 'raw/2-64', 'kW'),
            ('delta_soc', 6, 'raw/2', '%')]:
        add(name, '21CF', offset, 1, formula, unit,
            nonzero_measured_examples_available=False if name == 'delta_soc' else None)
    for i in range(3):
        add(f'battery_temperature_{i+1}', '21CF', 10 + 2*i, 2, '(floor(raw/10)-3276)/10', 'celsius')
    return rows


def records(root):
    if not snapshot(root, full=True):
        return
    def record(kind, key, definition, name=PROTOCOL):
        return {'kind': kind, 'scope': PROFILE, 'key': key, 'definition': definition,
                'provenance': provenance(name), 'vehicle_verified': False}
    yield record('reader_profile_reference', PROFILE,
                 {'priority_dataset': 'Toyota-Prius', 'source_tested_year': 2009,
                  'source_tested_vehicle': 'Source reports stock US-market 2009 Prius Gen2 NHW20',
                  'profile_id': PROFILE, 'policy': POLICY, 'layout_block_count': 14,
                  'source_tested_year_is_author_claim': True, 'physical_validation_required': False,
                  'auto_execute': False, 'healthy_reference': None, 'limits': LIMITS})
    yield record('reader_app_vehicle_scope_reference', PROFILE + ':scope',
                 {'vehicle_scope': {'dataset': 'Toyota-Prius', 'model_years': list(range(2004, 2010)),
                                    'market': 'US source-tested 2009; wider year scope from project README'},
                  'profile_id': PROFILE, 'status': 'source_claim_only',
                  'scope_is_not_all_ECU_metric_binding': True, 'limits': LIMITS}, 'README.md')
    for metric in metric_definitions():
        tx, rx, size = REQUESTS[metric['request']]
        yield record('toyota_hybrid_metric', PROFILE + ':' + metric['id'],
                     {'profile_id': PROFILE, 'signal': metric,
                      'read_request': {'hex': metric['request'], 'transmit_id': tx, 'receive_id': rx},
                      'required_application_bytes': size, 'block_count': 14,
                      'status': 'prepared_source_layout_candidate', 'auto_execute': False,
                      'physical_validation_required': False, 'healthy_reference': None, 'limits': LIMITS}, GEN2)
    for pid in range(0xC6, 0xCB):
        request = f'21{pid:02X}'
        yield record('toyota_hybrid_INF_field_reference', PROFILE + ':' + request,
                     {'request': request, 'transmit_id': '7E2', 'receive_id': '7EA',
                      'required_payload_bytes': 48, 'field_payload_offset': 29, 'byte_length': 2,
                      'byte_order': 'big', 'zero_means': 'no nonzero detail value in this field',
                      'DTC_ownership': None, 'healthy_reference': None, 'limits': LIMITS}, INF)
    yield record('reader_app_source_issue', PROFILE + ':gen3-origin-claims',
                 {'status': 'unresolved', 'finding': 'Gen3-labeled device captures coexist with README/protocol claims of no tested Gen3 vehicle. Capture labels do not establish fitment.',
                  'resolution': 'No Gen3 metrics or automatic Gen3 decoding imported', 'limits': LIMITS})
    for name in PINS['hashes']:
        if not name.startswith('captures/') or not name.endswith('.md'):
            continue
        text = (root / FOLDER / name).read_text()
        front = text.split('---', 2)[1] if text.startswith('---\n') else ''
        # Retain literal bounded source labels; do not upgrade origin/device or
        # directory names into independently verified vehicle identity.
        labels = {k: v.strip().strip('"')[:256] for k, v in
                  re.findall(r'^([a-z_]+):[ \t]*(.*)$', front, re.MULTILINE)}
        requests = sorted(set(re.findall(r'\b7E[023]/([0-9A-F]{2,8})\b', text)))
        dtc_labels = re.findall(r'^- (?:HV|Engine|Battery)[^\n]{0,200}', text, re.MULTILINE)[:10]
        shortfalls = []
        for declared, body in re.findall(r'ELM == ([0-9A-F]{3})(61(?:CE|C6|C7|C8|C9|CA)[0-9A-F]*)\s*$', text, re.MULTILINE):
            if len(body) < int(declared, 16)*2:
                shortfalls.append({'declared_application_bytes': int(declared, 16),
                                   'present_hex_characters': len(body)})
        yield record('reader_app_capture_reference', PROFILE + ':' + name,
                     {'source_labels': labels, 'source_path_category': name.split('/')[1],
                      'source_request_labels': requests[:32], 'source_DTC_labels': dtc_labels,
                      'independently_verified_origin': False, 'installed_ECU_identity': None,
                      'normalized_response_shortfall_count': len(shortfalls),
                      'raw_bytes_location': provenance(name)['url'], 'limits': LIMITS}, name)
        if shortfalls:
            yield record('reader_app_source_issue', PROFILE + ':short-declared-responses:' + name,
                         {'finding': 'Normalized source responses contain fewer bytes than their declared three-hex-digit ELM length',
                          'occurrence_count': len(shortfalls), 'examples': shortfalls[:4],
                          'resolution': 'Retain source bytes and exclude short responses from complete-layout replay; no padding or guessed repair',
                          'status': 'unresolved', 'limits': LIMITS}, name)


def _bytes(value):
    if (not isinstance(value, str) or not 2 <= len(value) <= 1024
            or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}\s*)+', value)):
        raise ValueError('Expected bounded, whole-byte hexadecimal application response')
    return bytes.fromhex(value)


def decode_payload(request, response_ecu, application_response, profile_id=PROFILE):
    """Pure layout interpretation; caller must explicitly choose this profile."""
    if profile_id != PROFILE or not isinstance(request, str) or request.upper() not in REQUESTS:
        raise ValueError('Unsupported Toyota profile or exact read request')
    request = request.upper()
    tx, rx, length = REQUESTS[request]
    if not isinstance(response_ecu, str) or response_ecu.upper() != rx:
        raise ValueError('Response ECU disagrees with selected source layout')
    raw = _bytes(application_response)
    result = {'profile_id': PROFILE, 'policy': POLICY, 'request': request, 'response_ecu': rx,
              'application_response_hex': raw.hex().upper(), 'measurements': [],
              'status': 'source_layout_candidate', 'observation_origin': 'supplied_unverified',
              'vehicle_fitment_verified': False, 'healthy_assessment': None,
              'decoder_implementation_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              'source': provenance(INF if request[2:4] in ('C6', 'C7', 'C8', 'C9', 'CA') else GEN2),
              'limits': LIMITS}
    if len(raw) == 3 and raw[:2] == b'\x7f\x21':
        return {**result, 'status': 'negative_response', 'negative_response_code': raw[2]}
    if not raw.startswith(bytes.fromhex('61' + request[2:4])):
        raise ValueError('Unexpected Toyota service/local-ID echo')
    if len(raw) != length:
        raise ValueError(f'Selected Toyota layout requires exactly {length} application bytes; got {len(raw)}')
    if tx == '7E2':
        field = raw[31:33]
        code = int.from_bytes(field, 'big')
        return {**result, 'detail_code': code if code else None, 'raw_detail_word': field.hex().upper(),
                'DTC_ownership': None, 'meaning': None, 'page_complete': True,
                'status': 'nonzero_detail_value' if code else 'no_nonzero_detail_value',
                'remaining_page_payload_hex': raw[2:].hex().upper()}
    if request == '21CED0CF':
        if raw[33] != 0xD0 or raw[63] != 0xCF:
            raise ValueError('Toyota combined section tag disagrees with calculated boundary')
        sections = {'21CE': raw[2:33], '21D0': raw[34:63], '21CF': raw[64:80]}
    else:
        sections = {request: raw[2:]}
    if '21D0' in sections and sections['21D0'][0] != 14:
        raise ValueError('Only the source-measured 14-block Toyota layout is supported')
    for metric in metric_definitions():
        if metric['request'] not in sections:
            continue
        data = sections[metric['request']]
        offset = metric['payload_offset']
        field = data[offset:offset + metric['byte_length']]
        word = int.from_bytes(field, 'big')
        # Deliberately closed set of reviewed arithmetic; no source expression
        # or application-provided code is executed.
        value = {'raw': lambda: word, 'raw/2': lambda: word/2,
                 '(raw-32768)/100': lambda: (word-32768)/100,
                 '(2*raw-256)/10': lambda: (2*word-256)/10,
                 'raw/2-64': lambda: word/2-64,
                 '(floor(raw/10)-3276)/10': lambda: (word//10-3276)/10}[metric['formula']]()
        result['measurements'].append({'id': metric['id'], 'value': value, 'unit': metric['unit'],
                                       'raw_hex': field.hex().upper(), 'source_request': metric['request'],
                                       'source_payload_offset': offset, 'formula': metric['formula']})
    voltages = [m['value'] for m in result['measurements'] if m['id'].startswith('block_voltage_')]
    if voltages:
        # Round to the source resolution instead of exposing float noise.
        result['derived'] = {'sum_of_block_voltages_V': round(sum(voltages), 2),
                             'block_voltage_spread_V': round(max(voltages)-min(voltages), 2),
                             'basis': 'Arithmetic of this response only; no pack-health threshold'}
    return result


def inspect(root, **arguments):
    if not snapshot(root):
        raise ValueError('Pinned BETSY evidence is unavailable; fetch it first')
    return decode_payload(**arguments)


def annotate(capture, protocol, request, transmit_id):
    """Explicit profile selection only; preserve all raw/failed ECU responses."""
    if protocol not in (6, 8) or request not in REQUESTS or transmit_id != REQUESTS[request][0]:
        raise ValueError('Selected Toyota profile requires its explicit 11-bit CAN route and exact request')
    for message in capture['messages']:
        try:
            message['toyota_hybrid_observation'] = decode_payload(request, message['ecu'], message['payload'])
        except ValueError as error:
            message['toyota_hybrid_observation'] = None
            message['toyota_hybrid_decode_issue'] = str(error)
    return capture


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    sub = parser.add_subparsers(dest='operation', required=True)
    sub.add_parser('fetch')
    read = sub.add_parser('decode')
    read.add_argument('request')
    read.add_argument('response_ecu')
    read.add_argument('application_response')
    args = vars(parser.parse_args())
    operation, root = args.pop('operation'), args.pop('root')
    print(json.dumps(fetch(root) if operation == 'fetch' else inspect(root, **args), indent=2))
