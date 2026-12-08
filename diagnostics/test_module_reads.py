from copy import deepcopy
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import mcp, module_reads, references


class NamedModuleTests(unittest.TestCase):
    def test_reference_errata_are_hash_bound_and_visible_without_changing_originals(self):
        document = module_reads.cards()
        errata = document['reference_errata']
        self.assertEqual({e['id'] for e in errata['entries']}, {
            'opendbc-subaddress-payload-counts', 'opendbc-stale-drain-generator', 'opendbc-fuzzy-return-contract'})
        review = json.loads((module_reads.EVIDENCE / 'identity-review.json').read_bytes())
        for entry in errata['entries']:
            self.assertEqual(entry['source_sha256'], review['sources'][entry['source']]['sha256'])
        case = json.loads((module_reads.FUNCTIONS.parent / 'module-read-vectors.json').read_bytes())['cases'][0]
        self.assertEqual(module_reads.query(**case['arguments'])['reference_errata'], errata)
        for record in module_reads.records():
            self.assertEqual(record['definition']['reference_errata'], errata)
        with tempfile.TemporaryDirectory() as temporary:
            copied = Path(temporary) / 'evidence'; shutil.copytree(module_reads.EVIDENCE, copied)
            altered = deepcopy(errata); altered['entries'][0]['source_sha256'] = '0' * 64
            (copied / 'errata.json').write_text(json.dumps(altered))
            with patch.object(module_reads, 'EVIDENCE', copied), self.assertRaises(ValueError):
                module_reads.definitions()

    def test_source_and_simulator_vectors(self):
        cases = json.loads((module_reads.FUNCTIONS.parent / 'module-read-vectors.json').read_bytes())['cases']
        for case in cases:
            with self.subTest(case=case['name']):
                result = module_reads.query(**case['arguments'])
                for key, expected in case['expected'].items():
                    if key == 'candidate_values':
                        self.assertEqual({r['id']: r['value'] for r in result['numerical_candidates']}, expected)
                    else:
                        self.assertEqual(result[key], expected)
                for key in ('selected_value', 'installed_binding'):
                    self.assertIsNone(result[key])
                for key in ('trusted_physical', 'live_vehicle_connection', 'session_verified'):
                    self.assertFalse(result[key])
                self.assertEqual(len(result['source_functions_sha256']), 64)

    def test_four_separate_cards_preserve_cohort_and_source_configuration_boundaries(self):
        cards = module_reads.cards()['cards']
        self.assertEqual([r['module'] for r in cards], list(module_reads.MODULES))
        self.assertEqual([sum(r['kind'] == 'identity' for r in c['recipes']) for c in cards], [1, 1, 1, 1])
        self.assertEqual([sum(r['kind'] == 'dtc' for r in c['recipes']) for c in cards], [1, 1, 1, 1])
        for card in cards:
            self.assertIsNone(card['installed_binding'])
            self.assertFalse(card['physical_validation_required_for_preparation'])
            for recipe in card['recipes']:
                self.assertTrue(recipe['source'])
                self.assertIn('not_implemented', recipe['requirements']['phone_acquisition'])
                if recipe['kind'] == 'identity':
                    self.assertEqual(recipe['dataset'], 'Honda-Civic')
                    self.assertIsNone(recipe['source_year'])
                    self.assertEqual(recipe['request'], '22F181')
                if recipe['kind'] == 'dtc':
                    self.assertEqual(recipe['dataset'], 'Honda-Accord')
                    self.assertIn('simulator', recipe['source_configuration'])
        body = cards[-1]['recipes']
        self.assertNotEqual(next(r['transmit_id'] for r in body if r['kind'] == 'identity'),
                            next(r['transmit_id'] for r in body if r['kind'] == 'dtc'))

    def test_index_and_mcp_expose_same_cards_and_reject_arbitrary_commands(self):
        arguments = {k: None for k in ('recipe_id', 'protocol', 'transmit_id', 'response_ecu', 'session_action',
                                      'application_response', 'outcome', 'prerequisites')}
        arguments['operation'] = 'cards'
        self.assertEqual(mcp.call('diagnostic_module_reads', arguments, Path('/unused')), module_reads.cards())
        case = json.loads((module_reads.FUNCTIONS.parent / 'module-read-vectors.json').read_bytes())['cases'][0]
        for key, value in [('recipe_id', '14FFFFFF'), ('request', '27FF'), ('owner', 'another-owner')]:
            bad = deepcopy(case['arguments']); bad[key] = value
            with self.assertRaises(ValueError):
                mcp.call('diagnostic_module_reads', bad, Path('/unused'))
        for text in ('62 F18100', '0362F18100000000', 'x', '0' * 16386):
            bad = deepcopy(case['arguments']); bad['application_response'] = text
            if text == '0362F18100000000':
                self.assertEqual(mcp.call('diagnostic_module_reads', bad, Path('/unused'))['status'], 'malformed_or_wrong_echo')
            else:
                with self.assertRaises(ValueError): mcp.call('diagnostic_module_reads', bad, Path('/unused'))
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            references.index(root)
            rows = references.search(root, '', kind='named_module_function_card', limit=10)
            self.assertEqual(len(rows), 4)
            self.assertEqual({r['definition']['module'] for r in rows}, set(module_reads.MODULES))

    def test_retained_facts_and_primary_inputs_fail_closed_on_mutation_and_symlink(self):
        with tempfile.TemporaryDirectory() as temporary:
            copy = Path(temporary) / 'facts.json'
            original_digest = module_reads.cards()['source_functions_sha256']
            copy.write_bytes(module_reads.FUNCTIONS.read_bytes() + b' ')
            # A JSON formatting change changes version identity but not normalized semantics.
            with patch.object(module_reads, 'FUNCTIONS', copy):
                self.assertNotEqual(module_reads.cards()['source_functions_sha256'], original_digest)
            data = json.loads(copy.read_bytes()); data['operations'][0]['request'] = '14FFFFFF'
            copy.write_text(json.dumps(data))
            with patch.object(module_reads, 'FUNCTIONS', copy), self.assertRaises(ValueError): module_reads.definitions()
        for mode in ('mutation', 'symlink'):
            with tempfile.TemporaryDirectory() as temporary:
                copied = Path(temporary) / 'evidence'; shutil.copytree(module_reads.EVIDENCE, copied)
                path = copied / 'metrics/Toyota-Camry/LICENSE'
                if mode == 'mutation': path.write_bytes(path.read_bytes() + b'changed')
                else:
                    destination = Path(temporary) / 'license'; path.rename(destination); path.symlink_to(destination)
                with patch.object(module_reads, 'EVIDENCE', copied):
                    with self.assertRaises(ValueError): module_reads.definitions()


if __name__ == '__main__':
    unittest.main()
