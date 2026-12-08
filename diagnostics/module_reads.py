"""Reviewed named module facts and supplied replies; never opens an adapter."""
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import re

from . import catalog

EVIDENCE = catalog.PACKAGE / 'module-evidence'
FUNCTIONS = catalog.PACKAGE / 'module-read-functions.json'
MODULES = ('transmission_temperature', 'ABS_ESC', 'SRS', 'body_electrical')
LIMITS = ('Separate source configurations and simulator/source replies, not installed vehicle fitment. '
          'No connection, automatic polling, session escalation, security access, fault clearing, '
          'actuator control, coding or programming. Selected values and trusted physical outcomes remain null. '
          'Physical validation comes from later consented connections/reports; one report never expands a make. '
          'Current ECU session and routed-bus access remain unverified; source commands contain no session change. '
          'A complete reply is not a complete vehicle/module inventory or a healthy verdict.')


def _json(path):
    if any(p.is_symlink() for p in (path, *path.parents)) or path.stat().st_size > 2 * 1024 * 1024:
        raise ValueError('Module source symlink/size rejected')
    return json.loads(path.read_bytes())


def checked_sources():
    review = _json(EVIDENCE / 'identity-review.json')
    paths = {}
    for name, source in review['sources'].items():
        if source['redistributed']:
            paths[source['path']] = source['sha256']
    manifest = _json(EVIDENCE / 'metrics/manifest.json')
    for name, spec in manifest['files'].items():
        rel = Path(name)
        if rel.is_absolute() or '..' in rel.parts:
            raise ValueError('Invalid module evidence path')
        paths['diagnostics/module-evidence/metrics/' + name] = spec['sha256']
    temp = review['generated_temperature_fixture']
    paths[temp['facts_path']] = temp['facts_sha256']
    for name, digest in paths.items():
        path = (EVIDENCE / name.removeprefix('diagnostics/module-evidence/')
                if name.startswith('diagnostics/module-evidence/') else catalog.PACKAGE.parent / name)
        if (Path(name).is_absolute() or '..' in Path(name).parts
                or any(p.is_symlink() for p in (path, *path.parents))
                or path.stat().st_size > 2 * 1024 * 1024
                or hashlib.sha256(path.read_bytes()).hexdigest() != digest):
            raise ValueError('Module evidence integrity failure: ' + name)
    errata = _json(EVIDENCE / 'errata.json')
    if errata.get('schema_version') != 1 or len(errata['entries']) != 3:
        raise ValueError('Unsupported module reference errata')
    for entry in errata['entries']:
        source = review['sources'][entry['source']]
        if entry['source_sha256'] != source['sha256'] or len(entry['lines']) != len(entry['claims']):
            raise ValueError('Module reference errata source mismatch')
        lines = (catalog.PACKAGE.parent / source['path']).read_text().splitlines()
        if any(claim not in lines[line - 1] for line, claim in zip(entry['lines'], entry['claims'])):
            raise ValueError('Module reference errata claim mismatch')
    return review


