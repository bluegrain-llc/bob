"""Pinned Ford checkpoint preparation; source recipes are never installed fitment.

Lookup is offline and opens no adapter. ``audit`` additionally replays the small
redistributable OBDb fixture subset using the optional YAML test dependency.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re

from . import catalog, commands, decode, elm, fixtures, identity, xgauge, year_filters

EVIDENCE = catalog.PACKAGE / 'ford-evidence'
REVIEW_PATH = catalog.PACKAGE / 'ford-configuration-reviews.json'
CORE_REVIEW_PATH = catalog.PACKAGE / 'standard-core-reviews.json'
CORE_REVIEW = json.loads(CORE_REVIEW_PATH.read_bytes())
DATASETS = ('Ford-F-150', 'Ford-Explorer')
YEARS = (2000, 2005, 2010, 2015, 2020, 2025)
SELECTED = {'Ford-F-150': ('F150_TOT', 'F150_ECT'),
            'Ford-Explorer': ('EXPLORER_TOT', 'EXPLORER_ECT', 'EXPLORER_EOT_7E0')}
LIMITS = ('Preparation with exact source selectors and separate EPA configuration claims, '
          'not an installed engine/PCM/ROM-to-metric binding. Source examples and generated '
          'tests do not establish US fitment, healthy limits or physical validation. '
          'No automatic enhanced polling, clearing, control or programming.')


def inputs():
    manifest = json.loads((EVIDENCE / 'manifest.json').read_bytes())
    if manifest.get('schema_version') != 1 or manifest.get('id') != 'ford-checkpoints-v1':
        raise ValueError('Unsupported Ford evidence manifest')
    if not 1 <= len(manifest['files']) <= 100:
        raise ValueError('Ford evidence file count outside bound')
    payloads = {}
    for name, spec in manifest['files'].items():
        parts = PurePosixPath(name).parts
        if not parts or PurePosixPath(name).is_absolute() or any(p in ('.', '..') for p in parts):
            raise ValueError('Invalid Ford evidence path')
        path = EVIDENCE.joinpath(*parts)
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Ford evidence symlink rejected')
        size = spec['bytes']
        if type(size) is not int or not 0 < size <= 2 * 1024 * 1024:
            raise ValueError('Ford evidence size outside bound')
        with path.open('rb') as stream:
            payload = stream.read(size + 1)
        if len(payload) != size or hashlib.sha256(payload).hexdigest() != spec['sha256']:
            raise ValueError('Ford evidence integrity failure: ' + name)
        payloads[name] = payload
    return manifest, payloads, json.loads(REVIEW_PATH.read_bytes())


def _source(manifest, name):
    return {'file': name, **manifest['files'][name]}


def _obdb_recipes(manifest, payloads):
    review = json.loads(REVIEW_PATH.read_bytes())
    result = []
    for dataset in DATASETS:
        filename = dataset + '/default.json'
        document = json.loads(payloads[filename])
        for ci, command in enumerate(document['commands']):
            for si, signal in enumerate(command['signals']):
                if signal['id'] not in SELECTED[dataset]:
                    continue
                request = {k: v for k, v in command.items() if k != 'signals'}
                command_id = commands.identity(request)
                echoes = ''.join(service.upper() + pid.upper() for service, pid in request['cmd'].items())
                if not re.fullmatch('22[0-9A-F]{4}', echoes):
                    raise ValueError('Unreviewed Ford request geometry')
                width = (signal['fmt'].get('bix', 0) + signal['fmt']['len'] + 7) // 8
                sources = []
                for year in YEARS:
                    name = f'{dataset}/tests/test_cases/{year}/commands/{command_id}.yaml'
                    if name in payloads:
                        sources.append({'year': year, **_source(manifest, name)})
                result.append({'id': 'obdb:' + dataset + ':' + signal['id'], 'kind': 'obdb',
                    'dataset': dataset, 'signal': signal, 'request': request,
                    'command_id': command_id, 'source_pointer': f'/commands/{ci}/signals/{si}',
                    'source': _source(manifest, filename),
                    'license_source': _source(manifest, dataset + '/LICENSE'),
                    'read_definition': {'request': echoes, 'transmit_id': request['hdr'],
                        'receive_id': request.get('rax'), 'identifier_bits': 11,
                        'source_example_receive_ids': review['functional_source_receive_ids'].get('obdb:' + dataset + ':' + signal['id'], []),
                        'protocols': [6, 8], 'bitrate': None,
                        'positive_echo': '62' + echoes[2:], 'application_bytes': 3 + width,
                        'signal_data_bytes': width, 'format': signal['fmt']},
                    'source_replay_files': sources, 'configuration_binding': 'unresolved',
                    'auto_execute': False, 'limits': LIMITS})
    return result


def _vendor_recipes(review):
    result = []
    for name in review['vendor_recipes']:
        row = xgauge.recipe(name)
        definition = xgauge.fields(row)
        result.append({'id': name, 'kind': 'vendor', 'name': row['label'], 'unit': row['unit'],
            'profile': row['profile'], 'engine_scope': row['engine_scope'],
            'read_definition': definition,
            'application_bytes': (definition['application_bit_offset'] + definition['bit_length'] + 7) // 8,
            'source': xgauge.provenance(row), 'source_issue_ids': row.get('source_issue_ids', []),
            'blocked_reason': row.get('blocked_reason'), 'high_bit_hold': row.get('block_raw_msb_set', False),
            'configuration_binding': 'unresolved', 'auto_execute': False,
            'original_vendor_documents_distributed': False, 'limits': LIMITS})
    return result


def _configuration_rows(payloads):
    rows = json.loads(payloads['epa-configurations.json'])
    seen = set()
    for row in rows:
        fields = row['definition']['source_fields']
        if (row['definition']['priority_dataset'] not in DATASETS or int(fields['year']) not in YEARS
                or fields['id'] in seen or row['key'] != 'EPA:' + fields['id']):
            raise ValueError('Invalid or duplicate Ford configuration')
        seen.add(fields['id'])
    return rows


def _recipe_state(recipe, year):
    if recipe['kind'] == 'vendor':
        return 'held_source_issue' if recipe['blocked_reason'] else 'conditional_formula_binding_unresolved'
    request = recipe['request']
    year_state = year_filters.compact(request.get('filter'), year)
    if year_state['blocked']:
        return 'outside_source_year'
    if request.get('dbg') or ('dbgfilter' in request and not year_filters.compact(request['dbgfilter'], year)['blocked']):
        return 'held_source_debug'
    if not recipe['read_definition']['receive_id']:
        return 'unresolved_exact_receive_id'
    return 'replayed_source_year_binding_unresolved' if any(r['year'] == year for r in recipe['source_replay_files']) else 'source_layout_only_binding_unresolved'


def _recipe_ids(recipes, dataset, year):
    profiles = ['ford-pwm'] if year == 2000 else ['ford-pwm', 'ford-can'] if year == 2005 else ['ford-can']
    return [{'reference': 'ford-read:' + r['id'], 'status': _recipe_state(r, year)} for r in recipes
            if r.get('dataset') == dataset or r.get('profile') in profiles]


def _identity_evidence(manifest, payloads, dataset, year):
    values = identity.parse_platforms(payloads['opendbc/opendbc/car/ford/values.py'])
    firmware = identity.parse_fingerprints(payloads['opendbc/opendbc/car/ford/fingerprints.py'])
    matches = []
    for platform, data in values.items():
        if any(doc['exact_priority_label'] == dataset and year in doc['source_year_claims'] for doc in data['explicit_car_docs']):
            matches.append({'platform': platform, 'source_docs': data['explicit_car_docs'],
                'firmware': firmware.get(platform, []),
                'source': _source(manifest, 'opendbc/opendbc/car/ford/fingerprints.py'),
                'platform_source': _source(manifest, 'opendbc/opendbc/car/ford/values.py'),
                'engine_metric_binding': None})
    return {'status': 'platform_hints_only' if matches else 'no_exact_checkpoint_platform_in_snapshot',
            'installed_engine_PCM_ROM': None, 'platform_hints': matches,
            'missing': 'No source pairs these EPA engines/transmissions and an exact PCM/ROM with a selected metric. ABS/EPS/camera/radar firmware is not PCM identity.',
            'source': _source(manifest, 'opendbc/opendbc/car/ford/values.py')}


def _core_definitions(manifest, payloads):
    for name in ('default.json', 'LICENSE'):
        if manifest['files']['SAEJ1979/' + name]['sha256'] != CORE_REVIEW['sources']['obdb']['hashes'][name]:
            raise ValueError('Ford core source differs from shared standard review')
    document = json.loads(payloads['SAEJ1979/default.json'])
    if json.loads(CORE_REVIEW_PATH.read_bytes()) != CORE_REVIEW:
        raise ValueError('Shared standard review changed; reload Ford preparation')
    definitions = []
    for row in CORE_REVIEW['metrics']:
        ci, si = map(int, re.fullmatch(r'/commands/(\d+)/signals/(\d+)', row['pointer']).groups())
        command = document['commands'][ci]
        signal = command['signals'][si]
        if (command['cmd'] != {'01': row['id'][2:]} or signal['id'] != row['signal_id']
                or signal['fmt'].get('bix', 0) != 0 or signal['fmt']['len'] != 8 * row['byte_width']):
            raise ValueError('Ford core selector/geometry differs from shared standard review')
        maximum = max((s.get('fmt', {}).get('bix', 0) + s.get('fmt', {}).get('len', 0) + 7) // 8
                      for s in command['signals'])
        definitions.append({'reference': 'standard-core:' + row['id'], 'request': row['id'],
            'positive_echo': '41' + row['id'][2:], 'application_bytes_minimum': 2 + row['byte_width'],
            'application_bytes_maximum': 2 + maximum, 'signal_bytes': row['byte_width'],
            'remaining_source_bytes': 'Retained separately; not decoded as the selected signal.',
            'source_pointer': row['pointer'], 'source_issue_ids': row['source_issue_ids']})
    return definitions


def records():
    manifest, payloads, review = inputs()
    recipes = _obdb_recipes(manifest, payloads) + _vendor_recipes(review)
    core_definitions = _core_definitions(manifest, payloads)
    evidence_digest = hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest()
    provenance = {'id': review['id'], 'manifest_sha256': evidence_digest,
                  'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest(),
                  'limits': 'Hash-checked packaged facts; installed vehicle identity remains unverified.'}
    for recipe in recipes:
        yield {'kind': 'ford_read_recipe', 'scope': recipe.get('dataset', recipe.get('profile')),
               'key': 'ford-read:' + recipe['id'], 'definition': recipe,
               'provenance': provenance, 'vehicle_verified': False}
    epa = _configuration_rows(payloads)
    for dataset in DATASETS:
        for year in YEARS:
            configurations = [r for r in epa if r['definition']['priority_dataset'] == dataset
                              and int(r['definition']['source_fields']['year']) == year]
            key = f'ford-checkpoint:{dataset}:{year}'
            identities = _identity_evidence(manifest, payloads, dataset, year)
            recipe_ids = _recipe_ids(recipes, dataset, year)
            data = {'dataset': dataset, 'year': year, 'EPA_ids': [r['definition']['source_fields']['id'] for r in configurations],
                    'configuration_count': len(configurations), 'recipes': recipe_ids,
                    'identity': identities, 'manufacturer_document': review['manufacturer_documents'][str(year)],
                    'protocol_requirements': review['source_gaps']['protocol'],
                    'diesel_profile_exclusions': ['ford-73', 'ford-60'],
                    'diesel_exclusion_reason': review['source_gaps']['diesel'],
                    'source_gaps': review['source_gaps'], 'limits': LIMITS,
                    'additional_modules': {m: 'unresolved_no_configuration_read_recipe' for m in ['ABS_ESC', 'SRS', 'body']}}
            yield {'kind': 'ford_checkpoint_preparation', 'scope': f'{dataset}:{year}', 'key': key,
                   'definition': data, 'provenance': provenance, 'vehicle_verified': False}
            for row in configurations:
                fields = row['definition']['source_fields']
                definition = {'dataset': dataset, 'year': year, 'EPA_id': fields['id'],
                    'configuration': fields, 'configuration_source': row['provenance'],
                    'checkpoint_reference': key, 'installed_engine_PCM_ROM': None,
                    'identity_status': 'unresolved_exact_engine_PCM_ROM_join',
                    'standard_core': {'status': 'prepared_conditional_selected_ECU_support',
                        'requests': [r['id'] for r in CORE_REVIEW['metrics']],
                        'read_definitions': core_definitions,
                        'source': _source(manifest, 'SAEJ1979/default.json'),
                        'license_source': _source(manifest, 'SAEJ1979/LICENSE'),
                        'review_file': CORE_REVIEW_PATH.name,
                        'review_sha256': hashlib.sha256(CORE_REVIEW_PATH.read_bytes()).hexdigest(),
                        'source_issue_ids': sorted({i for r in CORE_REVIEW['metrics'] for i in r['source_issue_ids']}),
                        'support_rule': 'Detect protocol, retain complete ECU header and advertise each PID through that same ECU bitmap chain; no union. Missing/negative/unsupported remains explicit.'},
                    'emissions': {'stored': '03', 'pending': '07', 'permanent': '0A', 'readiness': '0101',
                        'status': 'conditional_read_only', 'limits': 'Availability remains per ECU; legacy0A unreviewed, legacy fragments not a completeness proof; no clearing/inspection verdict.'},
                    'enhanced_recipe_candidates': recipe_ids, 'automatic_enhanced_polling': False,
                    'module_support': {m: 'unresolved' for m in ['transmission_identity_DTC', 'ABS_ESC', 'SRS', 'body']},
                    'limits': LIMITS}
                yield {'kind': 'ford_configuration_preparation', 'scope': f'{dataset}:{year}',
                       'key': f'{key}:EPA:{fields["id"]}', 'definition': definition,
                       'provenance': provenance, 'vehicle_verified': False}


def query(dataset, year, epa_id=None, offset=0):
    if dataset not in DATASETS or type(year) is not int or year not in YEARS:
        raise ValueError('Expected an explicit Ford checkpoint')
    if type(offset) is not int or not 0 <= offset <= 1000:
        raise ValueError('Invalid Ford page offset')
    rows = list(records())
    checkpoint = next(r for r in rows if r['key'] == f'ford-checkpoint:{dataset}:{year}')
    configurations = [r for r in rows if r['kind'] == 'ford_configuration_preparation'
                      and r['definition']['dataset'] == dataset and r['definition']['year'] == year]
    if epa_id is not None:
        if not isinstance(epa_id, str) or not re.fullmatch(r'[0-9]{1,8}', epa_id):
            raise ValueError('Expected exact EPA row identifier')
        configurations = [r for r in configurations if r['definition']['EPA_id'] == epa_id]
        if not configurations:
            raise ValueError('EPA row does not belong to this named checkpoint')
    return {'checkpoint': checkpoint, 'configurations': configurations[offset:offset + 10],
            'total': len(configurations), 'offset': offset,
            'next_offset': offset + 10 if offset + 10 < len(configurations) else None,
            'limits': LIMITS, 'live_vehicle_connection': False}


def card(dataset, year, configurations):
    if dataset not in DATASETS or year not in YEARS:
        return None
    result = query(dataset, year)['checkpoint']
    actual = {str(r['EPA_id']) for r in configurations}
    retained = set(result['definition']['EPA_ids'])
    return {'checkpoint_reference': result['key'], 'status': 'source_recipes_prepared_configuration_bindings_unresolved',
            'retained_EPA_ids': sorted(retained), 'current_card_EPA_ids_match_bundle': actual == retained,
            'lookup': 'diagnostic_ford_configuration or native diagnostics.query references with exact checkpoint/EPA reference',
            'recipe_statuses': dict(Counter(r['status'] for r in result['definition']['recipes'])),
            'installed_engine_PCM_ROM': None, 'limits': LIMITS}


def inspect(recipe_id, protocol, transmit_id, response_ecu, application_response):
    manifest, payloads, review = inputs()
    recipes = _obdb_recipes(manifest, payloads) + _vendor_recipes(review)
    matches = [r for r in recipes if r['id'] == recipe_id]
    if len(matches) != 1:
        raise ValueError('Expected an exact reviewed Ford recipe ID')
    recipe = matches[0]
    fmt = recipe['read_definition']
    if type(protocol) is not int or protocol not in fmt['protocols'] or transmit_id != fmt['transmit_id']:
        raise ValueError('Wrong Ford source protocol or transmit selector')
    if (not isinstance(application_response, str) or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}){1,64}', application_response)
            or not isinstance(response_ecu, str)):
        raise ValueError('Expected bounded application bytes and exact response ECU')
    raw = bytes.fromhex(application_response)
    if recipe['kind'] == 'vendor':
        if raw[:1] != b'\x7f' and len(raw) != recipe['application_bytes']:
            raise ValueError('Wrong Ford vendor application length')
        result = xgauge.decode_payload(recipe_id, protocol, transmit_id, response_ecu, application_response)
    else:
        if not re.fullmatch(r'[0-9A-F]{3}', response_ecu) or (fmt['receive_id'] and response_ecu != fmt['receive_id']):
            raise ValueError('Wrong Ford source response ECU')
        if not fmt['receive_id'] and response_ecu not in fmt['source_example_receive_ids']:
            raise ValueError('Functional source recipe requires an explicitly selected source-example route')
        result = {'status': 'source_formula_candidate', 'value': None, 'unit': recipe['signal']['fmt']['unit']}
        if raw[:1] == b'\x7f':
            if len(raw) != 3 or raw[1] != 0x22:
                raise ValueError('Malformed Ford negative response')
            result.update(status='negative_response', negative_response_code=f'{raw[2]:02X}')
        else:
            if len(raw) != fmt['application_bytes'] or not raw.startswith(bytes.fromhex(fmt['positive_echo'])):
                raise ValueError('Wrong Ford echo or payload length')
            result.update(decode.decode_signal(recipe['signal'], raw[3:]))
    return {'recipe': recipe, 'source_interpretation': result, 'selected_vehicle_value': None,
            'installed_configuration_binding': 'unresolved', 'observation_origin': 'supplied_unverified',
            'live_vehicle_connection': False, 'limits': LIMITS}


def audit():
    manifest, payloads, _ = inputs()
    replayed = []
    for recipe in _obdb_recipes(manifest, payloads):
        for source in recipe['source_replay_files']:
            fixture = fixtures.load_yaml(payloads[source['file']])
            if fixture['command_id'] != recipe['command_id']:
                raise ValueError('Ford replay command identity mismatch')
            for case in fixture['test_cases']:
                if recipe['signal']['id'] not in case['expected_values']:
                    continue
                parsed = elm.parse_response(case['response'], 6, recipe['read_definition']['request'])
                if parsed['incomplete']:
                    raise ValueError('Incomplete Ford replay')
                messages = [m for m in parsed['messages'] if m['status'] == 'positive_response']
                candidates = []
                for message in messages:
                    result = inspect(recipe['id'], 6, recipe['read_definition']['transmit_id'], message['ecu'], message['payload'])
                    candidates.append({'ecu': message['ecu'], 'value': result['source_interpretation']['value']})
                expected = case['expected_values'][recipe['signal']['id']]
                matching = [c['ecu'] for c in candidates if c['value'] is not None and abs(c['value'] - float(expected)) <= 0.001]
                if not matching:
                    raise ValueError('Ford source expected-value replay mismatch')
                replayed.append({'recipe_id': recipe['id'], 'year': source['year'], 'source': source['file'],
                                 'per_ECU_candidates': candidates, 'expected': float(expected),
                                 'source_expected_matching_ECUs': matching, 'selected_vehicle_value': None})
    rows = list(records())
    return {'status': 'prepared_with_explicit_configuration_gaps', 'checkpoints': 12,
            'configurations': sum(r['kind'] == 'ford_configuration_preparation' for r in rows),
            'source_replay_cases': len(replayed), 'replays': replayed,
            'installed_engine_PCM_ROM_bindings': 0, 'percentage_target': None, 'limits': LIMITS}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=['audit', 'query'])
    parser.add_argument('--dataset', choices=DATASETS)
    parser.add_argument('--year', type=int)
    parser.add_argument('--epa-id')
    parser.add_argument('--offset', type=int, default=0)
    args = parser.parse_args()
    print(json.dumps(audit() if args.operation == 'audit' else query(args.dataset, args.year, args.epa_id, args.offset), indent=2))
