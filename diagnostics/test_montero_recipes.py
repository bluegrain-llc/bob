import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import coverage_cards, mcp, montero_recipes as montero, references
from diagnostics.test_coverage_cards import card_fixture, standard_fixture


class MonteroTests(unittest.TestCase):
    def test_all_seven_years_and_twelve_EPA_rows_keep_identity_joins_separate(self):
        rows = list(montero.records())
        self.assertEqual(sum(r['kind'] == 'montero_configuration_preparation' for r in rows), 12)
        checkpoints = [r['definition'] for r in rows if r['kind'] == 'montero_checkpoint_preparation']
        self.assertEqual({r['year'] for r in checkpoints}, set(range(2000, 2007)))
        self.assertEqual(len(montero.query(2000)['configurations']), 3)
        self.assertEqual(montero.query(2000)['checkpoint']['definition']['manufacturer_controller_facts'], [])
        for checkpoint in checkpoints:
            self.assertIsNone(checkpoint['enhanced_read_transport'])
            self.assertIsNone(checkpoint['installed_binding'])
            self.assertEqual(set(checkpoint['missing_modules']), {'enhanced_engine','transmission','ABS','SRS','body'})
            self.assertEqual(checkpoint['aliases']['Montero_Sport'], 'separate_model')
        # Preserve the EPA RWD label: neither rewrite it nor join it to a PCM from a speed count.
        self.assertEqual(montero.query(2003,'19212')['configurations'][0]['definition']['configuration']['drive'], 'Rear-Wheel Drive')
        for args in [(1999,None),(True,None),(2005,'16373'),(2000,16373)]:
            with self.assertRaises(ValueError): montero.query(*args)

    def test_historical_labels_require_exact_controller_year_market_and_ROM(self):
        def identify(**changes):
            return montero.identify(**dict(dict(year=2005,market='US_unspecified',PCM_part='1860A014',engine_ROM='364818'),**changes))
        good = identify()
        self.assertEqual(good['status'], 'historical_label_match')
        self.assertEqual(good['matches'][0]['reprogramming_only_interface']['MB991855_12_to_13_pin'], True)
        self.assertFalse(good['AT_ROM_verified'])
        self.assertIsNone(good['signal_binding'])
        for changes in [dict(year=2006),dict(market='Puerto_Rico'),dict(PCM_part='8631A201'),dict(engine_ROM='364819')]:
            self.assertEqual(identify(**changes)['status'], 'no_exact_source_identity_match')
        self.assertEqual(identify(AT_ROM='364818')['status'], 'AT_ROM_mismatch_or_unlisted')
        self.assertEqual(montero.identify(2003,'US_unspecified','MN132637','B91843','B73212')['status'],'historical_label_match')
        self.assertEqual(montero.identify(2003,'US_unspecified','MN132637','B91843','B73308')['status'],'AT_ROM_mismatch_or_unlisted')
        self.assertEqual(montero.identify(2002,'US_unspecified','MR578464','B99210')['status'],'no_exact_source_identity_match')
        for changes in [dict(PCM_part='1860A01'),dict(engine_ROM='36481')]:
            if len(next(iter(changes.values()))) < 6:
                with self.assertRaises(ValueError): identify(**changes)
            else: self.assertEqual(identify(**changes)['status'],'no_exact_source_identity_match')

    def test_source_scalars_positive_negative_truncated_and_wrong_controller(self):
        def inspect(**changes):
            return montero.inspect(**dict(dict(recipe_id='libmut:rpm', request_hex='21', reply_hex='2120',controller='engine'),**changes))
        positive = inspect()
        self.assertEqual(positive['source_interpretation']['value'],1000)
        self.assertFalse(positive['wire_controller_identity_verified'])
        self.assertIsNone(positive['selected_vehicle_value'])
        self.assertEqual(inspect(reply_hex='',outcome='timeout')['source_interpretation']['status'],'timeout')
        self.assertEqual(inspect(reply_hex='',outcome='no_data')['source_interpretation']['value'],None)
        for reply in ('','21','212000','7F2111','212'):
            with self.assertRaises(ValueError): inspect(reply_hex=reply)
        for controller in ('transmission','ABS','SRS','body'):
            wrong=inspect(controller=controller)
            self.assertEqual(wrong['source_interpretation']['status'],'wrong_controller_scope')
            self.assertIsNone(wrong['source_interpretation']['value'])
        # Source never checks byte zero. Preserve the uncertainty instead of claiming an echo check.
        self.assertEqual(inspect(reply_hex='7F20')['source_interpretation']['value'],1000)
        self.assertFalse(inspect(reply_hex='7F20')['first_reply_byte_checked'])
        for changes in [dict(request_hex='22'),dict(outcome='timeout'),dict(recipe_id='libmut:transmission')]:
            with self.assertRaises(ValueError): inspect(**changes)

    def test_retained_macros_and_geometry_substantiate_source_only_formulas(self):
        _, payloads=montero.inputs()
        header=payloads['libmut/mut.h'].decode()
        code=payloads['libmut/mut_log.c'].decode()
        for recipe in montero.recipes():
            self.assertIn(recipe['source_macros'][0],header)
            self.assertIn(recipe['source_macros'][1],code)
            self.assertFalse(recipe['auto_execute'])
            self.assertIsNone(recipe['Montero_binding'])
            self.assertEqual(recipe['transport']['baud'],15625)
        self.assertIn('read(conn->fd, buf, 2)',code)
        self.assertIn('*rv = buf[1]',code)
        self.assertIn('Evo 8/9',payloads['libmut/requestID.xml'].decode())
        self.assertEqual(montero.inspect('libmut:timing','06','0628','engine')['source_interpretation']['value'],20)
        self.assertAlmostEqual(montero.inspect('libmut:battery','14','14C8','engine')['source_interpretation']['value'],14.66)
        self.assertAlmostEqual(montero.inspect('libmut:injector_pulse_width','29','290A','engine')['source_interpretation']['value'],2.56)

    def test_all_1024_scalar_values_match_executed_retained_C_source_oracle(self):
        _, payloads = montero.inputs()
        fixtures = json.loads(payloads['scalar-oracle.json'])
        self.assertEqual(len(fixtures), 1024)
        for fixture in fixtures:
            result = montero.inspect(fixture['recipe_id'], fixture['request_hex'], fixture['reply_hex'], 'engine')
            self.assertAlmostEqual(result['source_interpretation']['value'],fixture['expected'],delta=0.00001)
            self.assertIsNone(result['selected_vehicle_value'])

    def test_evidence_mutation_and_symlink_fail_closed(self):
        for mode in ('mutation','symlink'):
            with tempfile.TemporaryDirectory() as temp:
                copied=Path(temp)/'evidence';shutil.copytree(montero.EVIDENCE,copied)
                path=copied/'controller-facts.json'
                if mode=='mutation': path.write_bytes(path.read_bytes()+b'changed')
                else:
                    target=Path(temp)/'original';path.rename(target);path.symlink_to(target)
                with patch.object(montero,'EVIDENCE',copied),self.assertRaises(ValueError): montero.query(2005)

    def test_helper_reference_index_and_coverage_card_expose_exact_scope(self):
        args=dict(year=2005,market='US_unspecified',PCM_part='1860A014',engine_ROM='364818')
        self.assertEqual(mcp.call('diagnostic_montero_identity',args,Path('/unused'))['status'],'historical_label_match')
        self.assertEqual(mcp.call('diagnostic_montero_configuration',{'year':2000},Path('/unused'))['checkpoint']['key'],'montero-checkpoint:2000')
        self.assertEqual(mcp.call('diagnostic_montero_mut_source',dict(recipe_id='libmut:rpm',request_hex='21',reply_hex='2120',controller='engine'),Path('/unused'))['source_interpretation']['value'],1000)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);references.index(root)
            self.assertEqual(len(references.search(root,'Mitsubishi-Montero',kind='montero_checkpoint_preparation',limit=100)),7)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            with standard_fixture(root):
                card_fixture(root);coverage_cards.build(root)
                card=coverage_cards.query(root,'Mitsubishi-Montero',2000)
                self.assertIsNotNone(card['montero_configuration_preparation'])
                self.assertEqual(card['montero_configuration_preparation']['manufacturer_controller_fact_count'],0)
                self.assertIn('montero_recipes.py',json.loads((root/'coverage-card-summary.json').read_text())['input_sha256'])
