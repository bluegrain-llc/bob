import json
import os
from pathlib import Path
import shutil
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import coverage_cards, honda_legacy, honda_recipes, honda_suite, mcp, references
from diagnostics.test_coverage_cards import card_fixture, standard_fixture


class HondaRecipeTests(unittest.TestCase):
    def test_twelve_checkpoints_retain_all_73_configurations_without_identity_inference(self):
        rows = list(honda_recipes.records())
        checkpoints = [r for r in rows if r['kind'] == 'honda_checkpoint_preparation']
        configs = [r['definition'] for r in rows if r['kind'] == 'honda_configuration_preparation']
        self.assertEqual(len(checkpoints), 12)
        self.assertEqual(len(configs), 73)
        self.assertEqual(len({r['EPA_id'] for r in configs}), 73)
        self.assertEqual({(r['dataset'], r['year']) for r in configs}, {(d, y) for d in honda_recipes.DATASETS for y in honda_recipes.YEARS})
        for row in configs:
            for field in ('engine_code', 'ECU_calibration', 'transmission_code', 'enhanced_protocol_route', 'selected_value'):
                self.assertIsNone(row[field])
            self.assertFalse(row['automatic_enhanced_polling'])
        for card in checkpoints:
            d = card['definition']
            self.assertFalse(d['generic_emissions_establishes_CVT'])
            self.assertFalse(d['pre2002_claim_applied_to_configuration'])
            self.assertIsNone(d['identity']['installed_engine_ECU_calibration_transmission'])
            if d['year'] != 2000:
                self.assertFalse(any('proprietary9600' in r['reference'] for r in d['read_recipes']))
        claims = {r['EPA_id']: r for r in configs}
        self.assertIn('VTEC-E', claims['15677']['configuration']['eng_dscr'])
        self.assertTrue(claims['21527']['source_conflicts'])
        self.assertIn('e-FCEV', claims['50270']['configuration']['model'])
        self.assertEqual(claims['50270']['configuration']['displ'], '')

    def test_source_recipes_keep_both_rpm_variants_emulator_and_CVT_packet_separate(self):
        rows = honda_recipes.recipes()
        legacy = [r for r in rows if r['family'] == 'proprietary9600']
        self.assertEqual([r['request_hex'] for r in legacy], ['20050010CB','20051010BB','20052010AB','200530109B'])
        self.assertEqual(sum(len(r['metrics']) for r in legacy), 17)
        self.assertFalse(any(r['generic_ELM_vehicle_access_established'] for r in legacy))
        cvt = next(r for r in rows if r['id'] == 'CANCVT:8961:3667')
        self.assertEqual((cvt['request_hex'], cvt['positive_echo'], cvt['packet_data_bytes']), ('222301', '622301', 36))
        self.assertEqual(cvt['parts'], [{'part': 0, 'offset': 26, 'mask': 255}])
        for row in rows:
            self.assertIsNone(row['installed_identity_binding'])
        oracle = json.loads((honda_recipes.EVIDENCE / 'temperature-oracle.json').read_bytes())
        self.assertEqual(oracle['values'], [int(honda_legacy._calculate({'equation':'temperature_polynomial'}, x)) for x in range(256)])

    def test_paging_exact_selection_and_MCP_reject_sibling_and_implicit_selectors(self):
        first = mcp.call('diagnostic_honda_configuration', {'dataset':'Honda-Civic','year':2020}, Path('/unused'))
        self.assertEqual((first['total'], len(first['configurations']), first['next_offset']), (16,10,10))
        last = honda_recipes.query('Honda-Civic', 2020, offset=10)
        self.assertEqual(len(last['configurations']), 6)
        self.assertIsNone(last['next_offset'])
        self.assertEqual(honda_recipes.query('Honda-Civic',2000,'15677')['total'],1)
        for args in [('Honda-CR-V',2000,'15677'),('Honda-Civic',2005,'15677'),('Honda-Civic',True,None),('Honda-Civic',2000,15677)]:
            with self.assertRaises(ValueError): honda_recipes.query(*args)

    def test_hash_mutation_and_symlink_fail_closed(self):
        for mode in ('mutation', 'symlink'):
            with tempfile.TemporaryDirectory() as tmp:
                copied = Path(tmp) / 'evidence'; shutil.copytree(honda_recipes.EVIDENCE, copied)
                path = copied / 'selected-suite-facts.json'
                if mode == 'mutation': path.write_bytes(path.read_bytes() + b'changed')
                else:
                    target = Path(tmp) / 'target';path.rename(target);path.symlink_to(target)
                with patch.object(honda_recipes, 'EVIDENCE', copied), self.assertRaises(ValueError): honda_recipes.inputs()

    def test_reference_index_and_coverage_cards_carry_preparation_and_integrity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            references.index(root)
            self.assertEqual(len(references.search(root,'Honda-Civic',kind='honda_configuration_preparation',limit=100)),55)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with standard_fixture(root):
                card_fixture(root)
                coverage_cards.build(root)
                result = coverage_cards.query(root, dataset='Honda-Civic', year=2000)
                self.assertTrue(result)
                card = result['honda_configuration_preparation']
                self.assertEqual(len(card['EPA_ids']),8)
                self.assertFalse(card['current_card_EPA_ids_match_bundle'])
                self.assertIn('honda_recipes.py',json.loads((root/'coverage-card-summary.json').read_text())['input_sha256'])

    @unittest.skipUnless(os.environ.get('GARAGEAID_HONDA_SOURCE_ROOT'), 'optional retained proprietary source facts')
    def test_selected_suite_facts_match_pinned_local_database_without_exporting_corpus(self):
        root = Path(os.environ['GARAGEAID_HONDA_SOURCE_ROOT'])
        with honda_suite.source(root) as (db, _):
            for row in honda_recipes.recipes():
                if row['family'] != 'VCAN': continue
                system,did,signal = row['system'],row['identifier'],row['signal']
                self.assertEqual(db.execute('SELECT size FROM can_packets WHERE system=? AND did=?',[system,did]).fetchall(), [(row['packet_data_bytes'],)])
                for raw in (0,127,255):
                    payload = bytearray(row['packet_data_bytes']);payload[row['parts'][0]['offset']] = raw
                    result = honda_suite.inspect(root, system, did, signal, 6, row['positive_echo'] + payload.hex())
                    self.assertEqual(result['decoded'],{'value':raw-40,'unit':'degC'})
