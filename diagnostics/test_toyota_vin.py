from contextlib import contextmanager
import json
import sqlite3
import unittest
from unittest.mock import patch

from diagnostics import catalog, mcp, toyota_catalog, toyota_vehicle, toyota_vin
from diagnostics.test_toyota_vehicle import fixture as vehicle_fixture

VIN = '123456789ABCDEFGH'


def row(vehicle_type=100, category_id=372, route_selector=17, flags=0, prefix=VIN[:11]):
    return dict(category_id=category_id, route_selector=route_selector, vehicle_type=vehicle_type,
                flags=flags, vin_prefix_hex=prefix.encode().hex())


def args(**changes):
    return dict(region='NA', vin=VIN, category_id=None, route_selector=None, offset=0) | changes


@contextmanager
def fixture(rows=None):
    with vehicle_fixture() as (root, folder, vehicle_review, base_repin):
        path = root / 'vin-review.json'
        review = json.loads(toyota_vin.REVIEW_PATH.read_bytes())
        review.update({k: vehicle_review[k] for k in ('source_id', 'repository', 'commit', 'folder')})
        review['source_part_sha256'] = dict.fromkeys(toyota_vin.REGIONS, 'generated-parts-not-upstream')
        document = {'schema_version': 1, 'source_part_sha256': review['source_part_sha256'],
                    'regions': rows if rows is not None else {'NA': [row()], 'EU': [row()], 'JP': []}}
        def repin():
            base_repin()
            base = json.loads(toyota_catalog.REVIEW_PATH.read_bytes())
            review['vehicle_review_sha256'] = toyota_catalog.sha(toyota_vehicle.REVIEW_PATH)
            document['source_db_sha256'] = base['hashes'][base['database']]
            catalog.save(folder / review['decision_file'], document)
            review['decision_sha256'] = toyota_catalog.sha(folder / review['decision_file'])
            review['region_row_counts'] = {r: len(x) for r, x in document['regions'].items()}
            catalog.save(path, review)
        repin()
        with patch.object(toyota_vin, 'REVIEW_PATH', path):
            yield root, folder, review, document, repin


