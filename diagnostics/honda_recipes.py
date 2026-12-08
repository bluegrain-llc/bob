"""Honda checkpoint evidence and bounded supplied-response facts; never opens a bus."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath

from . import catalog, honda_legacy, honda_suite, identity

EVIDENCE = catalog.PACKAGE / 'honda-evidence'
DATASETS = ('Honda-Civic', 'Honda-CR-V')
YEARS = (2000, 2005, 2010, 2015, 2020, 2025)
LIMITS = ('Source preparation only. Exact engine code, installed ECU/calibration, transmission code, '
          'module route and source signal binding remain unresolved per configuration. '
          'Emissions access does not establish CVT, ABS, SRS, body or hybrid access. '
          'No connection, automatic polling, health verdict or physical validation.')


def inputs():
    manifest = json.loads((EVIDENCE / 'manifest.json').read_bytes())
    if manifest.get('id') != 'honda-checkpoints-v1' or manifest.get('schema_version') != 1:
        raise ValueError('Unreviewed Honda manifest')
    payloads = {}
    if not 1 <= len(manifest['files']) <= 16:
        raise ValueError('Honda evidence count exceeds bound')
    for name, spec in manifest['files'].items():
        parts = PurePosixPath(name).parts
        if not parts or PurePosixPath(name).is_absolute() or any(x in ('.', '..') for x in parts):
            raise ValueError('Invalid Honda evidence path')
        path = EVIDENCE.joinpath(*parts)
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Honda evidence symlink')
        size = spec['bytes']
        if type(size) is not int or not 0 < size <= 2 * 1024 * 1024:
            raise ValueError('Honda evidence size exceeds bound')
        with path.open('rb') as stream:
            value = stream.read(size + 1)
        if len(value) != size or hashlib.sha256(value).hexdigest() != spec['sha256']:
            raise ValueError('Honda evidence changed: ' + name)
        payloads[name] = value
    return manifest, payloads


def recipes():
    _, payloads = inputs()
    legacy = json.loads(honda_legacy.REVIEW_PATH.read_bytes())
    suite = json.loads(honda_suite.REVIEW_PATH.read_bytes())
    result = []
    for row in legacy['framing']['allowed_rows']:
        request = bytes([32, 5, row, 16]); request += bytes([-sum(request) % 256])
        result.append({'id': 'proprietary9600:' + str(row), 'family': 'proprietary9600',
            'request_hex': request.hex().upper(), 'response': legacy['framing'],
            'metrics': [m for m in legacy['metrics'] if m['row'] == row],
            'source': {k: legacy[k] for k in ('repository', 'commit', 'hashes', 'reuse')},
            'source_issues': legacy['source_issues'], 'installed_identity_binding': None,
            'generic_ELM_vehicle_access_established': False})
    for row in json.loads(payloads['selected-suite-facts.json'])['recipes']:
        result.append({**row, 'source': {k: suite[k] for k in ('repository', 'commit', 'hashes', 'reuse')}})
    return result


def records():
    manifest, payloads = inputs()
    epa = json.loads(payloads['epa-configurations.json'])
    if len({r['key'] for r in epa}) != len(epa):
        raise ValueError('Duplicate Honda configuration')
    platforms = identity.parse_platforms(payloads['opendbc/opendbc/car/honda/values.py'])
    firmware = identity.parse_fingerprints(payloads['opendbc/opendbc/car/honda/fingerprints.py'])
    provenance = {'id': manifest['id'], 'manifest_sha256': hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest()}
    selected_recipes = recipes()
    for recipe in selected_recipes:
        yield {'kind': 'honda_read_recipe', 'key': 'honda-read:' + recipe['id'], 'scope': recipe['family'],
               'definition': {**recipe, 'auto_execute': False, 'limits': LIMITS},
               'provenance': provenance, 'vehicle_verified': False}
    for dataset in DATASETS:
        for year in YEARS:
            configurations = [r for r in epa if r['definition']['priority_dataset'] == dataset and int(r['definition']['source_fields']['year']) == year]
            hints = [{'platform': k, 'docs': v['explicit_car_docs'], 'firmware': firmware.get(k, []),
                      'source': manifest['files']['opendbc/opendbc/car/honda/fingerprints.py']}
                     for k, v in platforms.items() if any(d['exact_priority_label'] == dataset and year in d['source_year_claims'] for d in v['explicit_car_docs'])]
            key = f'honda-checkpoint:{dataset}:{year}'
            definition = {'dataset': dataset, 'year': year, 'configuration_count': len(configurations),
                'EPA_ids': [r['definition']['source_fields']['id'] for r in configurations],
                'route_requirements': json.loads(payloads['route-requirements.json']),
                'manufacturer_facts': [r for r in json.loads(payloads['manufacturer-facts.json']) if r['id'].startswith(str(year)) and ('civic' in r['id']) == (dataset == 'Honda-Civic')],
                'identity': {'installed_engine_ECU_calibration_transmission': None, 'platform_hints': hints,
                             'status': 'unresolved_exact_configuration_to_controller_to_signal_join'},
                'read_recipes': [{'reference': 'honda-read:' + r['id'], 'configuration_assignment': None}
                                 for r in selected_recipes if year == 2000 or r['family'] != 'proprietary9600'],
                'additional_modules': {m: 'no_exact_configuration_module_route_and_recipe' for m in ('ABS_ESC', 'SRS', 'body', 'hybrid_battery', 'CVT')},
                'pre2002_claim_applied_to_configuration': False, 'generic_emissions_establishes_CVT': False,
                'physical_validation_required_for_preparation': False, 'limits': LIMITS}
            yield {'kind': 'honda_checkpoint_preparation', 'key': key, 'scope': f'{dataset}:{year}',
                   'definition': definition, 'provenance': provenance, 'vehicle_verified': False}
            for row in configurations:
                f = row['definition']['source_fields']
                yield {'kind': 'honda_configuration_preparation', 'key': key + ':EPA:' + f['id'],
                    'scope': f'{dataset}:{year}', 'definition': {'dataset': dataset, 'year': year, 'EPA_id': f['id'],
                    'configuration': f, 'configuration_source': row['provenance'], 'checkpoint_reference': key,
                    'engine_code': None, 'ECU_calibration': None, 'transmission_code': None, 'enhanced_protocol_route': None,
                    'identity_status': 'unresolved', 'source_conflicts': ['Honda_2005_sedan_GX_sheet_internally_conflicts_CVT_and_4_speed_table'] if f['id'] == '21527' else [],
                    'selected_value': None, 'automatic_enhanced_polling': False, 'limits': LIMITS},
                    'provenance': provenance, 'vehicle_verified': False}


def query(dataset, year, epa_id=None, offset=0):
    if dataset not in DATASETS or type(year) is not int or year not in YEARS or type(offset) is not int or not 0 <= offset <= 1000:
        raise ValueError('Expected exact Honda checkpoint and bounded offset')
    rows = [r for r in records() if r['scope'] == f'{dataset}:{year}']
    checkpoint = next(r for r in rows if r['kind'] == 'honda_checkpoint_preparation')
    configurations = [r for r in rows if r['kind'] == 'honda_configuration_preparation']
    if epa_id is not None:
        if not isinstance(epa_id, str) or not epa_id.isascii() or not epa_id.isdecimal():
            raise ValueError('Expected exact EPA identifier')
        configurations = [r for r in configurations if r['definition']['EPA_id'] == epa_id]
        if not configurations:
            raise ValueError('EPA row does not belong to checkpoint')
    return {'checkpoint': checkpoint, 'configurations': configurations[offset:offset + 10], 'total': len(configurations),
            'next_offset': offset + 10 if offset + 10 < len(configurations) else None, 'limits': LIMITS}


def card(dataset, year, configurations):
    if dataset not in DATASETS or year not in YEARS:
        return None
    data = query(dataset, year)['checkpoint']['definition']
    return {**data, 'current_card_EPA_ids_match_bundle': set(data['EPA_ids']) == {str(r['EPA_id']) for r in configurations}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dataset', choices=DATASETS)
    parser.add_argument('year', type=int, choices=YEARS)
    args = parser.parse_args()
    print(json.dumps(query(args.dataset, args.year), indent=2))
