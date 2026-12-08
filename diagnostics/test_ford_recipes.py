from copy import deepcopy
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import coverage_cards, ford_recipes, mcp, references
from diagnostics.test_coverage_cards import card_fixture, standard_fixture


class FordRecipeTests(unittest.TestCase):
    def test_all_twelve_checkpoints_keep_103_separate_EPA_variants(self):
        rows = list(ford_recipes.records())
        configurations = [r['definition'] for r in rows if r['kind'] == 'ford_configuration_preparation']
        self.assertEqual(len(configurations), 103)
        self.assertEqual(len({r['EPA_id'] for r in configurations}), 103)
        self.assertEqual({(r['dataset'], r['year']) for r in configurations},
                         {(d, y) for d in ford_recipes.DATASETS for y in ford_recipes.YEARS})
        for row in configurations:
            self.assertIsNone(row['installed_engine_PCM_ROM'])
            self.assertEqual(len(row['standard_core']['requests']), 24)
            speed = next(r for r in row['standard_core']['read_definitions'] if r['request'] == '010C')
            self.assertEqual((speed['positive_echo'], speed['application_bytes_minimum'], speed['application_bytes_maximum']), ('410C', 4, 4))
            for request in ('0108', '0109'):
                trim = next(r for r in row['standard_core']['read_definitions'] if r['request'] == request)
                self.assertEqual((trim['application_bytes_minimum'], trim['application_bytes_maximum']), (3, 4))
                self.assertEqual(trim['signal_bytes'], 1)
            self.assertFalse(row['automatic_enhanced_polling'])
            self.assertTrue(all('ford-73' not in r['reference'] and 'ford-60' not in r['reference']
                                for r in row['enhanced_recipe_candidates']))
        claims = {r['EPA_id']: r['configuration'] for r in configurations}
        self.assertEqual(claims['42517']['displ'], '3.0')
        self.assertIn('Sport Trac', claims['21505']['model'])
        self.assertEqual(claims['16105']['model'], 'Lightning Pickup 2WD')

    def test_paging_and_exact_row_selection_never_mix_checkpoint_or_engine(self):
        first = ford_recipes.query('Ford-F-150', 2000)
        second = ford_recipes.query('Ford-F-150', 2000, offset=first['next_offset'])
        self.assertEqual((first['total'], len(first['configurations']), len(second['configurations'])), (12, 10, 2))
        self.assertIsNone(second['next_offset'])
        self.assertEqual(ford_recipes.query('Ford-F-150', 2000, '16100')['total'], 1)
        for args in [('Ford-Explorer', 2000, '16100'), ('Ford-F-150', 2005, '16100'),
                     ('Ford-F-150', 2000, '../16100'), ('Ford-F-150', True, None)]:
            with self.assertRaises(ValueError):
                ford_recipes.query(*args)

    def test_original_source_replay_keeps_conflicting_ECUs_separate(self):
        result = ford_recipes.audit()
        self.assertEqual(result['source_replay_cases'], 65)
        multi = [r for r in result['replays'] if len(r['per_ECU_candidates']) > 1]
        self.assertEqual(len(multi), 9)
        self.assertTrue(any(len({c['value'] for c in r['per_ECU_candidates']}) > 1 for r in multi))
        self.assertTrue(all(r['selected_vehicle_value'] is None for r in result['replays']))

    def test_exact_signed_layout_negative_wrong_echo_route_protocol_and_length(self):
        recipe = 'obdb:Ford-Explorer:EXPLORER_TOT'
        args = dict(recipe_id=recipe, protocol=6, transmit_id='7E0', response_ecu='7E8', application_response='621E1CFFE0')
        result = ford_recipes.inspect(**args)
        self.assertEqual(result['source_interpretation']['value'], -2)
        self.assertIsNone(result['selected_vehicle_value'])
        negative = ford_recipes.inspect(**dict(args, application_response='7F2278'))
        self.assertEqual(negative['source_interpretation']['status'], 'negative_response')
        for changes in [{'protocol': 1}, {'protocol': True}, {'transmit_id': '7E1'}, {'response_ecu': '7E9'},
                        {'application_response': '621674FFE0'}, {'application_response': '621E1CFF'},
                        {'application_response': '621E1CFFE000'}, {'application_response': '7F0178'}]:
            with self.assertRaises(ValueError):
                ford_recipes.inspect(**dict(args, **changes))

    def test_vendor_protocols_and_original_source_holds_are_not_overridden(self):
        def inspect(recipe, reply, protocol=1, tx='C410F1', ecu='C41110'):
            return ford_recipes.inspect(recipe, protocol, tx, ecu, reply)['source_interpretation']
        self.assertEqual(inspect('ford-pwm:tft', '6216740640')['value'], 200)
        self.assertEqual(inspect('ford-can:tft', '621E1C0500', 6, '7E0', '7E8')['value'], 176)
        self.assertEqual(inspect('ford-can:tft', '621E1CFFE0', 6, '7E0', '7E8')['status'], 'blocked_signedness_source_review')
        self.assertEqual(inspect('ford-pwm:flv', '6216C10010')['status'], 'blocked_source_review')
        for args in [('ford-pwm:tft', '6216740640FF', 1, 'C410F1', 'C41110'),
                     ('ford-pwm:tft', '6216740640', 6, '7E0', '7E8'),
                     ('ford-can:tft', '621E1C0500', 6, '7E0', '7E7')]:
            with self.assertRaises(ValueError):
                inspect(*args)

    def test_platform_identity_hints_do_not_become_installed_PCM_or_adjacent_years(self):
        explorer = ford_recipes.query('Ford-Explorer', 2020)['checkpoint']['definition']['identity']
        self.assertEqual(explorer['status'], 'platform_hints_only')
        self.assertEqual(len(explorer['platform_hints'][0]['firmware']), 19)
        self.assertNotIn('engine', {r['ecu'] for r in explorer['platform_hints'][0]['firmware']})
        for dataset, year in [('Ford-Explorer', 2025), ('Ford-F-150', 2025), ('Ford-F-150', 2000)]:
            row = ford_recipes.query(dataset, year)['checkpoint']['definition']['identity']
            self.assertEqual(row['platform_hints'], [])
            self.assertIsNone(row['installed_engine_PCM_ROM'])

    def test_source_tampering_and_symlinks_fail_before_lookup_or_numeric_decode(self):
        for failure in ['bytes', 'symlink', 'oversize', 'traversal']:
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as temp:
                target = Path(temp) / 'evidence'
                shutil.copytree(ford_recipes.EVIDENCE, target)
                name = 'Ford-F-150/default.json'
                path = target / name
                if failure == 'bytes':
                    path.write_bytes(path.read_bytes() + b' ')
                elif failure == 'symlink':
                    path.unlink()
                    path.symlink_to(ford_recipes.EVIDENCE / name)
                else:
                    manifest = json.loads((target / 'manifest.json').read_text())
                    if failure == 'oversize':
                        manifest['files'][name]['bytes'] = 3 * 1024 * 1024
                    else:
                        manifest['files']['../escape'] = deepcopy(manifest['files'][name])
                    (target / 'manifest.json').write_text(json.dumps(manifest))
                with patch.object(ford_recipes, 'EVIDENCE', target):
                    with self.assertRaises(ValueError):
                        ford_recipes.query('Ford-F-150', 2000)

    def test_cards_reference_exact_preparation_and_distinguish_other_source_snapshots(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root)
                coverage_cards.build(root)
                card = coverage_cards.query(root, 'Ford-F-150', 2000)
                preparation = card['ford_configuration_preparation']
                self.assertEqual(len(preparation['retained_EPA_ids']), 12)
                self.assertFalse(preparation['current_card_EPA_ids_match_bundle'])
                self.assertEqual(preparation['checkpoint_reference'], 'ford-checkpoint:Ford-F-150:2000')
                self.assertIsNone(coverage_cards.query(root, 'Toyota-Camry', 2000)['ford_configuration_preparation'])

    def test_MCP_and_reference_index_expose_same_exact_configuration(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            references.index(root)
            result = mcp.call('diagnostic_ford_configuration', {'dataset': 'Ford-F-150', 'year': 2000, 'epa_id': '16100'}, root)
            row = result['configurations'][0]
            indexed = references.search(root, row['key'], kind='ford_configuration_preparation')
            self.assertEqual(indexed, [row])
            numeric = mcp.call('diagnostic_ford_read_recipe', {'recipe_id': 'ford-pwm:tft', 'protocol': 1,
                'transmit_id': 'C410F1', 'response_ecu': 'C41110', 'application_response': '6216740640'}, root)
            self.assertEqual(numeric['source_interpretation']['value'], 200)
            self.assertIsNone(numeric['selected_vehicle_value'])
            with self.assertRaises(ValueError):
                mcp.call('diagnostic_ford_configuration', {'dataset': 'Ford-F-150', 'year': 2001}, root)


if __name__ == '__main__':
    unittest.main()
