from contextlib import contextmanager
import hashlib
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
import zlib
from unittest.mock import patch

from diagnostics import catalog, mcp, toyota_catalog


@contextmanager
def fixture():
    """Generated layout facts; no OEM database or upstream code is required."""
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        folder = root / 'source'
        folder.mkdir()
        dbfile = folder / 'catalog.sqlite'
        with sqlite3.connect(dbfile) as db:
            db.executescript('''
                CREATE TABLE meta(key TEXT,value TEXT);
                INSERT INTO meta VALUES('schema','generated-v1'),('release','generated-release');
                CREATE TABLE ecus(region TEXT,category_id INTEGER,key TEXT,database_name TEXT,generation INTEGER);
                INSERT INTO ecus VALUES('NA',1,'engine','Generated.ddb',3),('EU',1,'engine','Generated.ddb',3),('NA',50,'other','Other.ddb',4);
                CREATE TABLE text_values(id INTEGER,value TEXT);
                INSERT INTO text_values VALUES(1,'Generated.ddb'),(2,'Temperature'),(3,'generated-layout'),(4,'degC'),(5,'sensor%_literal'),(6,'Different EU layout');
                CREATE TABLE legacy_freeze_entries(id INTEGER,definition_id INTEGER,source_id INTEGER,table_number INTEGER,record_number INTEGER);
                INSERT INTO legacy_freeze_entries VALUES(1,1,1,12,0),(2,2,1,12,1),(3,3,1,12,2);
                CREATE TABLE legacy_freeze_definitions(id INTEGER,name_id INTEGER,layout_id INTEGER,physical_id INTEGER,
                    monitor_key INTEGER,pid INTEGER,bit_start INTEGER,bit_end INTEGER,data_type INTEGER,
                    live_member INTEGER,freeze_member INTEGER,support_policy INTEGER,support_condition_key INTEGER,
                    support_condition_resolved INTEGER,support_count INTEGER,dynamic_count INTEGER,
                    exception_handler_flag INTEGER,exception_handler_id INTEGER,begin_condition INTEGER,slope_condition INTEGER);
                INSERT INTO legacy_freeze_definitions VALUES(1,2,3,1,114,180,0,15,2,1,0,0,0,1,0,0,0,0,0,0);
                INSERT INTO legacy_freeze_definitions VALUES(2,5,3,1,115,181,16,31,2,1,1,1,4,0,1,2,2,99,3,7);
                INSERT INTO legacy_freeze_definitions VALUES(3,6,3,1,116,182,8,23,2,1,1,0,0,1,0,0,0,0,0,0);
                CREATE TABLE freeze_physical_defs(id INTEGER,bit_width INTEGER,mul INTEGER,div INTEGER,offset INTEGER,decimal_point_count INTEGER,sign_mode INTEGER,unit_id INTEGER);
                INSERT INTO freeze_physical_defs VALUES(1,16,1,250,-40,0,0,1);
                CREATE TABLE freeze_units(id INTEGER,text_id INTEGER);
                INSERT INTO freeze_units VALUES(1,4);
            ''')
        membership = {'schema_version': 1, 'source_db_sha256': toyota_catalog.sha(dbfile),
                      'categories': {'NA:1': [1, 2], 'EU:1': [3]}}
        catalog.save(folder / 'memberships.json', membership)
        catalog.save(folder / 'readme.txt', b'Generated source evidence')
        hashes = {name: toyota_catalog.sha(folder / name) for name in ['catalog.sqlite', 'readme.txt']}
        review = {'source_id': 'generated-toyota', 'repository': 'generated/fixture', 'commit': '0' * 40,
                  'folder': 'source', 'database': 'catalog.sqlite', 'hashes': hashes,
                  'membership_file': 'memberships.json', 'membership_sha256': toyota_catalog.sha(folder / 'memberships.json'),
                  'membership_categories': 2, 'database_schema': 'generated-v1', 'source_release': 'generated-release',
                  'source_counts': {'ecus': 3, 'legacy_freeze_entries': 3}, 'region_ECU_rows': {'NA': 2, 'EU': 1},
                  'selected_entries': [{'region': 'NA', 'category_id': 1, 'entry_id': 1}],
                  'reuse': 'Generated test evidence', 'limits': 'Metadata, not executable measurements or vehicle fitment'}
        catalog.save(folder / 'metadata.json', {k: review[k] for k in ['repository', 'commit', 'hashes']})
        review_path = root / 'review.json'
        catalog.save(review_path, review)
        with patch.object(toyota_catalog, 'REVIEW_PATH', review_path):
            yield root, folder, review, review_path


