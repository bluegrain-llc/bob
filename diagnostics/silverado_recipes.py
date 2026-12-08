"""Silverado checkpoint preparation and exact-source P01/P59 read qualification.

All operations are offline. A literal source OS match is not installed fitment.
No command is transmitted, no kernel loaded and no write/control service exposed.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import xml.etree.ElementTree as ET

from . import catalog, commands, decode, elm, fixtures, gm, gm_identity, year_filters

EVIDENCE = catalog.PACKAGE / 'silverado-evidence'
REVIEW_PATH = catalog.PACKAGE / 'silverado-configuration-reviews.json'
YEARS = (2000, 2005, 2010, 2015, 2020, 2025)
DATASET = 'Chevrolet-Silverado'
LIMITS = ('Source-qualified read preparation, not installed Silverado engine/transmission/controller '
          'fitment. Exact OS/property and supplied-response evidence remain unverified claims. '
          'No automatic polling, arbitrary headers/PIDs, RAM acquisition, security, clearing or writes. '
          'Generated/source replays do not establish physical compatibility or healthy limits.')


def inputs():
    manifest = json.loads((EVIDENCE / 'manifest.json').read_bytes())
    if (manifest.get('schema_version') != 1 or manifest.get('id') != 'silverado-checkpoints-v1'
            or not 1 <= len(manifest['files']) <= 64):
        raise ValueError('Unsupported Silverado evidence manifest')
    payloads = {}
    for name, spec in manifest['files'].items():
        path = PurePosixPath(name)
        if path.is_absolute() or not path.parts or any(p in ('.', '..') for p in path.parts):
            raise ValueError('Invalid Silverado evidence path')
        target = EVIDENCE.joinpath(*path.parts)
        if any(p.is_symlink() for p in (target, *target.parents)):
            raise ValueError('Silverado evidence symlink rejected')
        size = spec['bytes']
        if type(size) is not int or not 0 < size <= 2 * 1024 * 1024:
            raise ValueError('Silverado evidence size outside bound')
        with target.open('rb') as stream:
            payload = stream.read(size + 1)
        if len(payload) != size or hashlib.sha256(payload).hexdigest() != spec['sha256']:
            raise ValueError('Silverado evidence integrity failure: ' + name)
        payloads[name] = payload
    review = json.loads(REVIEW_PATH.read_bytes())
    if review.get('id') != manifest['id'] or review.get('years') != list(YEARS):
        raise ValueError('Unsupported Silverado review')
    # Existing live/offline VPW readers are bound to these independently reviewed
    # source hashes. A new bundle cannot silently enable a changed wire layout.
    for name, expected in {**gm.REVIEWED_SOURCES, **gm_identity.PROPERTY_SOURCES}.items():
        if manifest['files']['PcmHammer/' + name]['sha256'] != expected:
            raise ValueError('Silverado VPW source differs from reviewed layout')
    return manifest, payloads, review


def source(manifest, name):
    return {'file': name, **manifest['files'][name]}


def _metrics(manifest, payloads, review):
    name = 'PcmHammer/Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml'
    row_source = source(manifest, name)
    row_source['protocol_reference'] = source(manifest, 'PcmHammer/Apps/PcmLibrary/Messages/Protocol.Logging.cs')
    rows = list(gm.compile_records(payloads[name], row_source))
    return [next(row for row in rows if row['key'] == parameter) for parameter in review['vpw_parameters']]


def _controllers(manifest, payloads):
    name = 'PcmHammer/' + gm_identity.PATH
    return [{**row, 'source': source(manifest, name)} for row in gm_identity.parse_os_cases(payloads[name])]


def _logger_rows(manifest, payloads):
    result = []
    for name in ['PcmHammer/Apps/UI/WindowsForms/PcmLogger/Parameters.RAM.xml',
                 'PcmHammer/Apps/UI/WindowsForms/PcmLogger/Parameters.12587603.xml']:
        try:
            tree = ET.fromstring(payloads[name])
        except ET.ParseError:
            result.append({'id': Path(name).stem, 'source': source(manifest, name),
                           'source_os_locations': [], 'status': 'held_source_XML_fragment_unreviewed',
                           'auto_execute': False, 'limits': 'Filename OS claim only; malformed fragment is retained, not repaired/executed. ' + LIMITS})
            continue
        for parameter in tree.findall('RamParameter'):
            result.append({'id': parameter.get('id'), 'parameter': dict(parameter.attrib),
                           'source_os_locations': [dict(x.attrib) for x in parameter.findall('Location')],
                           'conversions': [dict(x.attrib) for x in parameter.findall('Conversion')],
                           'source': source(manifest, name), 'status': 'held_no_RAM_acquisition_route',
                           'auto_execute': False, 'limits': LIMITS})
    return result


def _can_recipes(manifest, payloads, review):
    result = []
    for dataset, selected in review['obdb_signals'].items():
        name = dataset + '/default.json'
        for ci, command in enumerate(json.loads(payloads[name])['commands']):
            request = {k: v for k, v in command.items() if k != 'signals'}
            identity = commands.identity(request)
            full_width = max((s['fmt'].get('bix', 0) + s['fmt']['len'] + 7) // 8 for s in command['signals'])
            for si, signal in enumerate(command['signals']):
                if signal['id'] not in selected:
                    continue
                application_request = ''.join(k.upper() + v.upper() for k, v in command['cmd'].items())
                if not re.fullmatch(r'22[0-9A-F]{4}', application_request):
                    raise ValueError('Unsupported Silverado source command geometry')
                compact = not re.fullmatch(r'[0-9A-F]{3}', command['hdr']) or not re.fullmatch(r'[0-9A-F]{3}', command.get('rax', ''))
                result.append({'id': 'obdb:' + dataset + ':' + signal['id'], 'dataset': dataset,
                    'kind': 'CAN_source_layout', 'signal': signal, 'source_request': request,
                    'command_id': identity, 'source_pointer': f'/commands/{ci}/signals/{si}',
                    'source': source(manifest, name), 'license_source': source(manifest, dataset + '/LICENSE'),
                    'read_definition': {'protocols': [] if compact else [6, 8],
                        'transmit_selector': command['hdr'], 'receive_selector': command.get('rax'),
                        'route_status': 'held_full_extended_CAN_route_unresolved' if compact else 'explicit_11bit_source_route',
                        'request': application_request, 'positive_echo': '62' + application_request[2:],
                        'application_bytes': 3 + full_width, 'format': signal['fmt']},
                    'source_replays': [source(manifest, n) for n in payloads
                        if n.startswith(dataset + '/tests/test_cases/') and n.endswith('/commands/' + identity + '.yaml')],
                    'configuration_binding': 'unresolved', 'auto_execute': False, 'limits': LIMITS})
    return result


def _state(recipe, year):
    request = recipe['source_request']
    if year_filters.compact(request.get('filter'), year)['blocked']:
        return 'outside_source_year'
    if request.get('dbg') or ('dbgfilter' in request and not year_filters.compact(request['dbgfilter'], year)['blocked']):
        return 'held_source_debug'
    if not recipe['read_definition']['protocols']:
        return 'held_full_extended_CAN_route_unresolved'
    return 'source_layout_installed_identity_unresolved'


def _epa(payloads):
    rows = json.loads(payloads['epa-configurations.json'])
    ids = set()
    for row in rows:
        fields = row['definition']['source_fields']
        if (row['definition']['priority_dataset'] != DATASET or int(fields['year']) not in YEARS
                or fields['id'] in ids or row['key'] != 'EPA:' + fields['id']):
            raise ValueError('Invalid or duplicate Silverado EPA configuration')
        ids.add(fields['id'])
    return rows


def records():
    manifest, payloads, review = inputs()
    metrics = _metrics(manifest, payloads, review)
    controllers = _controllers(manifest, payloads)
    can = _can_recipes(manifest, payloads, review)
    provenance = {'id': review['id'], 'manifest_sha256': hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest(),
                  'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest()}
    for row in controllers:
        if row['controller_family'] in ('P01', 'P59'):
            yield {'kind': 'silverado_controller_source', 'scope': 'GM:' + row['controller_family'],
                   'key': 'silverado-controller:' + row['os_id'], 'definition': row,
                   'provenance': provenance, 'vehicle_verified': False}
    for row in metrics:
        definition = row['definition']
        yield {'kind': 'silverado_read_recipe', 'scope': 'GM:VPW:P01_P59_source_scope',
               'key': 'silverado-vpw:' + row['key'], 'definition': {
                   'kind': 'single_VPW_PID_read', 'parameter': row['key'], 'source_definition': row,
                   'selected_unit': review['vpw_parameters'][row['key']],
                   'identity_gate': 'Unique CRC-checked3C0A (or explicitly supplied3C0B only afterFFFFFFFF), exact literal P01/P59 source OS case; source OS filter must agree. No numeric-prefix inference.',
                   'protocol': 2, 'read_request': definition['read_request'],
                   'response_header_without_crc': '6CF01062' + definition['parameter']['pid'],
                   'data_bytes': definition['storage']['byte_count'],
                   'CRC': 'CRC-8/SAE-J1850 required on supplied ATH1 frames',
                   'source_controller_family': ['P01', 'P59'], 'installed_configuration_binding': 'unresolved',
                   'auto_execute': False, 'limits': LIMITS}, 'provenance': provenance, 'vehicle_verified': False}
    for recipe in can:
        yield {'kind': 'silverado_read_recipe', 'scope': recipe['dataset'],
               'key': 'silverado-can:' + recipe['id'], 'definition': recipe,
               'provenance': provenance, 'vehicle_verified': False}
    for row in _logger_rows(manifest, payloads):
        yield {'kind': 'silverado_RAM_reference', 'scope': 'GM:source_OS_RAM',
               'key': 'silverado-ram:' + row['id'] + ':' + Path(row['source']['file']).stem,
               'definition': row, 'provenance': provenance, 'vehicle_verified': False}
    epa = _epa(payloads)
    core = json.loads((catalog.PACKAGE / 'standard-core-reviews.json').read_bytes())
    for year in YEARS:
        configurations = [r for r in epa if int(r['definition']['source_fields']['year']) == year]
        key = f'silverado-checkpoint:{year}'
        recipe_refs = [{'reference': 'silverado-vpw:' + r['key'], 'status': 'conditional_exact_P01_P59_OS_gate_not_year_fitment'} for r in metrics]
        recipe_refs += [{'reference': 'silverado-can:' + r['id'], 'status': _state(r, year)} for r in can]
        checkpoint = {'dataset': DATASET, 'year': year, 'EPA_ids': [r['definition']['source_fields']['id'] for r in configurations],
                      'configuration_count': len(configurations), 'recipes': recipe_refs,
                      'identity': {'installed_controller_OS': None, 'status': 'unresolved_EPA_to_controller_join',
                          'source_P01_cases': sum(r['controller_family'] == 'P01' for r in controllers),
                          'source_P59_cases': sum(r['controller_family'] == 'P59' for r in controllers),
                          'limits': review['identity_gap']},
                      'protocol_semantics': review['protocol_limits'], 'monitor_references': review['monitors'],
                      'module_support': review['module_gaps'], 'limits': LIMITS}
        yield {'kind': 'silverado_checkpoint_preparation', 'scope': f'{DATASET}:{year}', 'key': key,
               'definition': checkpoint, 'provenance': provenance, 'vehicle_verified': False}
        for row in configurations:
            fields = row['definition']['source_fields']
            yield {'kind': 'silverado_configuration_preparation', 'scope': f'{DATASET}:{year}',
                   'key': key + ':EPA:' + fields['id'], 'definition': {
                       'dataset': DATASET, 'year': year, 'EPA_id': fields['id'], 'configuration': fields,
                       'configuration_source': row['provenance'], 'checkpoint_reference': key,
                       'installed_controller_OS': None, 'installed_engine_transmission_controller_binding': 'unresolved',
                       'standard_core': {'status': 'prepared_conditional_selected_ECU_support',
                           'requests': [r['id'] for r in core['metrics']], 'review_file': 'standard-core-reviews.json',
                           'review_sha256': hashlib.sha256((catalog.PACKAGE / 'standard-core-reviews.json').read_bytes()).hexdigest(),
                           'support_rule': 'Observe protocol/full ECU header and that same ECU support chain. Never union controllers; no-data/negative/unsupported remain distinct.'},
                       'emissions': {'stored': '03', 'pending': '07', 'permanent': '0A', 'readiness': '0101',
                           'status': 'conditional_read_only', 'limits': 'Legacy0A unreviewed; fragment/checksum completeness limits preserved. No clear or inspection verdict.'},
                       'enhanced_recipes': recipe_refs, 'module_support': review['module_gaps'],
                       'automatic_enhanced_polling': False, 'limits': LIMITS},
                   'provenance': provenance, 'vehicle_verified': False}


def query(year, epa_id=None, offset=0):
    if type(year) is not int or year not in YEARS or type(offset) is not int or not 0 <= offset <= 1000:
        raise ValueError('Expected a Silverado checkpoint and bounded offset')
    rows = list(records())
    checkpoint = next(r for r in rows if r['key'] == f'silverado-checkpoint:{year}')
    configurations = [r for r in rows if r['kind'] == 'silverado_configuration_preparation' and r['definition']['year'] == year]
    if epa_id is not None:
        if not isinstance(epa_id, str) or not re.fullmatch(r'[0-9]{1,8}', epa_id):
            raise ValueError('Expected an exact EPA row identifier')
        configurations = [r for r in configurations if r['definition']['EPA_id'] == epa_id]
        if not configurations:
            raise ValueError('EPA row is not part of this Silverado checkpoint')
    return {'checkpoint': checkpoint, 'configurations': configurations[offset:offset + 10],
            'total': len(configurations), 'next_offset': offset + 10 if offset + 10 < len(configurations) else None,
            'live_vehicle_connection': False, 'limits': LIMITS}


def card(dataset, year, configurations):
    if dataset != DATASET or year not in YEARS:
        return None
    row = query(year)['checkpoint']
    ids = set(row['definition']['EPA_ids'])
    return {'checkpoint_reference': row['key'], 'status': 'source_recipes_prepared_installed_bindings_unresolved',
            'retained_EPA_ids': sorted(ids), 'current_card_EPA_ids_match_bundle': ids == {str(r['EPA_id']) for r in configurations},
            'recipe_statuses': dict(Counter(r['status'] for r in row['definition']['recipes'])),
            'installed_controller_OS': None, 'limits': LIMITS}


def controller_read(parameter, identity_capture, metric_capture=None, fallback_capture=None, unit=None, controller_family=None, protocol=2):
    manifest, payloads, review = inputs()
    if type(protocol) is not int or protocol != 2 or parameter not in review['vpw_parameters']:
        raise ValueError('Expected observed VPW protocol2 and an exact reviewed parameter')
    if controller_family is not None and controller_family not in ('P01', 'P59'):
        raise ValueError('Expected P01/P59 source controller claim')
    if metric_capture is not None and (not isinstance(metric_capture, str) or len(metric_capture.encode()) > elm.MAX_REPLY):
        raise ValueError('Expected a bounded supplied metric capture')
    identity_result = gm_identity.decode_elm_capture(identity_capture, 'os_id')
    value = identity_result['decoded']['value'] if identity_result['status'] == 'positive_response' else None
    fallback = None
    if fallback_capture is not None:
        if value != 0xFFFFFFFF:
            raise ValueError('3C0B fallback requires unique positive3C0A=FFFFFFFF')
        fallback = gm_identity.decode_elm_capture(fallback_capture, 'engine_calibration_id')
        value = fallback['decoded']['value'] if fallback['status'] == 'positive_response' else None
    matches = [r for r in _controllers(manifest, payloads) if value not in (None, 0, 0xFFFFFFFF) and r['os_id'] == str(value)]
    result = {'status': 'unresolved_controller_identity', 'identity': identity_result, 'fallback_identity': fallback,
              'os_id': str(value) if value is not None else None, 'source_controller_matches': matches,
              'source_OS_origin': '3C0B_source_fallback_after_FFFFFFFF' if fallback is not None else '3C0A',
              'metric': None, 'uninterpreted_metric_capture': metric_capture,
              'selected_vehicle_value': None, 'installed_configuration_binding': 'unresolved',
              'live_vehicle_connection': False, 'limits': LIMITS}
    if len(matches) != 1 or matches[0]['controller_family'] not in ('P01', 'P59'):
        return result
    if controller_family is not None and matches[0]['controller_family'] != controller_family:
        return {**result, 'status': 'controller_claim_disagrees_with_exact_source_OS'}
    row = next(r for r in _metrics(manifest, payloads, review) if r['key'] == parameter)
    unit = review['vpw_parameters'][parameter] if unit is None else unit
    gm.select_conversion(row['definition'], unit)
    reference = gm.inspect_definition(row, unit, str(value))
    if reference['source_os_filter_match'] is not True:
        return result
    result.update(status='conditional_source_recipe_ready', recipe_reference='silverado-vpw:' + parameter,
                  source_definition=row, selected_unit=unit, read_request=row['definition']['read_request'])
    if metric_capture is not None:
        result.update(status='source_response_interpreted', metric=gm.decode_elm_definition(row, metric_capture, unit, str(value)),
                      uninterpreted_metric_capture=None)
    return result


def inspect_can(recipe_id, year, protocol, transmit_id, response_ecu, application_response):
    if type(year) is not int or year not in YEARS:
        raise ValueError('Expected an explicit Silverado checkpoint')
    manifest, payloads, review = inputs()
    recipes = [r for r in _can_recipes(manifest, payloads, review) if r['id'] == recipe_id]
    if len(recipes) != 1:
        raise ValueError('Expected an exact Silverado source recipe')
    recipe = recipes[0]
    definition = recipe['read_definition']
    if (type(protocol) is not int or protocol not in definition['protocols'] or transmit_id != definition['transmit_selector']
            or response_ecu != definition['receive_selector']):
        raise ValueError('Silverado source protocol/route unresolved or mismatched')
    if not isinstance(application_response, str) or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}){1,64}', application_response):
        raise ValueError('Expected bounded application bytes')
    raw = bytes.fromhex(application_response)
    result = {'recipe': recipe, 'source_state': _state(recipe, year), 'value': None, 'unit': recipe['signal']['fmt']['unit'],
              'selected_vehicle_value': None, 'installed_configuration_binding': 'unresolved', 'limits': LIMITS}
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != 0x22:
            raise ValueError('Malformed Silverado negative response')
        return {**result, 'status': 'negative_response', 'negative_response_code': f'{raw[2]:02X}'}
    if len(raw) != definition['application_bytes'] or not raw.startswith(bytes.fromhex(definition['positive_echo'])):
        raise ValueError('Wrong Silverado source echo or application length')
    interpretation = decode.decode_signal(recipe['signal'], raw[3:])
    return {**result, 'status': 'source_formula_only', 'source_interpretation': interpretation}


def audit():
    manifest, payloads, review = inputs()
    replays = []
    for recipe in _can_recipes(manifest, payloads, review):
        for file in recipe['source_replays']:
            fixture = fixtures.load_yaml(payloads[file['file']])
            if fixture['command_id'] != recipe['command_id']:
                raise ValueError('Silverado source replay identity mismatch')
            source_year = int(file['file'].split('/')[3])
            for case in fixture['test_cases']:
                if recipe['signal']['id'] not in case['expected_values']:
                    continue
                parsed = elm.parse_response(case['response'], 6, recipe['read_definition']['request'])
                if parsed['incomplete']:
                    raise ValueError('Incomplete Silverado source replay')
                values = []
                for message in parsed['messages']:
                    if message['status'] == 'positive_response':
                        if message['ecu'] != recipe['read_definition']['receive_selector']:
                            raise ValueError('Silverado source replay route mismatch')
                        raw = bytes.fromhex(message['payload'])
                        if len(raw) != recipe['read_definition']['application_bytes'] or not raw.startswith(bytes.fromhex(recipe['read_definition']['positive_echo'])):
                            raise ValueError('Silverado replay geometry mismatch')
                        values.append({'ecu': message['ecu'], 'interpretation': decode.decode_signal(recipe['signal'], raw[3:])})
                expected = case['expected_values'][recipe['signal']['id']]
                if not any(v['interpretation']['value'] is not None and abs(v['interpretation']['value'] - float(expected)) < 0.001 for v in values):
                    raise ValueError('Silverado source replay value mismatch')
                replays.append({'source_year': source_year, 'source': file, 'per_ECU_candidates': values,
                                'source_expected': expected, 'selected_vehicle_value': None})
    rows = list(records())
    return {'checkpoints': len(YEARS), 'EPA_configurations': sum(r['kind'] == 'silverado_configuration_preparation' for r in rows),
            'source_P01_P59_OS_cases': sum(r['kind'] == 'silverado_controller_source' for r in rows),
            'source_replays': replays, 'installed_engine_transmission_controller_joins': 0, 'limits': LIMITS}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=['audit', 'query'])
    parser.add_argument('--year', type=int)
    parser.add_argument('--epa-id')
    parser.add_argument('--offset', type=int, default=0)
    args = parser.parse_args()
    print(json.dumps(audit() if args.operation == 'audit' else query(args.year, args.epa_id, args.offset), indent=2))
