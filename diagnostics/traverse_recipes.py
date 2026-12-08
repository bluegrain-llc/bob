"""Traverse manufacturer facts and exact source layouts; no vehicle or adapter IO."""
import hashlib
import json
from pathlib import PurePosixPath
import re

from . import catalog, commands, decode, elm, fixtures, year_filters

EVIDENCE = catalog.PACKAGE / 'traverse-evidence'
REVIEW_PATH = catalog.PACKAGE / 'traverse-reviews.json'
YEARS = tuple(range(2009, 2027))
SNAPSHOT = '6aeabc49b783a63d7291c57e134d7436bc1e9b938188e161ed0f82a5d98ad4e3'
LIMITS = ('Source preparation only. Manufacturer RPO/group facts, EPA configurations and OBDb source-year '
          'replies are independent evidence, without an installed engine/transmission/ECU/calibration join. '
          'No selected vehicle value, automatic enhanced polling, connection, control, clear or write. '
          'No Silverado/other-GM compatibility inference. Physical reports can be collected later.')
MODULES = {
    'standard_engine': 'conditional_same_ECU_supported_PID_chain; diagnostic_core_plan/diagnostic_core_response',
    'enhanced_engine': 'reviewed_source_layouts_only_installed_binding_missing',
    'transmission': 'eight_separate_thermal_source_routes_no_installed_TCM_binding',
    'ABS_ESC': 'missing_exact_Traverse_module_recipe',
    'SRS': 'missing_exact_Traverse_module_recipe',
    'body': 'missing_exact_Traverse_module_recipe',
}
TRANSPORT = {'bus': 'classic_CAN', 'identifier_bits': 11, 'observed_protocol_required': [6, 8],
             'bitrate': 'protocol6=500kbit/s; protocol8=250kbit/s; not inferred from year',
             'adapter': 'Actual 11-bit CAN capability, explicit transmit header and complete response ECU header; ISO-TP reassembly/flow control when required. ELM version string is insufficient.',
             'supplied_response': 'Application bytes after ISO-TP reassembly; no PCI, DLC or padding. Source fcm1 is retained, not a physical adapter guarantee.'}


def inputs():
    path = EVIDENCE / 'manifest.json'
    if any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError('Traverse evidence symlink rejected')
    with path.open('rb') as stream:
        raw = stream.read(65537)
    if len(raw) > 65536:
        raise ValueError('Traverse manifest exceeds bound')
    manifest = json.loads(raw)
    if manifest.get('id') != 'traverse-preparation-v1' or manifest.get('schema_version') != 1 or not 1 <= len(manifest['files']) <= 128:
        raise ValueError('Unsupported Traverse evidence manifest')
    payloads = {}
    for name, spec in manifest['files'].items():
        relative = PurePosixPath(name)
        if relative.is_absolute() or not relative.parts or any(p in ('.', '..') for p in relative.parts):
            raise ValueError('Invalid Traverse evidence path')
        target = EVIDENCE.joinpath(*relative.parts)
        if any(p.is_symlink() for p in (target, *target.parents)):
            raise ValueError('Traverse evidence symlink rejected')
        size = spec['bytes']
        if type(size) is not int or not 0 < size <= 1024 * 1024:
            raise ValueError('Traverse evidence exceeds bound')
        with target.open('rb') as stream:
            payload = stream.read(size + 1)
        if len(payload) != size or hashlib.sha256(payload).hexdigest() != spec['sha256']:
            raise ValueError('Traverse evidence integrity failure: ' + name)
        payloads[name] = payload
    if manifest['files']['Chevrolet-Traverse/default.json']['sha256'] != SNAPSHOT:
        raise ValueError('Traverse definition differs from reviewed snapshot')
    review = json.loads(REVIEW_PATH.read_bytes())
    if review.get('id') != manifest['id'] or review.get('schema_version') != 1:
        raise ValueError('Unsupported Traverse review')
    return manifest, payloads, review


def _source(manifest, name):
    return {'file': name, **manifest['files'][name]}


