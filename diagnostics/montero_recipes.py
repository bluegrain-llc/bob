"""US Montero preparation and source-only MUT interpretation; never opens a bus."""
import hashlib
import json
from pathlib import PurePosixPath
import re

from . import catalog

EVIDENCE = catalog.PACKAGE / 'montero-evidence'
YEARS = tuple(range(2000, 2007))
LIMITS = ('Historical manufacturer controller facts and source-only MUT formulas. '
          'No exact Montero engine/transmission/controller-to-signal binding or enhanced read route is established. '
          'No live connection, automatic polling, programming or health verdict. '
          'Physical observations can be collected later; they do not gate preparation.')
MISSING = {name: 'no_exact_Montero_read_definition' for name in ('enhanced_engine', 'transmission', 'ABS', 'SRS', 'body')}
# Direct scalar functions in mut_log.c; composite load and unqualified units are excluded.
SCALARS = {
    'rpm': ('21', 31.25, 0, 'rpm', 'MUTRPM_ID', 'MUTRPMSCALE'),
    'battery': ('14', 0.0733, 0, 'V', 'MUTBATTERY_ID', 'MUTBATTERYSCALE'),
    'timing': ('06', 1, -20, 'degree', 'MUTTIMING_ID', 'MUTTIMINGOFFSET'),
    'injector_pulse_width': ('29', 0.256, 0, 'ms', 'MUTIPW_ID', 'MUTIPWSCALE'),
}
TRANSPORT = {
    'id': 'libmut_openport_serial_15625', 'source_protocol_name': 'MUT III',
    'source_hardware': 'FTDI OpenPort OBD-II cable, POSIX serial driver',
    'baud': 15625, 'serial_format': '8N1',
    'initialization': {'RTS': [1, 0], 'DTR': [1, 0], 'hold_ms': [1800, 500],
                       'source_probe': '21 repeated five times; last return checked'},
    'request_bytes': 1, 'response_bytes': 2, 'value_offset': 1,
    'first_reply_byte': 'Source reads but does not check it; echo and controller identity are unproven.',
    'framing': 'Raw source serial read, not ISO/KWP application bytes or CAN/ISO-TP.',
    'ELM_version_sufficient': False, 'Montero_pin_routing': None,
    'Montero_session_and_controller_binding': None,
    'limits': 'Source implementation requirements only. No vehicle initialization is performed; '
              'do not execute pin control from these facts or infer Montero support.'}


def inputs():
    manifest_path = EVIDENCE / 'manifest.json'
    if any(p.is_symlink() for p in (manifest_path, *manifest_path.parents)):
        raise ValueError('Montero evidence symlink')
    with manifest_path.open('rb') as stream:
        raw = stream.read(65537)
    if len(raw) > 65536:
        raise ValueError('Montero manifest exceeds bound')
    manifest = json.loads(raw)
    if manifest.get('id') != 'montero-preparation-v1' or manifest.get('schema_version') != 1:
        raise ValueError('Unreviewed Montero manifest')
    if not 1 <= len(manifest['files']) <= 16:
        raise ValueError('Montero evidence count exceeds bound')
    payloads = {}
    for name, spec in manifest['files'].items():
        parts = PurePosixPath(name).parts
        if not parts or PurePosixPath(name).is_absolute() or any(p in ('.', '..') for p in parts):
            raise ValueError('Invalid Montero evidence path')
        path = EVIDENCE.joinpath(*parts)
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Montero evidence symlink')
        size = spec['bytes']
        if type(size) is not int or not 0 < size <= 1024 * 1024:
            raise ValueError('Montero evidence exceeds bound')
        with path.open('rb') as stream:
            value = stream.read(size + 1)
        if len(value) != size or hashlib.sha256(value).hexdigest() != spec['sha256']:
            raise ValueError('Montero evidence integrity failure: ' + name)
        payloads[name] = value
    return manifest, payloads


