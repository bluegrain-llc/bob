"""Toyota checkpoint preparation with separate EPA, ECU and source-read claims.

Packaged evidence permits offline preparation. ``audit`` additionally checks the
selected facts against the separately prepared, hash-pinned OEM source database.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re

from . import catalog, identity, standard_core, toyota_catalog, toyota_legacy_read, toyota_vehicle

EVIDENCE = catalog.PACKAGE / 'toyota-checkpoint-evidence'
DATASETS = ('Toyota-Camry', 'Toyota-Corolla', 'Toyota-RAV4')
YEARS = (2000, 2005, 2010, 2015, 2020, 2025)
LIMITS = ('Exact source-read preparation and separate EPA engine/transmission and opendbc ECU identity facts. '
          'No source joins an EPA engine/engId, observed ECU firmware and Toyota source vehicle/category/entry. '
          'Source vehicle IDs are not years; VIN11 candidates are not fitment; opaque controller fields are not CAN addresses. '
          'Generated replies/support bytes are examples, not vehicle captures or verified support caches. '
          'No automatic enhanced polling, installed binding, healthy verdict, clearing, control or programming. '
          'Physical validation follows user connections and does not gate preparation.')


def inputs():
    manifest = json.loads((EVIDENCE / 'manifest.json').read_bytes())
    if manifest.get('schema_version') != 1 or manifest.get('id') != 'toyota-checkpoints-v1' or len(manifest['files']) != 6:
        raise ValueError('Unsupported Toyota checkpoint evidence manifest')
    payloads = {}
    for name, spec in manifest['files'].items():
        path = PurePosixPath(name)
        if path.is_absolute() or any(p in ('.', '..') for p in path.parts) or not path.parts:
            raise ValueError('Invalid Toyota evidence path')
        target = EVIDENCE.joinpath(*path.parts)
        size = spec['bytes']
        if (type(size) is not int or not 0 < size <= 2*1024*1024
                or any(p.is_symlink() for p in (target, *target.parents))):
            raise ValueError('Invalid Toyota evidence file')
        with target.open('rb') as stream:
            data = stream.read(size + 1)
        if len(data) != size or hashlib.sha256(data).hexdigest() != spec['sha256']:
            raise ValueError('Toyota checkpoint evidence integrity failure: ' + name)
        payloads[name] = data
    base = json.loads((catalog.PACKAGE / 'toyota-catalog-reviews.json').read_bytes())
    runtime = json.loads((catalog.PACKAGE / 'toyota-legacy-read-reviews.json').read_bytes())
    facts = json.loads(payloads['source-recipes.json'])
    if (facts['source_database_sha256'] != base['hashes'][base['database']]
            or facts['source_commit'] != base['commit']
            or facts['frame_membership_sha256'] != runtime['frame_membership_sha256']):
        raise ValueError('Toyota recipe source differs from runtime review')
    return manifest, payloads, facts


def _identity(manifest, platforms, firmware, manufacturer, dataset, year):
    matches = []
    for platform, source in platforms.items():
        docs = [d for d in source['explicit_car_docs'] if d['exact_priority_label'] == dataset and year in d['source_year_claims']]
        if docs:
            matches.append({'platform': platform, 'source_docs': docs,
                            'engine_ECU_firmware': [f for f in firmware.get(platform, []) if f['ecu'] == 'engine'],
                            'other_ECU_firmware': [f for f in firmware.get(platform, []) if f['ecu'] != 'engine'],
                            'engine_code_EPA_engId_join': None, 'Toyota_source_category_join': None})
    return {'status': 'source_platform_ECU_identifiers' if matches else 'no_exact_checkpoint_platform_in_snapshot',
            'platforms': matches, 'primary_manufacturer_engine_ECM_evidence': [r for r in manufacturer['reviews'] if r['dataset']==dataset and year in r['years']], 'source': manifest['sources']['opendbc'],
            'firmware_file_sha256': manifest['files']['opendbc/fingerprints.py']['sha256'],
            'installed_engine_ECU_binding': None,
            'limits': 'Exact literal source addresses/firmware bytes, not a translation of Toyota opaque route fields. Platform/year claims do not identify engine variant, market or installed ECU; no request is auto-executed.'}


def records():
    manifest, payloads, facts = inputs()
    epa = json.loads(payloads['epa-configurations.json'])
    manufacturer = json.loads(payloads['manufacturer-facts.json'])
    seen = set()
    platforms = identity.parse_platforms(payloads['opendbc/values.py'])
    firmware = identity.parse_fingerprints(payloads['opendbc/fingerprints.py'])
    for row in epa:
        fields = row['definition']['source_fields']
        if (row['definition']['priority_dataset'] not in DATASETS or int(fields['year']) not in YEARS
                or fields['id'] in seen or row['key'] != 'EPA:' + fields['id']):
            raise ValueError('Invalid or duplicate Toyota EPA configuration')
        seen.add(fields['id'])
    provenance = {'id': 'toyota-checkpoints-v1', 'manifest_sha256': hashlib.sha256((EVIDENCE / 'manifest.json').read_bytes()).hexdigest(),
                  'sources': manifest['sources'], 'limits': LIMITS}
    for recipe in facts['recipes']:
        yield {'kind': 'toyota_legacy_read_recipe', 'scope': recipe['dataset'], 'key': 'toyota-read:' + recipe['id'],
               'definition': {**recipe, 'source_recipe_state': 'generated_source_read_prepared_installed_join_unresolved',
                              'source_limits': facts['reuse'], 'limits': LIMITS},
               'provenance': provenance, 'vehicle_verified': False}
    for year in YEARS:
        for dataset in DATASETS:
            configurations = [r for r in epa if r['definition']['priority_dataset'] == dataset and int(r['definition']['source_fields']['year']) == year]
            if not configurations:
                raise ValueError('Missing requested Toyota checkpoint')
            key = f'toyota-checkpoint:{dataset}:{year}'
            recipes = [{'reference': 'toyota-read:' + r['id'], 'protocol_family': r['generated_example']['arguments']['protocol_family'],
                        'status': 'source_graph_and_numeric_recipe_prepared_year_engine_ECU_join_unresolved'}
                       for r in facts['recipes'] if r['dataset'] == dataset]
            checkpoint = {'dataset': dataset, 'year': year, 'configuration_count': len(configurations),
                'EPA_ids': [r['definition']['source_fields']['id'] for r in configurations], 'recipes': recipes,
                'identity': _identity(manifest, platforms, firmware, manufacturer, dataset, year),
                'source_graph_lookup': 'diagnostic_toyota_vehicle / diagnostics.toyota_vehicle with exact region/source vehicle_type',
                'interpreter': 'diagnostic_toyota_legacy_read / diagnostics.toyota_legacy_read',
                'source_route_phone_binding': 'not_implemented', 'installed_engine_ECU_binding': None,
                'missing_prerequisites': ['Observed complete ECU identity/CALID and exact engine/transmission association',
                    'Documented join to source vehicle/category/route/entry; source ID/year or VIN11 inference is insufficient',
                    'Transport/session/route implementation and same-PID live P4 support-cache association before acquisition',
                    'Dynamic LSB, support conditions, exceptions and state presentation remain held by interpreter'],
                'additional_modules': {m: 'source_route_discovery_available_no_installed_read_binding' for m in ('ABS_ESC', 'SRS', 'body', 'hybrid')},
                'limits': LIMITS}
            yield {'kind': 'toyota_checkpoint_preparation', 'scope': f'{dataset}:{year}', 'key': key,
                   'definition': checkpoint, 'provenance': provenance, 'vehicle_verified': False}
            for row in configurations:
                fields = row['definition']['source_fields']
                data = {'dataset': dataset, 'year': year, 'EPA_id': fields['id'], 'configuration': fields,
                    'configuration_source': row['provenance'], 'checkpoint_reference': key,
                    'engine_identity': {'EPA_engId': fields['engId'], 'EPA_engine_description': fields['eng_dscr'],
                        'manufacturer_engine_code': None, 'observed_ECU_CALID': None,
                        'status': 'EPA_configuration_facts_only_engine_code_ECU_join_unresolved'},
                    'source_recipe_references': recipes, 'installed_engine_ECU_binding': None,
                    'standard_core': {'status': 'prepared_conditional_same_ECU_support',
                        'requests': [{'request': m['id'], 'reference': 'standard-core:' + m['id'],
                                      'source_pointer': m['pointer'], 'byte_width': m['byte_width'],
                                      'arithmetic': m['reference_arithmetic'], 'source_issue_ids': m['source_issue_ids']}
                                     for m in standard_core.REVIEW['metrics']],
                        'review_sha256': hashlib.sha256(standard_core.REVIEW_PATH.read_bytes()).hexdigest(),
                        'support_rule': 'Detect actual protocol; retain complete response ECU and same-ECU bitmap chain. No union, implicit engine or year-based protocol assignment.'},
                    'emissions': {'stored': '03', 'pending': '07', 'permanent': '0A', 'readiness': '0101',
                        'status': 'conditional_read_only_per_ECU', 'limits': 'Missing/unsupported stays explicit; legacy permanent faults and freeze acquisition remain separately scoped.'},
                    'automatic_enhanced_polling': False, 'limits': LIMITS}
                yield {'kind': 'toyota_configuration_preparation', 'scope': f'{dataset}:{year}',
                       'key': f'{key}:EPA:{fields["id"]}', 'definition': data, 'provenance': provenance, 'vehicle_verified': False}


def query(dataset, year, epa_id=None, offset=0):
    if dataset not in DATASETS or type(year) is not int or year not in YEARS or type(offset) is not int or not 0 <= offset <= 1000:
        raise ValueError('Expected exact Toyota checkpoint and bounded page offset')
    rows = list(records())
    checkpoint = next(r for r in rows if r['key'] == f'toyota-checkpoint:{dataset}:{year}')
    configurations = [r for r in rows if r['kind'] == 'toyota_configuration_preparation' and r['definition']['dataset'] == dataset and r['definition']['year'] == year]
    if epa_id is not None:
        if not isinstance(epa_id, str) or not re.fullmatch(r'[0-9]{1,8}', epa_id):
            raise ValueError('Expected exact EPA identifier')
        configurations = [r for r in configurations if r['definition']['EPA_id'] == epa_id]
        if not configurations:
            raise ValueError('EPA identifier does not belong to selected Toyota checkpoint')
    return {'checkpoint': checkpoint, 'configurations': configurations[offset:offset+10], 'total': len(configurations),
            'offset': offset, 'next_offset': offset+10 if offset+10 < len(configurations) else None,
            'live_vehicle_connection': False, 'limits': LIMITS}


def card(dataset, year, configurations):
    if dataset not in DATASETS or year not in YEARS:
        return None
    checkpoint = query(dataset, year)['checkpoint']
    return {'checkpoint_reference': checkpoint['key'], 'status': 'source_graph_numeric_recipes_and_ECU_identity_prepared_installed_join_unresolved',
            'current_card_EPA_ids_match_bundle': {str(r['EPA_id']) for r in configurations} == set(checkpoint['definition']['EPA_ids']),
            'lookup': 'diagnostic_toyota_configuration or native diagnostics.query references with exact checkpoint/EPA reference',
            'recipe_references': checkpoint['definition']['recipes'], 'installed_engine_ECU_binding': None, 'limits': LIMITS}


def audit(root):
    manifest, _, facts = inputs()
    replays = []
    for recipe in facts['recipes']:
        actual = toyota_legacy_read.inspect(root, **recipe['generated_example']['arguments'])
        graph = toyota_vehicle.inspect(root, 'connections', 'NA', vehicle_type=recipe['source_vehicle_type'])
        selected = next(r for r in graph['results'] if r['connection'] and r['connection']['connection_id'] == recipe['source_connection']['connection']['connection_id'])
        if (actual['definition'] != recipe['definition'] or actual['source_frame'] != recipe['source_frame']
                or actual['decoded'] != recipe['generated_example']['expected_decoded'] or selected != recipe['source_connection']):
            raise ValueError('Toyota recipe no longer matches pinned source facts')
        replays.append({'reference': 'toyota-read:' + recipe['id'], 'status': actual['status'], 'generated_example': True})
    return {'checkpoints': 18, 'configurations': len(json.loads((EVIDENCE / 'epa-configurations.json').read_bytes())),
            'recipe_replays': replays, 'source': manifest['sources'], 'installed_engine_ECU_binding': None, 'limits': LIMITS}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('query', 'audit'))
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('--dataset', choices=DATASETS)
    parser.add_argument('--year', type=int)
    args = parser.parse_args()
    print(json.dumps(audit(args.root) if args.operation == 'audit' else query(args.dataset, args.year), indent=2))
