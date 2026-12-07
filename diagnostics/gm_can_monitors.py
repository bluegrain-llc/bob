"""Reviewed GM GMLAN footnotes for supplied classic-CAN Service06 replies.

Raw records, source qualifier checks and optional numerical adjustments stay
separate. No request execution, ID repair, ECU or vehicle-health inference.
"""
from collections import defaultdict
import hashlib
import json
import math
from pathlib import Path
import re

from . import catalog, gm_monitors, mode06

REVIEWS = catalog.PACKAGE / 'gm-can-monitor-reviews.json'
FOLDER = 'manufacturer-references/gm-can-mode06'
KIND = 'gm_can_monitor_caveat'


def _review(root):
    payload = REVIEWS.read_bytes()
    review = json.loads(payload)
    doc = review['document']
    if review['schema_version'] != 1 or [r['footnote'] for r in review['rules']] != list(range(1, 13)):
        raise ValueError('Expected twelve reviewed GM GMLAN caveats')
    if [r['footnote'] for r in review['scope_notes']] != list(range(13, 22)):
        raise ValueError('Expected nine GM GMLAN source-scope notes')
    relative = Path(doc['file'])
    if relative.is_absolute() or '..' in relative.parts:
        raise ValueError('Invalid GM GMLAN evidence path')
    path = root / FOLDER / relative
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 2*1024*1024:
        raise ValueError('GM GMLAN evidence must be a bounded regular PDF')
    if hashlib.sha256(path.read_bytes()).hexdigest() != doc['sha256']:
        raise ValueError('GM GMLAN evidence integrity failure')
    for rule in [*review['rules'], *review['scope_notes']]:
        pages = [rule['page'], *rule.get('table_pages', [])]
        if 'table_page' in rule:
            pages.append(rule['table_page'])
        if any(type(p) is not int or p not in doc['reviewed_pages'] or not 1 <= p <= doc['pages'] for p in pages):
            raise ValueError('Unreviewed GM GMLAN page')
        if any(not re.fullmatch(r'[0-9A-F]{2}', pair['mid']) or
               pair['tid'] is not None and not re.fullmatch(r'[0-9A-F]{2}', pair['tid'])
               for pair in rule.get('table_id_pairs', [])):
            raise ValueError('Invalid GM GMLAN identifiers')
    if any(issue['executable'] is not False or not set(issue['pages']) <= set(doc['reviewed_pages']) for issue in review['source_issues']):
        raise ValueError('GM GMLAN source issues must remain unexecutable')
    return review, hashlib.sha256(payload).hexdigest()


def _source(review, digest, page=None):
    doc = review['document']
    return {**doc, 'url': doc['url'] + (f'#page={page}' if page else ''), 'page': page,
            'review_file': REVIEWS.name, 'review_sha256': digest, 'reviewed_at': review['reviewed_at']}


def _row(review, digest, rule, kind=KIND):
    return {'kind': kind, 'scope': 'GM:GMLAN:Service06', 'key': f"GM-GMLAN-footnote-{rule['footnote']}",
            'definition': {**rule, 'vehicle_engine_ECU_binding_verified': False, 'healthy_reference': None,
                           'limits': review['limits']}, 'vehicle_verified': False,
            'provenance': _source(review, digest, rule['page'])}


def records(root):
    doc = json.loads(REVIEWS.read_bytes())['document']
    if not (root / FOLDER / doc['file']).exists():
        return
    review, digest = _review(root)
    contexts = defaultdict(list)
    priority = set(catalog.scope()['nameplates'])
    for rule in review['rules']:
        yield _row(review, digest, rule)
        for clause in rule['scope_clauses']:
            for label in clause.get('model_labels', []):
                dataset = label.replace(' ', '-')
                if dataset in priority:
                    for year in rule['model_years'] or []:
                        contexts[(dataset, year)].append({'footnote': rule['footnote'], 'page': rule['page'], 'clause': clause})
    for rule in review['scope_notes']:
        yield _row(review, digest, rule, 'gm_can_monitor_scope_reference')
    for issue in review['source_issues']:
        yield {'kind': 'gm_can_monitor_source_issue', 'scope': 'GM:GMLAN:Service06',
               'key': 'GM-GMLAN-' + issue['id'], 'definition': {**issue, 'limits': review['limits']},
               'vehicle_verified': False, 'provenance': _source(review, digest)}
    for (dataset, year), clauses in sorted(contexts.items()):
        yield {'kind': 'vehicle_monitor_applicability', 'scope': dataset, 'key': f'GM-GMLAN:{dataset}:{year}',
               'definition': {'dataset': dataset, 'year': year, 'source_scope_clauses': clauses,
                              'caveat_keys': sorted({f"GM-GMLAN-footnote-{c['footnote']}" for c in clauses}),
                              'vehicle_engine_ECU_binding_verified': False, 'healthy_reference': None,
                              'limits': review['limits']}, 'vehicle_verified': False,
               'provenance': _source(review, digest)}


def _scope(rule, year, supplied):
    if rule.get('reply_pattern_scope_only'):
        return {'status': 'source_reply_pattern_only'}
    if year not in rule['model_years']:
        return {'status': 'source_scope_contradicted', 'conflicts': ['model_year']}
    clauses = [gm_monitors._clause(c, supplied) for c in rule['scope_clauses']]
    status = ('source_scope_matches_supplied_claims' if any(not c['missing_fields'] and not c['conflicts'] for c in clauses)
              else 'qualifiers_missing' if any(not c['conflicts'] for c in clauses) else 'source_scope_contradicted')
    return {'status': status, 'clause_assessments': clauses}


