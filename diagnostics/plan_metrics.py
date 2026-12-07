"""Expose exact source-year metric candidates, without opening an adapter."""
from contextlib import closing
import json
import re
import sqlite3

from . import capture_metrics, catalog, commands, decode, readiness, year_filters

SELECTION_PATH = catalog.PACKAGE / 'oem-measurement-selection.json'
LIMITS = ('An exact source-year read candidate and supplied application reply, not an installed '
          'engine/ECU/transmission binding. Source replay claims, debug/year filters, source null '
          'policies and runtime acquisition gaps remain distinct. No healthy limits, automatic '
          'poll selection, connection, active control or programming support is established.')


def card_default():
    return {'enhanced_source_year_candidate_count': 0, 'prepared_data_candidate_count': 0,
            'data_review_candidate_count': 0, 'selected_transmission_temperature': [],
            'selection_scope': 'reviewed transmission temperature IDs; other enhanced candidates remain searchable in read plans',
            'configuration_binding': 'not_established', 'physical_validation_required': False,
            'limits': LIMITS}


def inventory(root, nameplates, years):
    selection = json.loads(SELECTION_PATH.read_bytes())['nameplate_signal_ids']
    source = readiness.Sources(root)
    cards = {(n, y): card_default() for n in nameplates for y in years}
    with closing(sqlite3.connect((root / 'read-plans.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        for dataset, year, raw in db.execute('SELECT dataset,year,plan FROM plans'):
            if (dataset, year) not in cards:
                continue
            plan = json.loads(raw)
            if (plan.get('dataset'), plan.get('year')) != (dataset, year):
                raise ValueError('Read-plan row and payload scope disagree')
            if plan['definition']['dataset'] == 'SAEJ1979':
                continue
            definition = source.expected(plan['definition'])
            if definition['dataset'] != dataset:
                raise ValueError('Enhanced plan formula belongs to a different nameplate')
            checked = readiness.gates(plan, definition)
            prepared = readiness.data_preparation(checked)
            card = cards[dataset, year]
            card['enhanced_source_year_candidate_count'] += 1
            card['prepared_data_candidate_count' if prepared['ready_for_live_validation'] else 'data_review_candidate_count'] += 1
            if plan['signal_id'] not in selection.get(dataset, []):
                continue
            address = commands.capture_addressing(plan['command_id'])
            card['selected_transmission_temperature'].append({
                'selector': {k: plan[k] for k in ('dataset', 'year', 'signal_id', 'command_id')},
                'name': definition['signal'].get('name'), 'format': definition['signal']['fmt'],
                'data_preparation': prepared, 'gates': checked,
                'request': plan['read_request'],
                'possible_classic_protocols': [6, 8] if address['protocol'] == 6 else [7, 9],
                'protocol_bitrate_is_not_established_by_source_examples': True,
                'source': {**definition['provenance'], 'sha256': definition['source_sha256'], 'pointer': definition['pointer']},
                'source_year_assessment': year_filters.compact(definition['request'].get('filter'), year),
                'source_debug_assessment': readiness.debug_scope(definition['request'], year),
                'compiled_example_counts': {k: plan['evidence'][k] for k in ('passing_signal_examples', 'nonnull_passing_examples')},
                'compiled_replay_claims_reverified_here': False,
                'observed_receive_ids_in_compiled_examples': plan['evidence']['observed_receive_ids'],
                'current_driver_gaps': plan['adapter']['current_tcp_driver_transport_gaps'],
                'interpret_supplied_bytes_tool': 'diagnostic_plan_metric', 'auto_execute': False})
    for card in cards.values():
        card['selected_transmission_temperature'].sort(key=lambda r: (r['selector']['signal_id'], r['selector']['command_id']))
    return cards, source.hashes


def inspect(root, dataset, year, signal_id, command_id, protocol, transmit_id, response_ecu,
            application_response, receive_extension=None):
    if (not isinstance(dataset, str) or not re.fullmatch(r'[A-Za-z0-9_.-]{1,128}', dataset)
            or type(year) is not int or not 2000 <= year <= 2026
            or not isinstance(signal_id, str) or not 1 <= len(signal_id) <= 128
            or not isinstance(command_id, str) or not 1 <= len(command_id) <= 512):
        raise ValueError('Expected an exact bounded read-plan selector')
    with closing(sqlite3.connect((root / 'read-plans.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        rows = db.execute('SELECT plan FROM plans WHERE dataset=? AND year=? AND signal_id=? AND command_id=? LIMIT 2',
                          (dataset, year, signal_id, command_id)).fetchall()
    if len(rows) != 1:
        raise ValueError('Read-plan selector is missing or ambiguous; adjacent years are not inferred')
    plan = json.loads(rows[0][0])
    if (plan.get('dataset'), plan.get('year'), plan.get('signal_id'), plan.get('command_id')) != (dataset, year, signal_id, command_id):
        raise ValueError('Read-plan row and payload selector disagree')
    d = plan['definition']
    source = capture_metrics.definition(root, d['dataset'], d['pointer'], d['source_sha256'])
    if source != d or d['dataset'] not in (dataset, 'SAEJ1979'):
        raise ValueError('Read plan disagrees with selected original source definition')
    checked = readiness.gates(plan, source)
    prepared = readiness.data_preparation(checked)
    address = commands.capture_addressing(command_id)
    if type(protocol) is not int or protocol not in range(1, 10):
        raise ValueError('Expected explicit classic protocol 1..9')
    width = 3 if protocol in (6, 8) else 8 if protocol in (7, 9) else 6
    for identifier in (transmit_id, response_ecu):
        if not isinstance(identifier, str) or not re.fullmatch(r'[0-9A-Fa-f]{' + str(width) + '}', identifier):
            raise ValueError('Expected complete route identifiers for the supplied protocol')
        if protocol >= 6 and int(identifier, 16) > (0x7FF if width == 3 else 0x1FFFFFFF):
            raise ValueError('Route identifier exceeds the supplied CAN protocol width')
    transmit_id, response_ecu = transmit_id.upper(), response_ecu.upper()
    standard = source['dataset'] == 'SAEJ1979'
    if not standard:
        if (protocol not in ([6, 8] if address['protocol'] == 6 else [7, 9])
                or transmit_id != address['transmit_id']
                or address['receive_id'] is not None and response_ecu != address['receive_id']):
            raise ValueError('Supplied route differs from the explicit source route')
    if receive_extension != address.get('receive_extension') or receive_extension is not None and type(receive_extension) is not int:
        raise ValueError('Supplied receive extension differs from source')
    if standard and (receive_extension is not None or 'eax' in source['request']):
        raise ValueError('Standard formula extension requires review')
    if (not isinstance(application_response, str) or not 2 <= len(application_response) <= 8190
            or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}\s*)+', application_response)):
        raise ValueError('Expected bounded application bytes without adapter, header, CRC or ISO-TP framing')
    raw = bytes.fromhex(application_response)
    request = bytes.fromhex(address['request'])
    if request[0] not in (1, 0x21, 0x22):
        raise ValueError('Selected service is outside reviewed signal binding')
    result = {'selector': {k: plan[k] for k in ('dataset', 'year', 'signal_id', 'command_id')},
              'status': 'source_candidate', 'decoded': None, 'protocol': protocol,
              'transmit_id': transmit_id, 'response_ecu': response_ecu, 'receive_extension': receive_extension,
              'application_response_hex': raw.hex().upper(), 'definition': source,
              'gates': checked, 'data_preparation': prepared,
              'source_integrity_verified': True, 'compiled_replay_claims_reverified_here': False,
              'source_year_assessment': year_filters.evaluate(source['request'].get('filter'), year),
              'source_debug_assessment': readiness.debug_scope(source['request'], year),
              'address_status': 'standard_formula_addresses_are_not_vehicle_binding' if standard else
                                'explicit_source_route_compared' if address['receive_id'] else 'source_has_no_exact_response_route',
              'observation_origin': 'supplied_unverified', 'healthy_assessment': None,
              'metric_configuration_binding': 'not_established', 'vehicle_verified': False,
              'live_vehicle_connection': False, 'programming_supported': False, 'limits': LIMITS}
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != request[0]:
            raise ValueError('Malformed or mismatched negative response')
        return dict(result, status='response_pending' if raw[2] == 0x78 else 'negative_response', negative_response_code=f'{raw[2]:02X}')
    echo = bytes([request[0] + 0x40]) + request[1:]
    if not raw.startswith(echo):
        raise ValueError('Application service/PID echo differs from selected plan')
    if not prepared['ready_for_live_validation']:
        return dict(result, status='blocked_source_data_review')
    if any(k in source['request'] for k in ('din', 'dout')) or 'transmit_extension' in address:
        return dict(result, status='blocked_runtime_context_missing')
    decoded = decode.decode_signal(source['signal'], raw[len(echo):].hex())
    return dict(result, status='decoded_source_candidate', decoded=decoded)
