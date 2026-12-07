"""Attach conditional source references to the 16 older planning cards.

Family/year-era selection is a research relationship, never a PID-to-EPA
engine binding. The native card remains compact; full recipes are references.
"""
from collections import Counter
from contextlib import closing
import json
import sqlite3

YEARS = (2000, 2005)
LIMITS = ('Conditional source-recipe inventory, not a vehicle configuration binding or automatic poll list. '
          'Detect the actual protocol and select the exact ECU/engine/transmission/source recipe at runtime. '
          'EPA rows are not assigned recipes. These live-data references do not implement module identity/DTC '
          'reading or establish ABS/SRS/body coverage. Physical validation is deferred and does not gate preparation.')


def inventory(root):
    with closing(sqlite3.connect((root / 'references.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        rows = [json.loads(raw) for raw, in db.execute(
            "SELECT definition FROM records WHERE kind IN ('xgauge_metric_reference','vendor_diagnostic_scope_reference','reader_app_capability_reference')")]
    return rows


def card(dataset, year, rows):
    result = {'status': 'source_review_not_yet_prepared_for_this_checkpoint', 'candidate_count': 0,
              'inventory_scope': 'selected_vendor_reference_profiles; source-replayed OBDb inventory is a separate card field',
              'groups': [], 'source_scope_references': [], 'missing': [],
              'configuration_binding': 'not_established_no_EPA_row_assignment',
              'physical_validation_required': False, 'limits': LIMITS}
    if year not in YEARS:
        return result
    keys = {r['key'] for r in rows if r['kind'] in ('vendor_diagnostic_scope_reference', 'reader_app_capability_reference')}
    profiles, scope_refs = [], []
    if dataset in ('Ford-F-150', 'Ford-Explorer'):
        profiles = ['ford-pwm'] + (['ford-can'] if year == 2005 else [])
        scope_refs = ['ultragauge-ford-can-1E1C-arithmetic']
    elif dataset == 'Chevrolet-Silverado':
        profiles = ['gm-vpw'] + (['gm-can'] if year == 2005 else [])
        scope_refs = ['scangauge-gm-protocol-era-claims', 'ultragauge-gm-can-TFT-alternate']
    elif dataset.startswith('Toyota-'):
        scope_refs = ['scangauge-toyota-TFT-model-start-claims', 'ultragauge-toyota-2005-2011-preset-corrections',
                      'elmscan-older-toyota-scope', 'elmscan-kline-init-requirements']
        result['missing'].append('No reviewed enhanced TFT recipe for this exact older checkpoint. The specific CANSF 21D9 usage page starts Camry 2007, Corolla 2008, RAV4 2006; generic Toyota 2005..2011 presets do not override model scope. Early Tundra/Tacoma hypotheses do not bind these nameplates.')
    elif dataset in ('Honda-Civic', 'Honda-CR-V'):
        scope_refs = ['scangauge-honda-protocol-era-claims', 'ultragauge-honda-CVT-fields']
        result['missing'].append('No reviewed exact-year enhanced TFT route. Older ISO and later CANLF require distinct source/address interpretation. The retained CVT vendor control string is a held research reference, not a generic ELM command.')
    for profile in profiles:
        candidates = [r for r in rows if r['kind'] == 'xgauge_metric_reference' and r['definition']['profile'] == profile]
        if not candidates:
            result['missing'].append('Compiled source recipes unavailable: ' + profile)
            continue
        candidates.sort(key=lambda r: ('transmission' not in r['definition']['label'].lower(), r['key']))
        items = []
        for r in candidates:
            d = r['definition']
            item = {'reference': r['key'], 'name': d['label'],
                    'status': 'blocked_source_review' if d.get('blocked_reason') else
                              'prepared_with_signedness_hold' if d.get('block_raw_msb_set') else 'prepared_conditional_formula'}
            if d.get('source_issue_ids'):
                item['source_issue_ids'] = d['source_issue_ids']
            if d.get('transmission_scope'):
                item['requires_transmission'] = d['transmission_scope']
            if r['key'].endswith(('bar-v6', 'bar-v8')):
                item['requires_engine'] = d['engine_scope']
            items.append(item)
        result['groups'].append({'profile': profile,
                                 'requires_detected_protocol': candidates[0]['definition']['read_definition']['protocols'],
                                 'interpret_supplied_bytes_tool': 'diagnostic_xgauge', 'references': items})
        result['candidate_count'] += len(items)
    result['source_scope_references'] = [k for k in scope_refs if k in keys]
    result['missing'] += ['Scope reference unavailable: ' + k for k in scope_refs if k not in keys]
    result['status'] = 'conditional_recipes_prepared_binding_unknown' if result['candidate_count'] else 'enhanced_definition_gap_with_source_evidence'
    result['state_counts'] = dict(Counter(i['status'] for g in result['groups'] for i in g['references']))
    return result