class ToyotaVinTests(unittest.TestCase):
    def test_upstream_wildcard_example_and_every_position_independently(self):
        with fixture() as (root, _, _, doc, repin):
            doc['regions']['NA'] = [row(flags=1, prefix='023456789AB')]
            repin()
            result = toyota_vin.inspect(root, **args())
            self.assertEqual(result['results'][0]['wildcard_positions_zero_based'], [0])
            self.assertEqual(result['candidate_vehicle_type'], 100)
            for i in range(11):
                prefix = VIN[:i] + 'Z' + VIN[i+1:11]
                doc['regions']['NA'] = [row(prefix=prefix, flags=1 << i)]
                repin()
                self.assertEqual(toyota_vin.inspect(root, **args())['total_entries'], 1)
                doc['regions']['NA'][0]['flags'] = 0
                repin()
                self.assertEqual(toyota_vin.inspect(root, **args())['total_entries'], 0)

    def test_source_candidate_is_not_fitment_and_suffix_is_unused(self):
        with fixture() as (root, *_):
            result = toyota_vin.inspect(root, **args(vin=VIN[:11] + 'ZZZZZZ'))
            self.assertEqual(result['candidate_status'], 'unique_source_vehicle_candidate')
            self.assertIsNone(result['installed_ECU_binding'])
            self.assertIsNone(result['results'][0]['link']['vehicle']['model_year'])
            self.assertFalse(result['vin_context']['check_digit_validated'])
            self.assertNotIn(VIN[:11], json.dumps(result))
            self.assertEqual(result['results'][0]['link']['matching_connection_count'], 2)

    def test_zero_unknown_target_and_missing_chain_prevent_candidate(self):
        cases = [row(vehicle_type=0), row(vehicle_type=60000), row(category_id=1),
                 row(category_id=999, route_selector=18), row(route_selector=18)]
        for unresolved in cases:
            with self.subTest(row=unresolved), fixture({'NA': [row(), unresolved], 'EU': [], 'JP': []}) as (root, *_):
                result = toyota_vin.inspect(root, **args())
                self.assertEqual(result['total_entries'], 2)
                self.assertEqual(result['unresolved_matched_rows'], 1)
                self.assertIsNone(result['candidate_vehicle_type'])
                self.assertEqual(result['candidate_status'], 'unresolved_source_links')

    def test_duplicates_pagination_and_region_ownership(self):
        with fixture({'NA': [row()] * 21 + [row(vehicle_type=0)], 'EU': [row()], 'JP': []}) as (root, *_):
            page = toyota_vin.inspect(root, **args())
            self.assertEqual(page['next_offset'], 20)
            self.assertEqual(page['total_entries'], 22)
            self.assertEqual([r['source_row'] for r in page['results']], list(range(20)))
            self.assertEqual(page['candidate_status'], 'unresolved_source_links')
            last = toyota_vin.inspect(root, **args(offset=20))
            self.assertEqual(len(last['results']), 2)
            self.assertIsNone(last['next_offset'])
            eu = toyota_vin.inspect(root, **args(region='EU'))
            self.assertEqual(eu['results'][0]['link']['matching_connection_count'], 1)
            jp = toyota_vin.inspect(root, **args(region='JP'))
            self.assertEqual(jp['candidate_status'], 'no_source_pattern_match')

    def test_multiple_valid_targets_never_select_first(self):
        with fixture({'NA': [row(), row(vehicle_type=102)], 'EU': [], 'JP': []}) as (root, folder, _, _, repin):
            with sqlite3.connect(folder / 'catalog.sqlite') as db:
                db.execute('INSERT INTO vehicle_definitions VALUES(100,1,102,1000,1)')
                db.execute('INSERT INTO vehicle_install_references VALUES(100,0,10)')
            repin()
            result = toyota_vin.inspect(root, **args())
            self.assertEqual(result['candidate_status'], 'multiple_source_vehicle_candidates')
            self.assertEqual(result['distinct_known_source_vehicle_types'], 2)
            self.assertIsNone(result['candidate_vehicle_type'])

    def test_exact_category_selector_pair_and_unknown_flags(self):
        with fixture({'NA': [row(flags=2048), row(category_id=1)], 'EU': [], 'JP': []}) as (root, *_):
            result = toyota_vin.inspect(root, **args(category_id=372, route_selector=17))
            self.assertEqual(result['total_entries'], 1)
            self.assertEqual(result['results'][0]['unknown_flag_bits'], 2048)
            self.assertEqual(result['candidate_vehicle_type'], 100)

    def test_fixed_zero_is_literal_and_impossible_prefix_is_retained_in_inventory(self):
        with fixture({'NA': [row(prefix='0' + VIN[1:11]), row(prefix='I' + VIN[1:11])], 'EU': [], 'JP': []}) as (root, *_):
            self.assertEqual(toyota_vin.inspect(root, **args())['total_entries'], 0)
            self.assertEqual(toyota_vin.inspect(root, **args(vin='0' + VIN[1:]))['total_entries'], 1)
            inventory = toyota_vin.inventory(root)['counts']['NA']
            self.assertEqual(inventory['source_rows'], 2)
            self.assertEqual(inventory['fixed_prefix_incompatible_with_VIN_syntax'], 1)

    def test_MCP_strict_arguments_and_VIN_syntax(self):
        with fixture() as (root, *_):
            self.assertEqual(mcp.call('diagnostic_toyota_vin', args(), root), toyota_vin.inspect(root, **args()))
            for change in ({'vin': '0'*17}, {'vin': VIN.lower()}, {'vin': VIN[:16]}, {'vin': VIN+'A'},
                           {'vin': VIN.replace('A', 'I')}, {'vin': VIN.replace('A', 'O')}, {'vin': VIN.replace('A', 'Q')},
                           {'vin': 'é'*17}, {'category_id': 0, 'route_selector': 17}, {'category_id': 372},
                           {'route_selector': 17}, {'category_id': True, 'route_selector': 17},
                           {'category_id': 372, 'route_selector': 256}, {'offset': -1}, {'offset': True},
                           {'execute': True}, {'owner': 'someone'}, {'region': 'US'}, {'year': 2000}):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    mcp.call('diagnostic_toyota_vin', args(**change), root)
            for key in args():
                a = args(); del a[key]
                with self.subTest(missing=key), self.assertRaises(ValueError):
                    mcp.call('diagnostic_toyota_vin', a, root)

    def test_review_artifact_and_graph_integrity(self):
        with fixture() as (root, folder, review, doc, repin):
            path = folder / review['decision_file']
            raw = path.read_bytes(); path.write_bytes(raw + b' ')
            with self.assertRaises(ValueError): toyota_vin.inspect(root, **args())
            path.write_bytes(raw)
            path.unlink(); path.symlink_to(root / 'vin-review.json')
            with self.assertRaises(ValueError): toyota_vin.inspect(root, **args())
            path.unlink(); repin()
            doc['regions']['NA'][0]['vin_prefix_hex'] = '00'
            repin()
            with self.assertRaises(ValueError): toyota_vin.inspect(root, **args())
        with fixture() as (root, folder, _, _, repin):
            with sqlite3.connect(folder / 'catalog.sqlite') as db:
                db.execute('DELETE FROM install_set_members WHERE definition_id=1 AND position=1')
            repin()
            with self.assertRaises(ValueError): toyota_vin.inspect(root, **args())


if __name__ == '__main__':
    unittest.main()