def _effect(rule, record, scope):
    out = {'status': 'scope_unresolved', 'manufacturer_adjusted_values': None,
           'numeric_within_adjusted_reported_limits': None, 'source_value_validity': 'not_established',
           'source_cylinder_assignment': None, 'failure_state': None}
    if scope['status'] not in ('source_scope_matches_supplied_claims', 'source_reply_pattern_only'):
        return out
    if rule.get('expected_uasid') and rule['expected_uasid'] != record['unit_and_scaling_id']:
        return dict(out, status='source_UASID_does_not_match')
    effect = rule['effect']
    if effect in ('scale_all_fields', 'scale_test_value_only', 'scale_all_fields_and_clamp'):
        baseline = {}
        for name, value in record['raw_unsigned'].items():
            signed = value - 65536 if rule['base_signed'] and value >= 32768 else value
            baseline[name] = signed * rule['base_factor']
        adjusted = {name: value * rule['correction_factor'] if name in rule['corrected_fields'] else value
                    for name, value in baseline.items()}
        if effect == 'scale_all_fields_and_clamp':
            adjusted = {name: min(rule['clamp_max'], max(rule['clamp_min'], value)) for name, value in adjusted.items()}
        ordered = adjusted['minimum'] <= adjusted['maximum']
        return dict(out, status='source_adjustment_candidate' if ordered else 'inverted_adjusted_reported_limits',
                    unadjusted_UAS_values=baseline, manufacturer_adjusted_values=adjusted,
                    unit=rule['base_unit'], numeric_within_adjusted_reported_limits=(
                        adjusted['minimum'] <= adjusted['test_value'] <= adjusted['maximum'] if ordered else None))
    if effect == 'source_cylinder_assignment':
        return dict(out, status='source_cylinder_assignment_candidate', source_cylinder_assignment=rule['cylinder_by_mid'][record['mid']])
    if effect == 'unsupported_and_values_invalid':
        return dict(out, status='source_marks_unsupported_and_invalid', source_value_validity='invalid_by_source')
    if effect == 'source_identifier_conflict_no_interpretation':
        return dict(out, status='source_identifier_conflict_no_interpretation')
    if effect == 'equality_can_accompany_failure':
        raw = record['raw_unsigned']
        return dict(out, status='equality_cannot_establish_passing',
                    raw_test_equals_reported_minimum=raw['test_value'] == raw['minimum'],
                    raw_test_equals_reported_maximum=raw['test_value'] == raw['maximum'])
    return dict(out, status='guidance_only')


def inspect(root, payload, protocol, year, model_label=None, engine_liters=None, vin_engine_code=None, variant=None):
    if type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError('Expected a model year 2000..2026')
    if not isinstance(payload, str) or len(payload) > 1024:
        raise ValueError('Expected a bounded GM CAN application response (up to 512 bytes)')
    for name, value in [('model_label', model_label), ('variant', variant)]:
        if value is not None and (not isinstance(value, str) or not re.fullmatch(r'[\x20-\x7E]{1,80}', value)):
            raise ValueError(f'Invalid {name}')
    if engine_liters is not None and (type(engine_liters) not in (int,float) or not math.isfinite(engine_liters) or not 0.5 <= engine_liters <= 10):
        raise ValueError('Invalid engine displacement')
    if vin_engine_code is not None and (not isinstance(vin_engine_code,str) or not re.fullmatch(r'[0-9A-Z]',vin_engine_code)):
        raise ValueError('Expected one uppercase VIN engine code')
    parsed = mode06.decode_raw_payload(payload, protocol)
    review, digest = _review(root)
    supplied = dict(model_label=model_label, engine_liters=engine_liters, vin_engine_code=vin_engine_code, variant=variant)
    for record in parsed['records']:
        record['manufacturer_caveats'] = []
        if record['kind'] != 'test':
            continue
        for rule in review['rules']:
            if any(pair['mid'] == record['mid'] and pair['tid'] in (None, record['tid']) for pair in rule['table_id_pairs']):
                scope = _scope(rule, year, supplied)
                record['manufacturer_caveats'].append({'source': _row(review, digest, rule),
                    'scope_assessment': scope, 'interpretation': _effect(rule, record, scope)})
    interpretations = [c['interpretation'] for r in parsed['records']
                       for c in r.get('manufacturer_caveats', [])]
    # The raw parser never converts. Candidate manufacturer adjustments are a
    # separate stage; do not leave an ambiguous global "no conversion" claim.
    parsed.pop('unit_conversion_performed')
    parsed.pop('limit_comparison_performed')
    return {**parsed, 'raw_parse_unit_conversion_performed': False, 'raw_parse_limit_comparison_performed': False,
            'candidate_manufacturer_adjustment_count': sum(i['manufacturer_adjusted_values'] is not None for i in interpretations),
            'candidate_limit_comparison_count': sum(i['numeric_within_adjusted_reported_limits'] is not None for i in interpretations),
            'claimed_scope': dict(year=year, **supplied), 'source_PDF_integrity_verified': True,
            'manufacturer_rules_review_sha256': digest, 'manufacturer_selection': 'explicit_GM_source_requested_by_caller',
            'test_completion_established': False, 'freshness_established': False, 'healthy_assessment': None,
            'vehicle_engine_ECU_binding_verified': False, 'limits': review['limits']}


def fetch(root):
    doc = json.loads(REVIEWS.read_bytes())['document']
    target = root / FOLDER / doc['file']
    if not target.exists() or hashlib.sha256(target.read_bytes()).hexdigest() != doc['sha256']:
        payload = catalog.download(doc['url'])
        if hashlib.sha256(payload).hexdigest() != doc['sha256']:
            raise ValueError('GM GMLAN publisher bytes changed; review before replacing pin')
        catalog.save(target, payload)
    _review(root)
    return {'checked_PDF': doc['file'], 'sha256': doc['sha256']}


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=['fetch'])
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(fetch(args.root), indent=2))