def normalized():
    """Independently expressed operations; no retained OEM database is distributed."""
    review = checked_sources()
    ops = []
    for row in review['identity_routes']:
        ops.append({'id': row['id'], 'module': row['card'], 'kind': 'identity',
                    'dataset': 'Honda-Civic', 'source_year': None,
                    'source_configuration': 'opendbc:' + row['source_platform'] + ':' + row['source_ECU'],
                    'request': row['request_hex'], 'positive_echo': row['positive_echo_hex'],
                    'protocols': [7, 9], 'transmit_id': row['transmit_id'], 'response_ecu': row['receive_id'],
                    'session': row['session_requirement'], 'requirements': {
                        'protocol': row['protocol_requirement'], 'generic_ELM': row['generic_ELM_status'],
                        'extra_hardware': 'Source Panda multi-bus/multiplexing route may require a compatible routed interface; direct OBD access is unestablished.',
                        'source_query_variants': row['source_query_variants'],
                        'phone_acquisition': 'not_implemented_for_this_enhanced_route'},
                    'prerequisites': [], 'layout': {'kind': 'firmware', 'data_bytes': None, 'metrics': []},
                    'source_firmware_hex': [row['source_firmware_hex']],
                    'source': {k: review['sources'][k] for k in row['sources']},
                    'fixture': {'application_response': row['simulator_application_response'], 'origin': row['response_origin']}})
    for row in review['dtc_routes']:
        ops.append({'id': row['id'], 'module': row['card'], 'kind': 'dtc',
                    'dataset': 'Honda-Accord', 'source_year': 2015,
                    'source_configuration': 'HondaSuite:accord2015:' + row['source_system'] + ':simulator',
                    'request': row['request_hex'], 'positive_echo': row['positive_echo_hex'],
                    'protocols': [row['protocol']], 'transmit_id': row['transmit_id'], 'response_ecu': row['receive_id'],
                    'session': row['session_requirement'], 'requirements': {
                        'protocol': row['protocol_name'],
                        'generic_ELM': 'Conditional 29-bit CAN500k, exact headers/filtering and ISO-TP flow control on the correct routed bus; version banner is insufficient.',
                        'extra_hardware': 'Raw CAN/J2534 or source-specific routing may be needed; source wakeup is an unconfirmed hypothesis, not an available unlock.',
                        'phone_acquisition': 'not_implemented_for_this_enhanced_route'},
                    'prerequisites': [{'request': p['request_hex'], 'outcome': p['required_outcome']}
                                      for p in row['source_discovery_predicates']],
                    'layout': {'kind': 'dtc4', 'data_bytes': None, 'metrics': []}, 'source_firmware_hex': [],
                    'source': {k: review['sources'][k] for k in row['sources']},
                    'fixture': {'application_response': row['simulator_application_response'], 'origin': row['simulator_origin'],
                                'positive_probe': row['source_simulator_role_probe_positive_hex']}})
    for row in _json(EVIDENCE / 'metrics/selected-commands.json')['recipes']:
        command = row['command']
        request = ''.join(k + v for k, v in command['cmd'].items())
        metrics = []
        for signal in command['signals']:
            if signal['id'] not in row['selected_signal_ids']:
                continue
            fmt = signal['fmt']
            if fmt.get('bix', 0) % 8 or fmt['len'] % 8 or fmt.get('blsb'):
                raise ValueError('Named module metric layout not reviewed')
            metrics.append({'id': signal['id'], 'offset': fmt.get('bix', 0) // 8,
                            'width': fmt['len'] // 8, 'signed': fmt.get('sign', False),
                            'mul': fmt.get('mul', 1), 'div': fmt.get('div', 1), 'add': fmt.get('add', 0),
                            'null_raw': [], 'unit': fmt['unit'],
                            **{k: fmt.get(k) for k in ('min', 'max', 'nullmin', 'nullmax')}})
        ops.append({'id': row['id'], 'module': row['module'], 'kind': 'metrics',
                    'dataset': row['dataset'], 'source_year': row['source_year'],
                    'source_configuration': 'OBDb:' + row['id'], 'request': request,
                    'positive_echo': f'{int(request[:2], 16) + 0x40:02X}' + request[2:],
                    'protocols': [6, 8], 'transmit_id': command['hdr'], 'response_ecu': command['rax'],
                    'session': row['session_requirement'], 'requirements': {
                        'protocol': '11-bit classic ISO15765 CAN; observed protocol6=500k or8=250k, bitrate not established by source model/year.',
                        'generic_ELM': 'Conditional exact header/filter and ISO-TP assembly on matching bitrate/bus; source response is not adapter validation.',
                        'extra_hardware': 'Gateway/routing restrictions remain unestablished; do not unlock or infer direct access.',
                        'source_command': command, 'phone_acquisition': 'not_implemented_for_this_enhanced_route'},
                    'prerequisites': [], 'layout': {'kind': 'numeric', 'data_bytes': max(m['offset'] + m['width'] for m in metrics), 'metrics': metrics},
                    'source_firmware_hex': [], 'source': {
                        'definition': _json(EVIDENCE / 'metrics' / row['dataset'] / 'provenance.json'),
                        'original_definition_sha256': row['original_definition_sha256'],
                        'fixture': row['source_fixture'], 'fixture_sha256': row['original_fixture_sha256'],
                        'reuse': 'Selected adaptation CC-BY-SA-4.0, per-dataset license and attribution retained.'}})
    route = next(r for r in ops if r['id'] == 'honda_vcan_cancvt_dtcs')
    temp = review['generated_temperature_fixture']
    op = deepcopy(route)
    op.update({'id': 'honda_vcan_cancvt_temperature', 'kind': 'metrics', 'request': temp['request_hex'],
               'positive_echo': temp['positive_echo_hex'], 'layout': {'kind': 'numeric', 'data_bytes': 36,
                   'metrics': [{'id': 'TATF', 'offset': 26, 'width': 1, 'signed': False, 'mul': 1, 'div': 1,
                                'add': -40, 'null_raw': [], 'unit': 'degC', 'min': None, 'max': None, 'nullmin': None, 'nullmax': None}]},
               'fixture': {'application_response': temp['application_response'], 'origin': temp['origin'],
                           'positive_probe': route['fixture']['positive_probe']}})
    op['source']['selected_temperature_facts'] = {'path': temp['facts_path'], 'sha256': temp['facts_sha256']}
    ops.append(op)
    return {'schema_version': 1, 'limits': LIMITS, 'operations': ops,
            'reference_errata': _json(EVIDENCE / 'errata.json')}