class ToyotaCatalogTests(unittest.TestCase):
    def test_exact_membership_prevents_cross_region_or_category_layout_selection(self):
        with fixture() as (root, _, _, _):
            self.assertEqual([r['entry_id'] for r in toyota_catalog.search(root, 'NA', 1)], [1, 2])
            self.assertEqual([r['entry_id'] for r in toyota_catalog.search(root, 'EU', 1)], [3])
            self.assertEqual(toyota_catalog.search(root, 'NA', 50), [])
            for region, category, entry in [('NA', 1, 3), ('EU', 1, 1), ('NA', 50, 1)]:
                with self.assertRaisesRegex(ValueError, 'not a member'):
                    toyota_catalog.search(root, region, category, entry_id=entry)

    def test_coefficients_and_gates_remain_facts_without_invented_service_or_value(self):
        with fixture() as (root, _, _, _):
            rows = toyota_catalog.search(root, 'NA', 1)
            first, gated = rows
            self.assertEqual([first[k] for k in ['source_pid', 'bit_start', 'bit_end', 'mul', 'div', 'offset']],
                             [180, 0, 15, 1, 250, -40])
            for row in rows:
                for key in ['bit_order', 'wire_request', 'response_prefix', 'value', 'source_service_binding',
                            'conversion_execution', 'healthy_assessment', 'support_condition_interpretation']:
                    self.assertIsNone(row[key])
                self.assertFalse(row['auto_execute'])
                self.assertFalse(row['vehicle_verified'])
            self.assertEqual([gated[k] for k in ['support_condition_key', 'dynamic_count', 'exception_handler_id',
                                               'begin_condition', 'slope_condition']], [4, 2, 99, 3, 7])

    def test_search_literals_and_input_bounds_do_not_expand_results(self):
        with fixture() as (root, _, _, _):
            self.assertEqual([r['entry_id'] for r in toyota_catalog.search(root, 'NA', 1, query='%_')], [2])
            self.assertEqual(toyota_catalog.search(root, 'NA', 1, query="' OR 1=1 --"), [])
            for change in [{'region': 'US'}, {'category_id': True}, {'category_id': 0}, {'entry_id': True},
                           {'limit': 21}, {'limit': False}, {'query': 'x' * 129}]:
                with self.assertRaises(ValueError):
                    toyota_catalog.search(root, **({'region': 'NA', 'category_id': 1} | change))

    def test_inventory_and_selected_references_do_not_count_metrics_or_fitment(self):
        with fixture() as (root, _, _, _):
            inventory = toyota_catalog.inventory(root)
            self.assertEqual(inventory['unique_legacy_entry_ids'], 3)
            self.assertFalse(inventory['generation_is_model_year'])
            self.assertFalse(inventory['measurement_interpretation_implemented'])
            records = list(toyota_catalog.records(root))
            self.assertEqual([r['kind'] for r in records], ['toyota_catalog_inventory_reference', 'toyota_legacy_signal_reference'])
            self.assertEqual(records[1]['key'], 'toyota-catalog:NA:1:1')

    def test_changed_database_notice_membership_and_metadata_are_rejected(self):
        for target in ['catalog.sqlite', 'readme.txt', 'memberships.json', 'metadata.json']:
            with self.subTest(target=target), fixture() as (root, folder, _, _):
                path = folder / target
                path.write_bytes(path.read_bytes() + b'changed')
                with self.assertRaises((ValueError, json.JSONDecodeError)):
                    toyota_catalog.search(root, 'NA', 1)

    def test_repinning_invalid_membership_does_not_bypass_provenance_or_shape(self):
        for change in [{'source_db_sha256': 'f' * 64}, {'categories': {'NA:1': [True], 'EU:1': [3]}},
                       {'categories': {'NA:1': [1, 1], 'EU:1': [3]}}]:
            with self.subTest(change=change), fixture() as (root, folder, review, review_path):
                path = folder / 'memberships.json'
                data = json.loads(path.read_bytes()) | change
                catalog.save(path, data)
                review['membership_sha256'] = toyota_catalog.sha(path)
                catalog.save(review_path, review)
                with self.assertRaisesRegex(ValueError, 'membership'):
                    toyota_catalog.search(root, 'NA', 1)

    def test_mcp_exposes_only_bounded_layout_lookup_and_preserves_read_only_files(self):
        with fixture() as (root, folder, _, _):
            before = {p.name: toyota_catalog.sha(p) for p in folder.iterdir()}
            args = {'region': 'NA', 'category_id': 1, 'entry_id': 1, 'limit': 1}
            rows = mcp.call('diagnostic_toyota_legacy_signals', args, root)
            self.assertEqual(rows, toyota_catalog.search(root, **args))
            self.assertIsNone(rows[0]['value'])
            for extra in [{'request': '01B4'}, {'execute': True}, {'application_response': '41B47FFF'}]:
                with self.assertRaises(ValueError):
                    mcp.call('diagnostic_toyota_legacy_signals', args | extra, root)
            self.assertEqual(before, {p.name: toyota_catalog.sha(p) for p in folder.iterdir()})

    def test_fetch_reuses_pins_and_checks_download_before_publication(self):
        with fixture() as (root, folder, _, _):
            with patch('urllib.request.urlopen') as network, patch.object(toyota_catalog, 'build_memberships', return_value={'generated': True}):
                self.assertEqual(toyota_catalog.fetch(root), {'generated': True})
                network.assert_not_called()
            path = folder / 'readme.txt'
            path.unlink()
            with patch('urllib.request.urlopen', return_value=io.BytesIO(b'changed')), patch.object(toyota_catalog, 'build_memberships') as build:
                with self.assertRaisesRegex(ValueError, 'download disagrees'):
                    toyota_catalog.fetch(root)
                self.assertFalse(path.exists())
                self.assertFalse(path.with_suffix('.txt.download').exists())
                build.assert_not_called()
            with patch('urllib.request.urlopen', return_value=io.BytesIO(b'Generated source evidence')), patch.object(toyota_catalog, 'build_memberships', return_value={'generated': True}):
                self.assertEqual(toyota_catalog.fetch(root), {'generated': True})
                self.assertEqual(path.read_bytes(), b'Generated source evidence')

    def test_membership_builder_reproduces_numeric_source_and_preserves_prior_on_mismatch(self):
        with fixture() as (root, folder, review, review_path):
            dbfile = folder / 'catalog.sqlite'
            with sqlite3.connect(dbfile) as db:
                db.executescript('''ALTER TABLE ecus ADD COLUMN catalog_member TEXT;
                    UPDATE ecus SET catalog_member=region||'/'||category_id;
                    CREATE TABLE source_documents(id INTEGER,member TEXT);
                    INSERT INTO source_documents VALUES(1,'NA/1'),(2,'EU/1');
                    CREATE TABLE ecu_catalog_bindings(document_id INTEGER,definition_id INTEGER);
                    INSERT INTO ecu_catalog_bindings VALUES(1,1),(2,2);
                    CREATE TABLE ecu_catalog_definitions(id INTEGER,data BLOB);''')
                for definition, members in [(1, [1, 2]), (2, [3])]:
                    body = {'legacy_records': [{'kind': 'pid', 'key': 0}] + [{'$legacy_freeze_signal': i} for i in members]}
                    db.execute('INSERT INTO ecu_catalog_definitions VALUES(?,?)', (definition, zlib.compress(json.dumps(body).encode())))
            review['hashes']['catalog.sqlite'] = toyota_catalog.sha(dbfile)
            catalog.save(review_path, review)
            path = folder / 'memberships.json'
            before = path.read_bytes()
            with self.assertRaisesRegex(ValueError, 'extraction disagrees'):
                toyota_catalog.build_memberships(root)
            self.assertEqual(path.read_bytes(), before)
            expected = {'schema_version': 1, 'source_db_sha256': review['hashes']['catalog.sqlite'],
                        'categories': {'EU:1': [3], 'NA:1': [1, 2]},
                        'limits': 'Source memberships only; repeated categories/regions do not establish independent definitions, model-year or ECU availability.'}
            data = (json.dumps(expected, separators=(',', ':')) + '\n').encode()
            review['membership_sha256'] = hashlib.sha256(data).hexdigest()
            catalog.save(review_path, review)
            result = toyota_catalog.build_memberships(root)
            self.assertEqual(result['categories'], 2)
            self.assertEqual(path.read_bytes(), data)
            (folder / 'readme.txt').write_bytes(b'changed source')
            with self.assertRaisesRegex(ValueError, 'source changed'):
                toyota_catalog.build_memberships(root)
            self.assertEqual(path.read_bytes(), data)


if __name__ == '__main__':
    unittest.main()