def recipes():
    _, payloads = inputs()
    source = json.loads(payloads['controller-facts.json'])['sources']['libmut']
    return [{'id': 'libmut:' + name, 'request_hex': request,
             'formula': {'scale': scale, 'offset': offset, 'unit': unit},
             'source_macros': [address_macro, formula_macro], 'source': source,
             'transport': TRANSPORT, 'Montero_binding': None,
             'status': 'source_only_not_a_Montero_recipe', 'auto_execute': False}
            for name, (request, scale, offset, unit, address_macro, formula_macro) in SCALARS.items()]


def records():
    manifest, payloads = inputs()
    facts = json.loads(payloads['controller-facts.json'])
    epa = json.loads(payloads['epa-configurations.json'])
    provenance = {'id': manifest['id'], 'manifest_sha256': hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest(),
                  'sources': facts['sources']}
    for recipe in recipes():
        yield {'kind': 'montero_source_read_recipe', 'key': recipe['id'], 'scope': 'libmut_source_only',
               'definition': {**recipe, 'limits': LIMITS}, 'provenance': provenance, 'vehicle_verified': False}
    for year in YEARS:
        configs = [r for r in epa if int(r['definition']['source_fields']['year']) == year]
        controller_rows = [r for r in facts['rows'] if r['year'] == year]
        key = f'montero-checkpoint:{year}'
        definition = {'dataset': 'Mitsubishi-Montero', 'year': year,
            'EPA_ids': [r['definition']['source_fields']['id'] for r in configs],
            'manufacturer_controller_facts': controller_rows,
            'controller_fact_status': 'historical_facts_available' if controller_rows else 'no_exact_controller_source_retained',
            'identity_join': 'EPA displacement/transmission labels do not select a PCM part or ROM.',
            'aliases': {'Montero_Sport': 'separate_model', 'Pajero_Shogun': 'separate_markets_no_inheritance'},
            'standard_quantities': {'lookup': 'diagnostic_core_plan and diagnostic_core_response; native diagnostics.phone_analysis',
                'support_required': 'One selected ECU support-bitmap chain and matching response; no year-based PID support claim.'},
            'source_only_engine_formulas': [r['id'] for r in recipes()],
            'missing_modules': MISSING, 'excluded_sources': facts['excluded_sources'],
            'enhanced_read_transport': None, 'installed_binding': None, 'limits': LIMITS}
        yield {'kind': 'montero_checkpoint_preparation', 'key': key, 'scope': f'Mitsubishi-Montero:{year}',
               'definition': definition, 'provenance': provenance, 'vehicle_verified': False}
        for row in configs:
            fields = row['definition']['source_fields']
            yield {'kind': 'montero_configuration_preparation', 'key': key + ':EPA:' + fields['id'],
                'scope': f'Mitsubishi-Montero:{year}', 'definition': {'EPA_id': fields['id'], 'configuration': fields,
                'checkpoint_reference': key, 'engine_code': None, 'transmission_code': None, 'PCM_part': None,
                'ROM': None, 'read_route': None, 'status': 'exact_configuration_join_unresolved', 'limits': LIMITS},
                'provenance': row['provenance'], 'vehicle_verified': False}


def query(year, epa_id=None):
    if type(year) is not int or year not in YEARS:
        raise ValueError('Expected exact US Montero year 2000-2006')
    rows = [r for r in records() if r['scope'] == f'Mitsubishi-Montero:{year}']
    checkpoint = next(r for r in rows if r['kind'] == 'montero_checkpoint_preparation')
    configs = [r for r in rows if r['kind'] == 'montero_configuration_preparation']
    if epa_id is not None:
        if not isinstance(epa_id, str) or not re.fullmatch(r'[0-9]{1,8}', epa_id):
            raise ValueError('Expected exact EPA identifier')
        configs = [r for r in configs if r['definition']['EPA_id'] == epa_id]
        if not configs:
            raise ValueError('EPA identifier does not belong to this Montero year')
    return {'checkpoint': checkpoint, 'configurations': configs, 'limits': LIMITS}


