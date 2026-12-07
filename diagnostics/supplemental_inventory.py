"""Inventory scoped supplemental definitions without inventing complete coverage.

These are source-supplied scopes and compiled definition checks. They do not
replace the OBDb preparation policy, require physical testing, or infer vehicle
years from an OS=all marker or a controller's generic model list.
"""
from collections import Counter, defaultdict
from contextlib import closing
import json
import re
import sqlite3

from . import expressions, ssm, xgauge

LIMITS = ('Additional-source definition inventory only. Supported decoding and quantity metadata '
          'do not establish a completed source-example/applicability audit or full module/engine '
          'coverage. Source scope claims and exact runtime selectors remain explicit. No physical '
          'test is required for catalog preparation. Counts overlap across sources and must not '
          'be added to the OBDb prepared-candidate denominator.')
SELECTORS = {'ssm_ecu_metric': ['exact SSM ROM ID', 'advertised capability bit', 'raw SSM2 K-line interface'],
             'gm_vpw_pid_metric': ['source-supported controller/OS', 'J1850 VPW interface with correct header/CRC'],
             'reader_profile_metric': ['explicit profile', 'response ECU', 'source-required session/transport'],
             'toyota_hybrid_metric': ['explicit NHW20 14-block profile', '7E3/7EB route', 'complete documented layout'],
             'xgauge_metric_reference': ['explicit engine/protocol recipe', 'source transmit/response filter',
                                         'source year qualifiers', 'supplied boost baseline where required']}


def subaru_dataset(name):
    if not isinstance(name, str) or '(US)' not in name:
        return None
    if re.search(r'\bLegacy (?:2\.5 )?Outback\b', name):
        return 'Subaru-Outback'
    for word in ('Impreza', 'Forester', 'Legacy'):
        if re.search(r'\b' + word + r'\b', name):
            return 'Subaru-' + word
    return None


def definition_issues(row):
    d, kind = row['definition'], row['kind']
    issues = []
    if kind == 'ssm_ecu_metric':
        if d.get('decoder_issue'):
            issues.append('source_decoder_issue')
        if not isinstance(d.get('parameter', {}).get('metric'), str) or not d['parameter']['metric'].strip():
            issues.append('missing_quantity_metadata')
        try:
            if ssm.read_request(d.get('addresses')) != d.get('read_request'):
                issues.append('request_address_contract')
            expressions.parse(d['parameter']['expr'])
        except (ValueError, KeyError, TypeError):
            issues.append('request_or_expression_requires_review')
    elif kind == 'gm_vpw_pid_metric':
        if d.get('decoder_issue') or not d.get('read_request'):
            issues.append('source_decoder_or_request_issue')
        conversions = d.get('conversions', [])
        if not any(not c.get('decoder_issue') and isinstance(c.get('units'), str) and c['units'].strip()
                   for c in conversions):
            issues.append('no_supported_quantity_conversion')
        if 'undefined' in d.get('parameter', {}).get('name', '').lower():
            issues.append('unidentified_raw_parameter')
    elif kind == 'xgauge_metric_reference':
        if d.get('blocked_reason'):
            issues.append(d['blocked_reason'])
        if not d.get('unit'):
            issues.append('missing_quantity_metadata')
        try:
            if d.get('read_definition') != xgauge.fields(d):
                issues.append('source_read_definition_disagrees')
        except (ValueError, KeyError, TypeError):
            issues.append('unsupported_recipe_format')
    else:
        signal = d.get('signal', {})
        if d.get('blocked_reason') or d.get('status') == 'blocked_source_review':
            issues.append('source_review_block')
        if not d.get('read_request'):
            issues.append('missing_read_request')
        if not isinstance(signal.get('unit'), str) or not signal['unit'].strip():
            issues.append('missing_quantity_metadata')
    return sorted(set(issues))