def definitions():
    actual = normalized()
    if _json(FUNCTIONS) != actual:
        raise ValueError('Compiled named module facts differ from reviewed source normalization')
    return actual


def cards():
    document = definitions()
    return {'status': 'source_functions_prepared_installed_support_unresolved', 'cards': [
        {'module': module, 'recipes': [r for r in document['operations'] if r['module'] == module],
         'installed_binding': None, 'selected_value': None, 'physical_validation_required_for_preparation': False,
         'remaining': ('SRS data quantities and BCM-specific reads are unprepared; gateway and meter are separate electrical modules.'
                       if module in ('SRS', 'body_electrical') else 'Source roles, exact installed fitment and live access remain separate.')}
        for module in MODULES], 'live_vehicle_connection': False, 'source_functions_sha256': hashlib.sha256(FUNCTIONS.read_bytes()).hexdigest(),
        'reference_errata': document['reference_errata'], 'limits': LIMITS}


def _hex(value):
    if not isinstance(value, str) or len(value) > 16384 or not re.fullmatch(r'(?:[0-9A-Fa-f]{2})*', value):
        raise ValueError('Expected bounded application hex without transport framing or whitespace')
    return bytes.fromhex(value)


def _proofs(recipe, supplied, protocol, tx, rx):
    if not isinstance(supplied, list) or len(supplied) > 16:
        raise ValueError('Expected at most16 explicit discovery replies')
    required = recipe['prerequisites']
    if len(supplied) != len(required):
        return False
    for predicate in required:
        if any(not isinstance(p, dict) for p in supplied):
            raise ValueError('Expected discovery evidence objects')
        matches = [p for p in supplied if p.get('request') == predicate['request']]
        if len(matches) != 1:
            return False
        proof = matches[0]
        if set(proof) != {'request', 'outcome', 'application_response', 'protocol', 'transmit_id', 'response_ecu'}:
            raise ValueError('Expected exact discovery evidence fields')
        if proof['protocol'] != protocol or type(proof['protocol']) is not int or proof['transmit_id'] != tx or proof['response_ecu'] != rx:
            return False
        raw = _hex(proof['application_response'])
        echo = bytes.fromhex('62' + predicate['request'][2:])
        positive = proof['outcome'] == 'reply' and raw.startswith(echo) and len(raw) > len(echo)
        if predicate['outcome'] == 'positive_reply' and not positive:
            return False
        if predicate['outcome'] == 'no_positive_reply':
            # Timeout/absence or an explicit refusal; malformed/pending bytes prove no variant predicate.
            absent = proof['outcome'] in ('no_data', 'timeout') and not raw
            refused = (proof['outcome'] == 'reply' and len(raw) == 3 and raw[:2] == b'\x7f\x22'
                       and raw[2] not in (0x33, 0x78, 0x7E, 0x7F))
            if not (absent or refused):
                return False
    return True


