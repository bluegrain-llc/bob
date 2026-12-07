import copy
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import supplemental_inventory as inv, ssm
from diagnostics.test_ssm import XML


class SupplementalInventoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def write(self, rows):
        with sqlite3.connect(self.root/'references.sqlite3') as db:
            db.execute('CREATE TABLE records(kind TEXT,definition TEXT)')
            db.executemany('INSERT INTO records VALUES(?,?)', [(r['kind'], json.dumps(r)) for r in rows])

    def rows(self):
        return list(ssm.compile_records(XML, {'url': 'https://example.invalid/generated', 'license': 'generated'}))

    def test_absent_inventory_is_explicit_and_does_not_require_hardware(self):
        by_year, summary = inv.collect(self.root, ['Subaru-Impreza'])
        self.assertEqual(by_year, {})
        self.assertFalse(summary['physical_validation_required'])
        self.assertIn('not_complete_readiness', summary['status'])

    def test_exact_source_years_hold_conflicts_and_preserve_missing_decoders(self):
        self.write(self.rows())
        years, summary = inv.collect(self.root, ['Subaru-Impreza'])
        self.assertEqual(set(years), {('Subaru-Impreza', 2001), ('Subaru-Impreza', 2002)})
        old = years[('Subaru-Impreza', 2001)]['ssm_ecu_metric']
        current = years[('Subaru-Impreza', 2002)]['ssm_ecu_metric']
        self.assertEqual(old['source_year_review_held_definitions'], 4)
        self.assertEqual(old['definitions_with_supported_decode_and_quantity'], 0)
        self.assertEqual(current['definition_records'], 4)
        self.assertEqual(current['source_profile_count'], 1)
        self.assertEqual(current['distinct_parameter_count'], 4)
        self.assertEqual(current['definitions_with_supported_decode_and_quantity'], 3)
        self.assertEqual(current['examples'][0]['ecu_id'], '1B14400505')
        self.assertIn('exact SSM ROM ID', current['required_runtime_selectors'])

    def test_unknown_years_are_not_fanned_out_and_model_aliases_are_exact(self):
        rows = self.rows()
        for r in rows:
            r['definition']['source_claimed_model_years'] = []
        self.write(rows)
        years, summary = inv.collect(self.root, ['Subaru-Impreza'])
        self.assertFalse(years)
        self.assertEqual(summary['families']['ssm_ecu_metric']['records_without_priority_year_scope'], 4)
        self.assertEqual(inv.subaru_dataset('MY05 Legacy Outback 2.5 XT (US)'), 'Subaru-Outback')
        self.assertEqual(inv.subaru_dataset('MY05 Legacy 2.5 Outback XT (US)'), 'Subaru-Outback')
        self.assertEqual(inv.subaru_dataset('MY05 Legacy 2.5 GT (US)'), 'Subaru-Legacy')
        self.assertIsNone(inv.subaru_dataset('MY05 Forester (EURO)'))

    def test_GM_all_OS_never_means_all_years_and_raw_placeholders_stay_issues(self):
        self.write([{'kind': 'gm_vpw_pid_metric', 'key': 'Undefined', 'scope': 'GM',
                     'definition': {'parameter': {'name': 'Undefined'}, 'source_os_ids': ['all'],
                                    'read_request': {'payload': '22111001'}, 'decoder_issue': None,
                                    'conversions': [{'units': 'Raw', 'decoder_issue': None}]},
                     'provenance': {}}])
        years, summary = inv.collect(self.root, ['Chevrolet-Silverado'])
        self.assertFalse(years)
        family = summary['families']['gm_vpw_pid_metric']
        self.assertEqual(family['records_without_priority_year_scope'], 1)
        self.assertEqual(family['definitions_with_supported_decode_and_quantity'], 0)
        self.assertEqual(family['definition_issue_counts']['unidentified_raw_parameter'], 1)

    def test_Toyota_wider_year_claim_and_single_tested_Lexus_claim_remain_distinct(self):
        metric = {'kind': 'toyota_hybrid_metric', 'scope': 'betsy-nhw20-14', 'key': 'soc',
                  'definition': {'signal': {'unit': '%'}, 'read_request': {'hex': '21CE'}}, 'provenance': {}}
        scope = {'kind': 'reader_app_vehicle_scope_reference', 'scope': 'betsy-nhw20-14',
                 'definition': {'vehicle_scope': {'dataset': 'Toyota-Prius', 'model_years': [2004, 2004, 2009]}}}
        profile = {'kind': 'reader_profile_reference', 'scope': 'lexus',
                   'definition': {'priority_dataset': 'Lexus-RX', 'source_tested_year': 2020}}
        lexus = {**copy.deepcopy(metric), 'kind': 'reader_profile_metric', 'scope': 'lexus'}
        self.write([metric, scope, profile, lexus])
        years, summary = inv.collect(self.root, ['Toyota-Prius', 'Lexus-RX'])
        self.assertEqual(set(years), {('Toyota-Prius', 2004), ('Toyota-Prius', 2009), ('Lexus-RX', 2020)})
        self.assertEqual(years[('Toyota-Prius', 2004)]['toyota_hybrid_metric']['definition_records'], 1)
        self.assertIn('wider_source_year_claim', years[('Toyota-Prius', 2004)]['toyota_hybrid_metric']['scope_basis'])
        self.assertNotIn(('Lexus-RX', 2021), years)

    def test_Forester_2003_XT_review_does_not_change_ROM_or_reassign_year(self):
        xml = XML.replace(b'MY01/02 Impreza 2.0 WRX (US)', b'MY03 Forester 2.5 XT (US)')
        rows = list(ssm.compile_records(xml, {}))
        self.assertEqual(rows[0]['definition']['ecu']['id'], '1B14400505')
        issue = rows[0]['definition']['model_year_claim_issues'][0]
        self.assertEqual(issue['status'], 'requires_US_model_year_review')
        self.assertEqual(issue['review_id'], 'subaru-forester-US-2003-XT-year-review')
        self.write(rows)
        years, _ = inv.collect(self.root, ['Subaru-Forester'])
        self.assertNotIn(('Subaru-Forester', 2004), years)
        self.assertEqual(years[('Subaru-Forester', 2003)]['ssm_ecu_metric']['source_year_review_held_definitions'], 4)

    def test_missing_units_invalid_request_and_blocked_profile_do_not_pass_definition_checks(self):
        row = self.rows()[0]
        row['definition']['parameter']['metric'] = ''
        row['definition']['read_request'] = 'bad'
        issues = inv.definition_issues(row)
        self.assertIn('missing_quantity_metadata', issues)
        self.assertIn('request_address_contract', issues)
        self.assertIn('source_review_block', inv.definition_issues({'kind': 'reader_profile_metric',
            'definition': {'status': 'blocked_source_review', 'signal': {'unit': 'V'}}}))


if __name__ == '__main__':
    unittest.main()
