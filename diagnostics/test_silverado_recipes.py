from copy import deepcopy
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import coverage_cards, gm_identity, mcp, references, silverado_recipes as recipes
from diagnostics.test_coverage_cards import card_fixture, standard_fixture


def frame(raw):
    return raw + f'{gm_identity.j1850_crc(bytes.fromhex(raw)):02X}'


def identity(os_id, block='0A'):
    return frame('6CF0107C' + block + f'{os_id:08X}')


class SilveradoRecipesTests(unittest.TestCase):
    def test_six_checkpoints_preserve_116_engine_transmission_claims_and_missing_modules(self):
        rows = list(recipes.records())
        configs = [r['definition'] for r in rows if r['kind'] == 'silverado_configuration_preparation']
        self.assertEqual(len(configs), 116)
        self.assertEqual(len({r['EPA_id'] for r in configs}), 116)
        counts = {year: sum(r['year'] == year for r in configs) for year in recipes.YEARS}
        self.assertEqual(counts, {2000: 12, 2005: 19, 2010: 11, 2015: 14, 2020: 27, 2025: 33})
        self.assertTrue(any(r['configuration']['fuelType1'] == 'Diesel' for r in configs))
        for row in configs:
            self.assertIsNone(row['installed_controller_OS'])
            self.assertFalse(row['automatic_enhanced_polling'])
            self.assertEqual(len(row['standard_core']['requests']), 24)
            self.assertEqual(row['module_support']['ABS_ESC'], 'unresolved_no_exact_controller_recipe')
            self.assertIn('trany', row['configuration'])
        controllers = [r['definition'] for r in rows if r['kind'] == 'silverado_controller_source']
        self.assertEqual(len(controllers), 141)
        self.assertEqual(sum(r['controller_family'] == 'P01' for r in controllers), 88)
        self.assertEqual(sum(r['controller_family'] == 'P59' for r in controllers), 53)
        checkpoint = recipes.query(2005)['checkpoint']['definition']
        self.assertIn('Class2', checkpoint['protocol_semantics'])
        self.assertIn('logger', checkpoint['protocol_semantics'])

    def test_exact_P01_P59_identity_qualifies_source_recipe_without_engine_fitment(self):
        for os_id, family in [(12593358, 'P01'), (12587603, 'P59')]:
            row = recipes.controller_read('EngineSpeed', identity(os_id), frame('6CF01062000C1F40'), controller_family=family)
            self.assertEqual(row['status'], 'source_response_interpreted')
            self.assertEqual(row['metric']['decoded']['value'], 2000)
            self.assertEqual(row['read_request']['payload'], '22000C01')
            self.assertIsNone(row['selected_vehicle_value'])
            self.assertEqual(row['installed_configuration_binding'], 'unresolved')
            if family == 'P59':
                self.assertIn('source_description_and_service_number_disagree', row['source_controller_matches'][0]['issues'])
        tft = recipes.controller_read('TransmissinonFluidTemperature', identity(12593358), frame('6CF0106219407D'))
        self.assertEqual(tft['metric']['decoded']['value'], 85)
        self.assertEqual(tft['selected_unit'], 'C')
        raw = recipes.controller_read('TransmissionOilTemperature', identity(12593358), frame('6CF0106219F37D'))
        self.assertEqual((raw['metric']['decoded']['value'], raw['selected_unit']), (125, 'Raw'))

    def test_identity_unknown_zero_ambiguous_negative_and_claim_conflict_never_decode_metric(self):
        for capture in [identity(0), identity(0xFFFFFFFF), identity(12345678), identity(12593358) + '\n' + identity(12587603),
                        frame('6CF0107F3C31'), 'NO DATA', frame('6CF0107C0400C02ACE')]:
            result = recipes.controller_read('EngineSpeed', capture, 'retained but not interpreted')
            self.assertEqual(result['status'], 'unresolved_controller_identity')
            self.assertIsNone(result['metric'])
            self.assertEqual(result['uninterpreted_metric_capture'], 'retained but not interpreted')
        conflict = recipes.controller_read('EngineSpeed', identity(12593358), controller_family='P59')
        self.assertEqual(conflict['status'], 'controller_claim_disagrees_with_exact_source_OS')
        for changes in [{'protocol': 6}, {'protocol': True}, {'parameter': 'arbitrary'}, {'controller_family': 'P04'}]:
            with self.assertRaises(ValueError):
                recipes.controller_read(**dict({'parameter': 'EngineSpeed', 'identity_capture': identity(12593358)}, **changes))
        bad_crc = identity(12593358)[:-2] + '00'
        with self.assertRaises(ValueError):
            recipes.controller_read('EngineSpeed', bad_crc)

    def test_fallback_is_explicit_only_after_exact_FFFFFFFF_and_uses_engine_block(self):
        result = recipes.controller_read('ECTSensor', identity(0xFFFFFFFF), frame('6CF0106200057D'),
                                         fallback_capture=identity(12593358, '0B'))
        self.assertEqual(result['os_id'], '12593358')
        self.assertEqual(result['source_OS_origin'], '3C0B_source_fallback_after_FFFFFFFF')
        self.assertEqual(result['metric']['decoded']['value'], 85)
        for primary in [identity(12593358), 'NO DATA', identity(0xFFFFFFFF) + '\n' + identity(0xFFFFFFFF)]:
            with self.assertRaises(ValueError):
                recipes.controller_read('ECTSensor', primary, fallback_capture=identity(12593358, '0B'))
        wrong_block = recipes.controller_read('ECTSensor', identity(0xFFFFFFFF), fallback_capture=identity(12593358))
        self.assertIsNone(wrong_block['metric'])
        self.assertEqual(wrong_block['status'], 'unresolved_controller_identity')

    def test_VPW_CRC_echo_length_negative_duplicates_and_source_unit_are_preserved(self):
        for raw in ['6CF01862000C1F40', '6CF01062000C1F', '6CF01062000C1F4000']:
            with self.assertRaises(ValueError):
                recipes.controller_read('EngineSpeed', identity(12593358), frame(raw))
        wrong_echo = recipes.controller_read('EngineSpeed', identity(12593358), frame('6CF01062000D64'))
        self.assertEqual(wrong_echo['metric']['status'], 'does_not_match_request')
        negative = recipes.controller_read('EngineSpeed', identity(12593358), frame('6CF0107F2278'))
        self.assertEqual(negative['metric']['status'], 'negative_response')
        duplicate = recipes.controller_read('EngineSpeed', identity(12593358), '\n'.join([frame('6CF01062000C1F40')] * 2))
        self.assertEqual(duplicate['metric']['status'], 'ambiguous_response')
        self.assertIsNone(duplicate['metric']['decoded'])
        with self.assertRaises(ValueError):
            recipes.controller_read('ECTSensor', identity(12593358), unit='Kelvin')

    def test_CAN_routes_signed_geometry_debug_and_compact_route_holds_stay_distinct(self):
        args = dict(recipe_id='obdb:Chevrolet-Silverado-1500:SILVERADO1500_ATF_T', year=2020,
                    protocol=6, transmit_id='7E2', response_ecu='7EA', application_response='6219407D')
        result = recipes.inspect_can(**args)
        self.assertEqual(result['source_interpretation']['value'], 85)
        self.assertIsNone(result['selected_vehicle_value'])
        for changes in [{'protocol': 2}, {'protocol': True}, {'transmit_id': '7E0'}, {'response_ecu': '7E8'},
                        {'application_response': '621940'}, {'application_response': '6219407DFF'}, {'application_response': '6200057D'}]:
            with self.assertRaises(ValueError):
                recipes.inspect_can(**dict(args, **changes))
        negative = recipes.inspect_can(**dict(args, application_response='7F2231'))
        self.assertEqual(negative['status'], 'negative_response')
        signed = recipes.inspect_can('obdb:Chevrolet-Silverado-1500:SILVERADO1500_TRANS_ISS', 2020, 6, '7E2', '7EA', '621941FFFC')
        self.assertEqual(signed['source_interpretation']['value'], -1)
        held = recipes.inspect_can('obdb:Chevrolet-Silverado:SILVERADO_ATF_T_VAR_1', 2005, 6, '7E0', '7E8', '6219407D')
        self.assertEqual(held['source_state'], 'held_source_debug')
        with self.assertRaises(ValueError):
            recipes.inspect_can('obdb:Chevrolet-Silverado-1500:SILVERADO1500_TFT', 2020, 7, 'DA18', '2AF118', '6219407D')

    def test_RAM_locations_are_exact_OS_references_without_executable_requests(self):
        rows = [r['definition'] for r in recipes.records() if r['kind'] == 'silverado_RAM_reference']
        self.assertTrue(any(any(v['os'] == '12593358' for v in r['source_os_locations']) for r in rows))
        self.assertTrue(any(any(v['os'] == '12587603' for v in r['source_os_locations']) for r in rows))
        self.assertTrue(any(r['status'] == 'held_source_XML_fragment_unreviewed' for r in rows))
        self.assertTrue(all(not r['auto_execute'] and 'read_request' not in r for r in rows))

    def test_original_source_replay_and_checkpoint_EPA_selection_do_not_invent_identity(self):
        report = recipes.audit()
        self.assertEqual(report['EPA_configurations'], 116)
        self.assertEqual(len(report['source_replays']), 6)
        self.assertEqual({r['source_year'] for r in report['source_replays']}, {2014, 2020, 2021})
        self.assertTrue(all(r['selected_vehicle_value'] is None for r in report['source_replays']))
        first = recipes.query(2000)
        second = recipes.query(2000, offset=first['next_offset'])
        self.assertEqual((len(first['configurations']), len(second['configurations'])), (10, 2))
        epa_id = first['configurations'][0]['definition']['EPA_id']
        self.assertEqual(recipes.query(2000, epa_id)['total'], 1)
        for year, eid in [(2005, epa_id), (True, None), (2000, '../invalid')]:
            with self.assertRaises(ValueError):
                recipes.query(year, eid)

    def test_tamper_symlink_path_and_size_fail_before_read_qualification(self):
        for failure in ['bytes', 'symlink', 'traversal', 'oversize']:
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as tmp:
                target = Path(tmp) / 'evidence'
                shutil.copytree(recipes.EVIDENCE, target)
                file = 'PcmHammer/' + gm_identity.PATH
                path = target / file
                if failure == 'bytes':
                    path.write_bytes(path.read_bytes() + b' ')
                elif failure == 'symlink':
                    path.unlink()
                    path.symlink_to(recipes.EVIDENCE / file)
                else:
                    manifest = json.loads((target / 'manifest.json').read_text())
                    if failure == 'traversal':
                        manifest['files']['../invalid'] = deepcopy(manifest['files'][file])
                    else:
                        manifest['files'][file]['bytes'] = 3 * 1024 * 1024
                    (target / 'manifest.json').write_text(json.dumps(manifest))
                with patch.object(recipes, 'EVIDENCE', target), self.assertRaises(ValueError):
                    recipes.controller_read('EngineSpeed', identity(12593358))

    def test_card_MCP_and_native_reference_lookup_share_exact_preparation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            references.index(root)
            checkpoint = recipes.query(2000)
            row = checkpoint['configurations'][0]
            found = references.search(root, row['key'], kind='silverado_configuration_preparation')
            self.assertEqual(found, [row])
            self.assertEqual(mcp.call('diagnostic_silverado_configuration', {'year': 2000}, root), checkpoint)
            call = mcp.call('diagnostic_silverado_controller_read', {'parameter': 'EngineSpeed', 'identity_capture': identity(12593358),
                            'metric_capture': frame('6CF01062000C1F40')}, root)
            self.assertEqual(call['metric']['decoded']['value'], 2000)
            with tempfile.TemporaryDirectory() as card_temp:
                card_root = Path(card_temp)
                with standard_fixture(card_root):
                    card_fixture(card_root)
                    coverage_cards.build(card_root)
                    card = coverage_cards.query(card_root, 'Chevrolet-Silverado', 2000)
                    self.assertEqual(card['silverado_configuration_preparation']['checkpoint_reference'], 'silverado-checkpoint:2000')
                    self.assertFalse(card['silverado_configuration_preparation']['current_card_EPA_ids_match_bundle'])
                    self.assertIsNone(coverage_cards.query(card_root, 'Ford-F-150', 2000)['silverado_configuration_preparation'])