def identify(year, market, PCM_part, engine_ROM, AT_ROM=None):
    """Match supplied labels to historical facts; never parse a wire identity or rank ROMs."""
    checkpoint = query(year)['checkpoint']['definition']
    if market not in ('US_unspecified', 'Puerto_Rico'):
        raise ValueError('Expected explicit source market; foreign aliases are separate')
    for value in (PCM_part, engine_ROM, AT_ROM):
        if value is not None and (not isinstance(value, str) or not re.fullmatch(r'[A-Z0-9]{6,8}', value)):
            raise ValueError('Expected exact uppercase source part/ROM labels')
    if PCM_part is None or engine_ROM is None:
        raise ValueError('Part and engine ROM are required')
    matches = [r for r in checkpoint['manufacturer_controller_facts']
               if r['market'] == market and r['PCM_part'] == PCM_part and r['engine_ROM'] == engine_ROM]
    if not matches:
        status = 'no_exact_source_identity_match'
    elif AT_ROM is not None and not any(r['AT_ROM'] == AT_ROM for r in matches):
        matches = []
        status = 'AT_ROM_mismatch_or_unlisted'
    else:
        status = 'historical_label_match'
    return {'status': status, 'matches': matches, 'AT_ROM_supplied': AT_ROM,
            'AT_ROM_verified': AT_ROM is not None and bool(matches),
            'observation_origin': 'supplied_unverified_labels', 'installed_binding': None,
            'signal_binding': None, 'selected_vehicle_value': None, 'limits': LIMITS}


def inspect(recipe_id, request_hex, reply_hex, controller, outcome='reply'):
    selected = [r for r in recipes() if r['id'] == recipe_id]
    if len(selected) != 1 or request_hex != selected[0]['request_hex']:
        raise ValueError('Expected exact source MUT recipe and request')
    if controller not in ('engine', 'transmission', 'ABS', 'SRS', 'body') or outcome not in ('reply', 'timeout', 'no_data'):
        raise ValueError('Expected explicit controller and response outcome')
    if not isinstance(reply_hex, str) or not re.fullmatch(r'(?:[A-Fa-f0-9]{2}){0,8}', reply_hex):
        raise ValueError('Expected bounded raw source serial bytes')
    raw = bytes.fromhex(reply_hex)
    if outcome != 'reply' and raw:
        raise ValueError('No-data/timeout outcome cannot carry reply bytes')
    result = {'status': outcome, 'value': None, 'unit': selected[0]['formula']['unit']}
    if controller != 'engine':
        result['status'] = 'wrong_controller_scope'
    elif outcome == 'reply':
        if len(raw) != 2:
            raise ValueError('Source serial response must have exactly two bytes')
        formula = selected[0]['formula']
        result.update(status='source_formula_candidate', value=raw[1] * formula['scale'] + formula['offset'])
    return {'recipe': selected[0], 'source_interpretation': result, 'reply_hex': raw.hex().upper(),
            'first_reply_byte_checked': False, 'wire_controller_identity_verified': False,
            'negative_response_layout': 'Not defined by libmut; OBD 7F replies are not MUT negatives.',
            'observation_origin': 'supplied_unverified', 'selected_vehicle_value': None,
            'Montero_binding': None, 'limits': LIMITS}


def card(dataset, year, configurations):
    if dataset != 'Mitsubishi-Montero' or year not in YEARS:
        return None
    checkpoint = query(year)['checkpoint']
    return {'checkpoint_reference': checkpoint['key'], 'status': 'historical_controller_facts_read_bindings_unresolved',
            'manufacturer_controller_fact_count': len(checkpoint['definition']['manufacturer_controller_facts']),
            'current_card_EPA_ids_match_bundle': {str(r['EPA_id']) for r in configurations} == set(checkpoint['definition']['EPA_ids']),
            'missing_modules': MISSING, 'installed_binding': None, 'limits': LIMITS}