def _recipes(manifest, payloads, review):
    selection = json.loads(payloads['Chevrolet-Traverse/fixture-selection.json'])
    reviewed = json.loads(payloads['replay-review.json'])
    if reviewed.get('schema_version') != 1 or reviewed.get('definition_sha256') != SNAPSHOT:
        raise ValueError('Unsupported Traverse replay review')
    for ci, command in enumerate(json.loads(payloads['Chevrolet-Traverse/default.json'])['commands']):
        request = {k: v for k, v in command.items() if k != 'signals'}
        cid = commands.identity(request)
        for si, signal in enumerate(command['signals']):
            if signal['id'] not in review['signals']:
                continue
            app = ''.join(k.upper() + v.upper() for k, v in command['cmd'].items())
            if (not re.fullmatch(r'22[0-9A-F]{4}', app)
                    or not all(re.fullmatch(r'[0-9A-F]{3}', command[k]) for k in ('hdr', 'rax'))):
                raise ValueError('Unsupported Traverse reviewed geometry')
            examples = [n for n in selection['hashes'] if n.endswith('/commands/' + cid + '.yaml')]
            qualification = reviewed['recipes']['traverse-source:' + signal['id']]
            recipe = {'id': 'traverse-source:' + signal['id'], 'signal': signal, 'source_request': request,
                'command_id': cid, 'source_pointer': f'/commands/{ci}/signals/{si}',
                'source': _source(manifest, 'Chevrolet-Traverse/default.json'),
                'attribution': json.loads(payloads['Chevrolet-Traverse/provenance.json']),
                'license': _source(manifest, 'Chevrolet-Traverse/LICENSE'),
                'request': app, 'positive_echo': '62' + app[2:],
                'transmit_id': command['hdr'], 'response_ecu': command['rax'],
                'application_bytes': 3 + max((s['fmt'].get('bix', 0) + s['fmt']['len'] + 7) // 8 for s in command['signals']),
                'source_years': sorted({int(n.split('/')[2]) for n in examples}),
                'examples': [_source(manifest, 'Chevrolet-Traverse/' + n) for n in examples],
                'quantity_hold': review['quantity_holds'].get(signal['id']), 'source_support_reports': qualification['source_support_reports'],
                'transport': TRANSPORT, 'installed_binding': None, 'auto_execute': False}
            replays = qualification['replays']
            recipe['source_years'] = sorted({r['source_year'] for r in replays if r['status'] == 'matched_exact_route_and_geometry'})
            recipe['source_replay_outcomes'] = {status: sum(r['status'] == status for r in replays) for status in sorted({r['status'] for r in replays})}
            yield recipe


def _state(recipe, year):
    request = recipe['source_request']
    if year_filters.compact(request.get('filter'), year)['blocked']:
        return 'outside_source_year_filter'
    if any(r['year'] == year and r['status'] == 'unsupported' for r in recipe['source_support_reports']):
        return 'held_source_unsupported_report'
    if request.get('dbg') or ('dbgfilter' in request and not year_filters.compact(request['dbgfilter'], year)['blocked']):
        return 'held_source_debug'
    if recipe['quantity_hold']:
        return 'held_quantity_review'
    if year not in recipe['source_years']:
        return 'missing_exact_source_year_reply'
    return 'source_year_reply_available_installed_binding_missing'


def records():
    manifest, payloads, review = inputs()
    facts = json.loads(payloads['manufacturer-facts.json'])
    epa = json.loads(payloads['epa-configurations.json'])
    recipes = list(_recipes(manifest, payloads, review))
    provenance = {'id': manifest['id'], 'manifest_sha256': hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest(),
                  'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest()}
    for fact in facts['facts']:
        yield {'kind': 'traverse_manufacturer_fact', 'key': fact['id'], 'scope': f'Chevrolet-Traverse:{fact["year"]}',
               'definition': fact, 'provenance': provenance, 'vehicle_verified': False}
    for recipe in recipes:
        yield {'kind': 'traverse_source_read_recipe', 'key': recipe['id'], 'scope': 'Chevrolet-Traverse',
               'definition': {**recipe, 'limits': LIMITS}, 'provenance': provenance, 'vehicle_verified': False}
    for year in YEARS:
        key = f'traverse-checkpoint:{year}'
        configs = [r for r in epa if int(r['definition']['source_fields']['year']) == year]
        checkpoint = {'dataset': 'Chevrolet-Traverse', 'year': year,
            'EPA_ids': [r['definition']['source_fields']['id'] for r in configs],
            'manufacturer_facts': [r for r in facts['facts'] if r['year'] == year],
            'manufacturer_gap': facts['missing_years'].get(str(year)),
            'source_recipes': [{'reference': r['id'], 'status': _state(r, year)} for r in recipes],
            'module_outcomes': MODULES, 'monitor_documents': {n: s for n, s in facts['monitor_documents'].items() if n.startswith(str(year))},
            'monitor_reading': 'DTC summaries are references, not Service06 MID/TID/limit encodings. Use diagnostic_gm_can_monitor only for its exact reviewed scope; its historical VIN-code discrepancies do not bind these RPO facts.',
            'standard_support': 'One selected ECU support-bitmap chain and matching reply; never union ECUs. 03/07/0A/0101 require selected-ECU availability. No-data is unknown, not zero faults.',
            'transport': TRANSPORT, 'installed_binding': None, 'limits': LIMITS}
        yield {'kind': 'traverse_checkpoint_preparation', 'key': key, 'scope': f'Chevrolet-Traverse:{year}',
               'definition': checkpoint, 'provenance': provenance, 'vehicle_verified': False}
        for row in configs:
            fields = row['definition']['source_fields']
            yield {'kind': 'traverse_configuration_preparation', 'key': key + ':EPA:' + fields['id'],
                'scope': f'Chevrolet-Traverse:{year}', 'definition': {'year': year, 'EPA_id': fields['id'],
                'configuration': fields, 'configuration_source': row['provenance'],
                'checkpoint_reference': key, 'manufacturer_fact_binding': None,
                'engine_transmission_controller_calibration_binding': None, 'auto_execute': False, 'limits': LIMITS},
                'provenance': provenance, 'vehicle_verified': False}


def query(year, epa_id=None, fact_id=None):
    if type(year) is not int or year not in YEARS:
        raise ValueError('Expected exact US Traverse year 2009-2026')
    rows = [r for r in records() if r['scope'] == f'Chevrolet-Traverse:{year}']
    checkpoint = next(r for r in rows if r['kind'] == 'traverse_checkpoint_preparation')
    configs = [r for r in rows if r['kind'] == 'traverse_configuration_preparation']
    facts = checkpoint['definition']['manufacturer_facts']
    if epa_id is not None:
        if not isinstance(epa_id, str) or not re.fullmatch(r'[0-9]{1,8}', epa_id):
            raise ValueError('Expected exact EPA identifier')
        configs = [r for r in configs if r['definition']['EPA_id'] == epa_id]
        if not configs:
            raise ValueError('EPA identifier does not belong to this Traverse year')
    if fact_id is not None:
        facts = [r for r in facts if r['id'] == fact_id]
        if not facts:
            raise ValueError('Manufacturer fact does not belong to this Traverse year')
    return {'checkpoint': checkpoint, 'configurations': configs, 'selected_manufacturer_facts': facts,
            'EPA_to_manufacturer_join': None, 'live_vehicle_connection': False, 'limits': LIMITS}


def inspect(recipe_id, year, protocol, transmit_id, response_ecu, application_response='', outcome='reply'):
    """Interpret a supplied reply only for a non-held, exact source-year layout."""
    if type(year) is not int or year not in YEARS or type(protocol) is not int or protocol not in (6, 8):
        raise ValueError('Expected exact Traverse year and observed 11-bit CAN protocol6/8')
    manifest, payloads, review = inputs()
    matches = [r for r in _recipes(manifest, payloads, review) if r['id'] == recipe_id]
    if len(matches) != 1:
        raise ValueError('Expected exact Traverse source recipe')
    recipe = matches[0]
    if transmit_id != recipe['transmit_id'] or response_ecu != recipe['response_ecu']:
        raise ValueError('Traverse source transmit/response ECU mismatch')
    if outcome not in ('reply', 'no_data', 'timeout', 'unsupported'):
        raise ValueError('Expected explicit read outcome')
    if not isinstance(application_response, str) or not re.fullmatch(r'(?:[A-Fa-f0-9]{2}){0,64}', application_response):
        raise ValueError('Expected bounded application bytes')
    raw = bytes.fromhex(application_response)
    if outcome != 'reply' and raw:
        raise ValueError('Non-reply outcome cannot carry application bytes')
    state = _state(recipe, year)
    result = {'recipe': recipe, 'source_state': state, 'status': outcome, 'source_interpretation': None,
              'selected_vehicle_value': None, 'installed_binding': None, 'live_vehicle_connection': False, 'limits': LIMITS}
    if outcome != 'reply':
        return result
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != 0x22:
            raise ValueError('Malformed Traverse negative response')
        return {**result, 'status': 'negative_response', 'negative_response_code': f'{raw[2]:02X}'}
    if len(raw) != recipe['application_bytes'] or not raw.startswith(bytes.fromhex(recipe['positive_echo'])):
        raise ValueError('Wrong Traverse source echo or application length')
    if state != 'source_year_reply_available_installed_binding_missing':
        return {**result, 'status': 'held_no_interpretation'}
    return {**result, 'status': 'source_formula_only', 'source_interpretation': decode.decode_signal(recipe['signal'], raw[3:])}


def card(dataset, year, configurations):
    if dataset != 'Chevrolet-Traverse' or year not in YEARS:
        return None
    checkpoint = query(year)['checkpoint']
    ids = set(checkpoint['definition']['EPA_ids'])
    return {'checkpoint_reference': checkpoint['key'], 'manufacturer_fact_ids': [r['id'] for r in checkpoint['definition']['manufacturer_facts']],
            'current_card_EPA_ids_match_bundle': ids == {str(r['EPA_id']) for r in configurations},
            'module_outcomes': MODULES, 'installed_binding': None, 'limits': LIMITS}


def _replay(recipe, payloads):
    result = []
    for source in recipe['examples']:
        fixture = fixtures.load_yaml(payloads[source['file']])
        if fixture['command_id'] != recipe['command_id']:
            raise ValueError('Traverse source replay command mismatch')
        for case_index, case in enumerate(fixture['test_cases']):
            if recipe['signal']['id'] not in case['expected_values']:
                continue
            parsed = elm.parse_response(case['response'], 6, recipe['request'])
            messages = [m for m in parsed['messages'] if m['status'] == 'positive_response' and m['ecu'] == recipe['response_ecu']]
            status, value = 'rejected_incomplete_or_ambiguous_route', None
            if not parsed['incomplete'] and len(messages) == 1:
                raw = bytes.fromhex(messages[0]['payload'])
                if len(raw) != recipe['application_bytes'] or not raw.startswith(bytes.fromhex(recipe['positive_echo'])):
                    status = 'rejected_source_geometry'
                else:
                    value = decode.decode_signal(recipe['signal'], raw[3:])['value']
                    expected = case['expected_values'][recipe['signal']['id']]
                    status = ('matched_exact_route_and_geometry' if value is not None and expected is not None and abs(value - float(expected)) < 0.001
                              else 'rejected_source_expected_value')
            result.append({'recipe': recipe['id'], 'source': source, 'case_index': case_index,
                'source_year': int(source['file'].split('/')[3]), 'status': status,
                'expected': case['expected_values'][recipe['signal']['id']], 'source_value': value,
                'ignored_other_ECU_responses': sum(m['status'] == 'positive_response' and m['ecu'] != recipe['response_ecu'] for m in parsed['messages'])})
    return result


def audit():
    """Regenerate checked runtime JSON from original YAML; PyYAML is audit-only."""
    manifest, payloads, review = inputs()
    reports = []
    selection = json.loads(payloads['Chevrolet-Traverse/fixture-selection.json'])
    for name in selection['hashes']:
        if name.endswith('/command_support.yaml'):
            report = fixtures.load_yaml(payloads['Chevrolet-Traverse/' + name])
            year = int(name.split('/')[2])
            if str(report.get('model_year')) != str(year):
                raise ValueError('Traverse support report year mismatch')
            reports.append((name, year, report))
    regenerated = {'schema_version': 1, 'definition_sha256': SNAPSHOT, 'recipes': {}}
    for recipe in _recipes(manifest, payloads, review):
        support = []
        for name, year, report in reports:
            for status in ('supported', 'unsupported'):
                for ecu, entries in report.get(status + '_commands_by_ecu', {}).items():
                    if ecu == recipe['transmit_id'] and any(entry.partition(':')[0] == recipe['command_id'] for entry in entries):
                        support.append({'year': year, 'status': status, 'source_ECU_label': ecu,
                                        'source': _source(manifest, 'Chevrolet-Traverse/' + name)})
        regenerated['recipes'][recipe['id']] = {'source_support_reports': support, 'replays': _replay(recipe, payloads)}
    if regenerated != json.loads(payloads['replay-review.json']):
        raise ValueError('Traverse checked replay review differs from original source audit')
    return {'source_replays': [r for row in regenerated['recipes'].values() for r in row['replays']],
            'installed_bindings': 0, 'limits': LIMITS}