def inspect(recipe_id, protocol, transmit_id, response_ecu, session_action, application_response, outcome, prerequisites):
    document = definitions()
    matches = [r for r in document['operations'] if r['id'] == recipe_id]
    if len(matches) != 1:
        raise ValueError('Expected one exact reviewed named module recipe')
    recipe = matches[0]
    raw = _hex(application_response)
    result = {'recipe': recipe, 'raw_hex': raw.hex().upper(), 'status': None, 'selected_value': None,
              'installed_binding': None, 'trusted_physical': False, 'live_vehicle_connection': False,
              'session_verified': False, 'source_functions_sha256': hashlib.sha256(FUNCTIONS.read_bytes()).hexdigest(),
              'reference_errata': document['reference_errata'], 'limits': LIMITS}
    def held(status):
        result['status'] = status
        return result
    if type(protocol) is not int or protocol not in recipe['protocols']:
        return held('held_wrong_protocol')
    if transmit_id != recipe['transmit_id'] or response_ecu != recipe['response_ecu']:
        return held('held_wrong_address')
    if session_action != 'none':
        return held('held_session_not_reviewed')
    if outcome not in ('reply', 'no_data', 'timeout', 'gateway_restricted'):
        raise ValueError('Unknown module reply outcome')
    if outcome != 'reply':
        return held('held_conflicting_outcome' if raw else outcome)
    request = bytes.fromhex(recipe['request'])
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != request[0]:
            return held('malformed_negative_response')
        result['negative_response_code'] = raw[2]
        return held({0x78: 'pending', 0x33: 'security_restricted', 0x7E: 'session_restricted',
                     0x7F: 'session_restricted'}.get(raw[2], 'negative_response'))
    echo = bytes.fromhex(recipe['positive_echo'])
    if not raw.startswith(echo):
        return held('malformed_or_wrong_echo')
    data = raw[len(echo):]
    if not _proofs(recipe, prerequisites, protocol, transmit_id, response_ecu):
        return held('held_module_role_unresolved')
    layout = recipe['layout']
    if layout['kind'] == 'firmware':
        if not 1 <= len(data) <= 128:
            return held('malformed_identity_extent')
        result['firmware_hex'] = data.hex().upper()
        result['source_firmware_match'] = result['firmware_hex'] in recipe['source_firmware_hex']
        return held('source_firmware_example_match' if result['source_firmware_match'] else 'unknown_source_firmware')
    if layout['kind'] == 'dtc4':
        if not data or (len(data) - 1) % 4:
            return held('partial_or_malformed_dtc_records')
        mask = data[0]
        result['availability_mask'] = mask
        result['faults'] = [{'raw_identifier_hex': data[i:i+3].hex().upper(),
                            'base_code_bytes_hex': data[i:i+2].hex().upper(),
                            'failure_type': data[i+2], 'status_mask': data[i+3]}
                           for i in range(1, len(data), 4)]
        if any(r['status_mask'] & ~mask for r in result['faults']):
            return held('held_status_outside_availability_mask')
        result['complete_list_in_this_application_reply'] = True
        return held('source_dtc_reply')
    if len(data) != layout['data_bytes']:
        return held('partial_or_unreviewed_metric_extent')
    values = []
    for metric in layout['metrics']:
        start, width = metric['offset'], metric['width']
        value_raw = int.from_bytes(data[start:start + width], 'big', signed=metric['signed'])
        value = value_raw * metric['mul'] / metric['div'] + metric['add']
        null = ((metric['nullmin'] is not None and value <= metric['nullmin'])
                or (metric['nullmax'] is not None and value >= metric['nullmax']))
        outside = ((metric['min'] is not None and value < metric['min'])
                   or (metric['max'] is not None and value > metric['max']))
        values.append({'id': metric['id'], 'raw': value_raw, 'value': None if null else value,
                       'unit': metric['unit'], 'status': 'source_null' if null else 'outside_source_encoding_range' if outside else 'decoded'})
    result['numerical_candidates'] = values
    return held('source_metric_reply')


def query(operation, recipe_id=None, protocol=None, transmit_id=None, response_ecu=None, session_action=None,
          application_response=None, outcome=None, prerequisites=None):
    fields = (recipe_id, protocol, transmit_id, response_ecu, session_action, application_response, outcome, prerequisites)
    if operation == 'cards' and all(v is None for v in fields):
        return cards()
    if operation == 'decode' and all(v is not None for v in fields):
        return inspect(*fields)
    raise ValueError('Expected cards with null selectors or decode with every selector and explicit prerequisites')


def records():
    document = cards()
    for card in document['cards']:
        yield {'kind': 'named_module_function_card', 'key': 'named-module:' + card['module'],
               'scope': 'named_source_module_preparation',
               'definition': {**card, 'reference_errata': document['reference_errata'],
                              'source_functions_sha256': document['source_functions_sha256']},
               'provenance': {'id': 'named-module-functions-v1', 'scope': LIMITS}}
