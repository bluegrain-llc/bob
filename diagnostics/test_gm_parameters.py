"""Semantic gates for historical GM documents; all CI evidence is generated."""
import copy
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, gm_parameters as gm, mcp


def generated_evidence(root):
    review = json.loads(gm.CRITERIA.read_bytes())
    folder = root / gm.FOLDER
    pdf = b'Generated PDF placeholder, not publisher evidence or a vehicle observation.'
    text = '\f'.join(['2006 P0102', 'dependency only', 'P0102 P0102 P0103'] + [''] * 51) + '\f'
    # End each generated page with a newline so empty pages retain their identity.
    text = text.replace('\f', '\n\f').encode()
    doc = dict(review['document'], sha256=hashlib.sha256(pdf).hexdigest(), bytes=len(pdf),
               text_sha256=hashlib.sha256(text).hexdigest())
    catalog.save(folder / doc['file'], pdf)
    catalog.save(folder / doc['text_file'], text)
    indexes = []
    for year, unit, labels in [(2006, 'engine', ['5.3L LM7 / Silverado except hybrid', 'Unparsed engine / Silverado']),
                                (2005, 'transmission', ['Transmission / historical linked document'])]:
        payload = ''.join(f'<a href="{doc["url"]}">{label}</a>' for label in labels).encode()
        index = {'file': f'indexes/{year}.html', 'url': f'https://gsi.ext.gm.com/gmspo/mode6/{year}eparms.html',
                 'sha256': hashlib.sha256(payload).hexdigest(), 'source_year': year, 'unit': unit}
        catalog.save(folder / index['file'], payload)
        indexes.append(index)
    payload = b'Generated publisher-root placeholder'
    catalog.save(folder / 'index.html', payload)
    pins = {'schema_version': 1, 'captured_at': 'generated', 'root': {'file': 'index.html',
            'url': 'https://gsi.ext.gm.com/gmspo/mode6/index.html', 'sha256': hashlib.sha256(payload).hexdigest()},
            'indexes': indexes, 'documents': [doc]}
    review['document'] = doc
    paths = root / 'generated-parameter-pins.json', root / 'generated-parameter-review.json'
    for path, data in zip(paths, (pins, review)):
        catalog.save(path, data)
    return paths


def compile_generated(root):
    pins, review = generated_evidence(root)
    with patch.object(gm, 'PINS', pins), patch.object(gm, 'CRITERIA', review):
        rows = list(gm.records(root))
    with sqlite3.connect(root / 'references.sqlite3') as db:
        db.execute('CREATE TABLE records(kind TEXT, scope TEXT, key TEXT, definition TEXT)')
        db.executemany('INSERT INTO records VALUES(?,?,?,?)', [(r['kind'], r['scope'], r['key'], json.dumps(r)) for r in rows])
    return pins, review, rows


def samples(dtc='P0102', true_count=None):
    count, threshold, passing = (40, 1200, 1201) if dtc == 'P0102' else (24, 13500, 13499)
    true_count = (6 if dtc == 'P0102' else 18) if true_count is None else true_count
    return [dict(time_ms=i*100, frequency_Hz=threshold if i < true_count else passing,
                 engine_runtime_seconds=2, engine_rpm=400, system_voltage_V=8) for i in range(count)]


class GMParameterTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.pins, self.review, self.rows = compile_generated(self.root)

    def assess(self, **arguments):
        defaults = dict(dtc='P0102', year=2006, frequency_unit='Hz', engine_rpo='LM7', hybrid=False,
                        enable_held_seconds_before_window=1.01, samples=samples())
        return gm.assess_maf(self.root, **dict(defaults, **arguments))

    def test_lexical_index_deduplicates_pages_not_roles_or_fitment(self):
        self.assertEqual(len(self.rows), 10)
        mention = next(r for r in self.rows if r['kind'] == 'gm_diagnostic_DTC_mention' and r['definition']['dtc'] == 'P0102')
        self.assertEqual(mention['definition']['pages'], [1, 3])
        self.assertFalse(mention['definition']['executable_criterion'])
        self.assertEqual(mention['definition']['mention_role'], 'not_reviewed_primary_row_or_dependency')
        issues = [r for r in self.rows if r['kind'] == 'gm_diagnostic_source_issue']
        self.assertEqual(len(issues), 2)
        self.assertTrue(all(r['definition']['executable'] is False for r in issues))
        self.assertTrue(all(r['vehicle_verified'] is False for r in self.rows))

    def test_lookup_literal_labels_unknown_RPO_and_mismatched_header(self):
        result = gm.lookup(self.root, 2006, engine_rpo='LM7', query='sILVERado', dtc='P0102')
        self.assertEqual(result['total_label_candidates'], 2)
        self.assertEqual([r['engine_RPO_selection'] for r in result['results']], ['label_token_match', 'not_established'])
        self.assertTrue(all(r['DTC_mention']['definition']['pages'] == [1, 3] for r in result['results']))
        self.assertEqual(gm.lookup(self.root, 2006, engine_rpo='LQ4')['total_label_candidates'], 1)
        self.assertEqual(gm.lookup(self.root, 2006, limit=1)['truncated'], True)
        self.assertEqual(gm.lookup(self.root, 2026)['total_label_candidates'], 0)
        missing = gm.lookup(self.root, 2006, dtc='P0118')['results'][0]
        self.assertEqual(missing['DTC_query_status'], 'not_found_in_text_index_not_proof_of_absence')
        old = gm.lookup(self.root, 2005, unit='transmission')['results'][0]['application']['definition']
        self.assertTrue(old['index_year_missing_from_first_page_candidates'])
        self.assertFalse(old['vehicle_engine_ECU_binding_verified'])

    def test_count_and_frequency_thresholds_are_inclusive_for_each_window(self):
        for dtc, boundary in [('P0102', 6), ('P0103', 18)]:
            for count in (boundary-1, boundary, boundary+1):
                result = self.assess(dtc=dtc, samples=samples(dtc, count))
                self.assertEqual(result['threshold_comparison_true_count'], count)
                self.assertIs(result['source_count_threshold_comparison'], count >= boundary)
                self.assertFalse(result['ECU_fault_state_reproduced'])
                self.assertFalse(result['between_sample_enable_continuity_verified'])
                self.assertFalse(result['vehicle_engine_ECU_binding_verified'])
                self.assertIsNone(result['healthy_assessment'])

    def test_year_RPO_and_equipment_unknown_and_contradiction_gates(self):
        for args, status in [({'engine_rpo': None}, 'qualifiers_missing'), ({'hybrid': None}, 'qualifiers_missing'),
                ({'hybrid': True}, 'source_scope_contradicted'), ({'year': 2005}, 'source_scope_contradicted'),
                ({'engine_rpo': 'XYZ'}, 'source_scope_contradicted'),
                ({'engine_rpo': 'LQ4'}, 'qualifiers_missing'),
                ({'engine_rpo': 'LQ4', 'cng': True}, 'source_scope_contradicted')]:
            with self.subTest(args=args):
                result = self.assess(**args)
                self.assertEqual(result['source_scope_assessment'], status)
                self.assertIsNone(result['source_count_threshold_comparison'])
                self.assertIsNone(result['threshold_comparison_true_count'])
                self.assertTrue(all(r['frequency_threshold_comparison'] is None for r in result['samples']))
        for rpo in ('LU3','LR4','L33','L59','LQ9','L18'):
            self.assertTrue(self.assess(engine_rpo=rpo, hybrid=None)['source_count_threshold_comparison'])
        self.assertTrue(self.assess(engine_rpo='LQ4', cng=False)['source_count_threshold_comparison'])

    def test_enable_missing_false_strict_duration_cadence_and_partial_windows(self):
        for field, value in [('engine_runtime_seconds', 1.999), ('engine_rpm', 399.99), ('system_voltage_V', 7.999),
                             ('engine_runtime_seconds', None), ('frequency_Hz', None)]:
            supplied = samples()
            supplied[-1][field] = value
            self.assertIsNone(self.assess(samples=supplied)['source_count_threshold_comparison'])
        for held in (None, 1, 0):
            self.assertIsNone(self.assess(enable_held_seconds_before_window=held)['source_count_threshold_comparison'])
        supplied = samples()
        supplied[-1]['time_ms'] += 1
        self.assertFalse(self.assess(samples=supplied)['supplied_cadence_matches_source_period'])
        self.assertIsNone(self.assess(samples=supplied)['source_count_threshold_comparison'])
        single = self.assess(samples=samples()[:1])
        self.assertIsNone(single['source_count_threshold_comparison'])
        self.assertIsNone(single['supplied_cadence_matches_source_period'])

    def test_reject_units_invalid_numbers_schema_and_unsorted_times(self):
        for args in [dict(frequency_unit='g/s'), dict(year=True), dict(hybrid=0), dict(cng='false'),
                     dict(engine_rpo='lm7'), dict(dtc='P0101'), dict(samples=[]), dict(samples=samples()+samples()[:1]),
                     dict(enable_held_seconds_before_window=float('nan'))]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.assess(**args)
        for field, value in [('time_ms', True), ('time_ms', 0.1), ('frequency_Hz', float('inf')),
                             ('frequency_Hz', -1), ('engine_rpm', True), ('unknown', 2)]:
            supplied = samples()
            supplied[1][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                self.assess(samples=supplied)
        supplied = samples()
        supplied[1]['time_ms'] = 0
        with self.assertRaises(ValueError):
            self.assess(samples=supplied)
        for args in [dict(year=True), dict(year=1999), dict(year=2006, dtc='p0102'),
                     dict(year=2006, limit=101), dict(year=2006, query='x'*129), dict(year=2006, unit='ECU')]:
            with self.assertRaises(ValueError):
                gm.lookup(self.root, **args)

    def test_integrity_and_review_metadata_fail_closed(self):
        with patch.object(gm, 'PINS', self.pins), patch.object(gm, 'CRITERIA', self.review):
            original = json.loads(self.review.read_bytes())
            for mutate in (lambda d: d.update(schema_version=2),
                           lambda d: d['document'].update(text_sha256='0'*64),
                           lambda d: d['criteria'][0].update(page=4),
                           lambda d: d['source_issues'][0].update(executable=True)):
                altered = copy.deepcopy(original)
                mutate(altered)
                catalog.save(self.review, altered)
                with self.assertRaises(ValueError):
                    list(gm.records(self.root))
            catalog.save(self.review, original)
            doc = original['document']
            (self.root / gm.FOLDER / doc['text_file']).write_bytes(b'Changed text')
            with self.assertRaises(ValueError):
                list(gm.records(self.root))

    def test_MCP_inventory_validation_and_dispatch_over_stdio(self):
        requests = [{'jsonrpc':'2.0','id':1,'method':'initialize','params':{'protocolVersion':'2025-03-26','capabilities':{},'clientInfo':{'name':'generated-test','version':'1'}}},
                    {'jsonrpc':'2.0','method':'notifications/initialized'},
                    {'jsonrpc':'2.0','id':2,'method':'tools/list'},
                    {'jsonrpc':'2.0','id':3,'method':'tools/call','params':{'name':'diagnostic_gm_parameter_documents','arguments':{'year':2006,'engine_rpo':'LM7','dtc':'P0102'}}},
                    {'jsonrpc':'2.0','id':4,'method':'tools/call','params':{'name':'diagnostic_gm_maf_samples','arguments':{'dtc':'P0103','year':2006,'engine_rpo':'LR4','frequency_unit':'Hz','enable_held_seconds_before_window':2,'samples':samples('P0103')}}}]
        process = subprocess.run([sys.executable,'-m','diagnostics.mcp','--root',str(self.root)],
                                 input=''.join(json.dumps(r)+'\n' for r in requests),capture_output=True,text=True,check=True)
        replies = {r['id']:r for r in map(json.loads,process.stdout.splitlines())}
        names = [t['name'] for t in replies[2]['result']['tools']]
        self.assertEqual(len(names), len(set(names)))
        self.assertIn('diagnostic_gm_maf_samples', names)
        lookup = json.loads(replies[3]['result']['content'][0]['text'])
        self.assertEqual(lookup['total_label_candidates'], 2)
        assessment = json.loads(replies[4]['result']['content'][0]['text'])
        self.assertTrue(assessment['source_count_threshold_comparison'])
        with self.assertRaises(ValueError):
            mcp.call('diagnostic_gm_maf_samples',{'dtc':'P0102','year':2006,'frequency_unit':'Hz','samples':[{'time_ms':0,'unknown':1}]},self.root)


if __name__ == '__main__':
    unittest.main()