def collect(root, targets):
    path = root / 'references.sqlite3'
    summary = {'status': 'source_scope_inventory_not_complete_readiness', 'families': {},
               'module_route_claims_without_year_scope': Counter(),
               'physical_validation_required': False, 'limits': LIMITS}
    by_year = defaultdict(dict)
    if not path.exists():
        return by_year, summary
    with closing(sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True)) as db:
        rows = [json.loads(raw) for raw, in db.execute(
            "SELECT definition FROM records WHERE kind IN ('ssm_ecu_metric','gm_vpw_pid_metric','reader_profile_metric','toyota_hybrid_metric','xgauge_metric_reference','reader_profile_reference','reader_app_vehicle_scope_reference','reader_app_unit_route_reference')")]
    profiles = {r['scope']: r['definition'] for r in rows if r['kind'] == 'reader_profile_reference'}
    toyota_scopes = [r['definition']['vehicle_scope'] for r in rows
                    if r['kind'] == 'reader_app_vehicle_scope_reference' and r['scope'] == 'betsy-nhw20-14']
    for row in rows:
        kind, d = row['kind'], row['definition']
        if kind == 'reader_app_unit_route_reference':
            if d.get('model_year_scope') is None:
                summary['module_route_claims_without_year_scope'][d['dataset_claim']] += 1
            continue
        if kind not in SELECTORS:
            continue
        family = summary['families'].setdefault(kind, {
            'definition_records': 0, 'definitions_with_supported_decode_and_quantity': 0,
            'definition_issue_counts': Counter(), 'records_without_priority_year_scope': 0,
            '_profiles': set(), '_parameters': set(),
            'scoped_years': set(), 'source_review_held_year_assignments': 0,
            'required_runtime_selectors': SELECTORS[kind]})
        family['definition_records'] += 1
        profile_key = d.get('ecu', {}).get('id') or row['scope']
        parameter_key = d.get('parameter', {}).get('id') or d.get('signal', {}).get('id') or row['key']
        family['_profiles'].add(profile_key)
        family['_parameters'].add(parameter_key)
        issues = definition_issues(row)
        family['definitions_with_supported_decode_and_quantity'] += not issues
        family['definition_issue_counts'].update(issues)
        assignments = []
        if kind == 'ssm_ecu_metric':
            dataset = subaru_dataset(d.get('ecu', {}).get('name'))
            held = {c['source_claimed_year'] for c in d.get('model_year_claim_issues', [])}
            assignments = [(dataset, year, year in held, 'source_US_logger_label')
                           for year in d.get('source_claimed_model_years', [])]
        elif kind == 'reader_profile_metric':
            profile = profiles.get(row['scope'], {})
            assignments = [(profile.get('priority_dataset'), profile.get('source_tested_year'), False,
                            'single_source_tested_vehicle_claim')]
        elif kind == 'toyota_hybrid_metric':
            assignments = [(s['dataset'], year, False, 'wider_source_year_claim_not_2009_empirical_identity')
                           for s in toyota_scopes for year in s['model_years']]
        # GM OS=all has no model-year meaning. No controller-level or broad
        # AI-derived vehicle page is used to fan out these definitions.
        assignments = list(dict.fromkeys((dataset, year, held, basis) for dataset, year, held, basis in assignments
                                        if dataset in targets and type(year) is int and 2000 <= year <= 2026))
        if not assignments:
            family['records_without_priority_year_scope'] += 1
        for dataset, year, held, basis in assignments:
            item = by_year[(dataset, year)].setdefault(kind, {
                'family': kind, 'definition_records': 0, 'definitions_with_supported_decode_and_quantity': 0,
                'source_year_review_held_definitions': 0, 'definition_issue_counts': Counter(),
                '_profiles': set(), '_parameters': set(),
                'scope_basis': basis, 'required_runtime_selectors': SELECTORS[kind], 'examples': [],
                'readiness_status': 'source_scoped_candidates_require_remaining_evidence_audit',
                'physical_validation_required': False})
            item['definition_records'] += 1
            item['_profiles'].add(profile_key)
            item['_parameters'].add(parameter_key)
            item['definitions_with_supported_decode_and_quantity'] += not issues and not held
            item['definition_issue_counts'].update(issues)
            item['source_year_review_held_definitions'] += held
            family['source_review_held_year_assignments'] += held
            family['scoped_years'].add((dataset, year))
            if len(item['examples']) < 2:
                item['examples'].append({'key': row['key'], 'definition_issues': issues,
                                         'source_year_requires_review': held,
                                         'source': row['provenance'],
                                         'ecu_id': d.get('ecu', {}).get('id')})
    for family in summary['families'].values():
        family['priority_nameplate_years_with_source_claims'] = len(family.pop('scoped_years'))
        family['source_profile_count'] = len(family.pop('_profiles'))
        family['distinct_parameter_count'] = len(family.pop('_parameters'))
    for families in by_year.values():
        for item in families.values():
            item['source_profile_count'] = len(item.pop('_profiles'))
            item['distinct_parameter_count'] = len(item.pop('_parameters'))
    summary['priority_nameplate_years_with_any_supplemental_claim'] = len(by_year)
    return by_year, summary
