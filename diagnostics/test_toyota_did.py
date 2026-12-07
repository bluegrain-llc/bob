from contextlib import closing, contextmanager
import json
import sqlite3
import unittest
from unittest.mock import patch
import zlib

from diagnostics import catalog, mcp, toyota_catalog, toyota_did
from diagnostics.test_toyota_catalog import fixture as base_fixture


@contextmanager
def fixture():
    with base_fixture() as (root, folder, base, base_path):
        dbfile = folder / base['database']
        with closing(sqlite3.connect(dbfile)) as db, db:
            db.executescript('''
                ALTER TABLE ecus ADD COLUMN catalog_member TEXT;
                INSERT INTO ecus VALUES('NA',372,'engine_p5','GeneratedP5.ddb',20,'NA/372'),
                    ('EU',372,'engine_p5','GeneratedP5.ddb',20,'EU/372'),
                    ('NA',395,'mg','GeneratedMG.ddb',20,'NA/395');
                INSERT INTO text_values VALUES(10,'p5-linear-msb0-v1'),(11,'p6-native-msb0-u32-v1'),
                    (20,'Temperature'),(21,'Signed'),(22,'Nibble'),(23,'State'),(24,'Unitless'),
                    (25,'Modern'),(26,'sensor%_literal'),(30,'℃'),(31,'V');
                CREATE TABLE signal_labels(id INTEGER,monitor_key INTEGER,name_id INTEGER,bit_start INTEGER,bit_end INTEGER);
                INSERT INTO signal_labels VALUES(1,7,20,0,15),(2,8,21,0,15),(3,9,22,3,14),
                    (4,10,23,0,0),(5,11,24,0,7),(6,12,25,0,15),(7,13,26,0,7);
                CREATE TABLE signal_pattern_sets(id INTEGER,entry_count INTEGER);
                INSERT INTO signal_pattern_sets VALUES(1,0),(2,2);
                CREATE TABLE signal_monitors(id INTEGER,label_id INTEGER);
                CREATE TABLE signal_definitions(id INTEGER,generation INTEGER,label_id INTEGER,
                    alternate_did INTEGER,decoder_id INTEGER,mul INTEGER,div INTEGER,offset INTEGER,
                    decimal_point_count INTEGER,signed INTEGER,unit_id INTEGER,pattern_id INTEGER,monitor_id INTEGER);
                INSERT INTO signal_definitions VALUES(101,5,1,12852,10,5,128,-400,1,0,30,1,NULL),
                    (102,5,2,12852,10,3,2,0,1,1,31,1,NULL),
                    (103,5,3,12852,10,1,1,0,0,0,31,1,NULL),
                    (104,5,4,12852,10,1,1,0,0,0,NULL,2,NULL),
                    (105,5,5,12852,10,1,1,0,0,0,NULL,1,NULL),
                    (106,6,6,12852,11,1,1,0,0,0,31,1,NULL),
                    (107,5,7,12852,10,1,1,0,0,0,31,1,NULL),
                    (201,5,1,12852,10,100,1,0,0,0,30,1,NULL),
                    (301,5,1,12481,10,5,128,-400,1,0,30,1,NULL);
                CREATE TABLE did_membership_sets(id INTEGER,group_count INTEGER);
                INSERT INTO did_membership_sets VALUES(10,1),(11,1),(12,1);
                CREATE TABLE did_membership_groups(set_id INTEGER,position INTEGER,key TEXT);
                INSERT INTO did_membership_groups VALUES(10,0,'0x1234'),(11,0,'0x1234'),(12,0,'0x10C1');
                CREATE TABLE did_membership_rows(set_id INTEGER,group_position INTEGER,position INTEGER,definition_id INTEGER);
                INSERT INTO did_membership_rows VALUES(10,0,0,101),(10,0,1,102),(10,0,2,103),
                    (10,0,3,104),(10,0,4,105),(10,0,5,106),(10,0,6,107),(11,0,0,201),(12,0,0,301);
                CREATE TABLE source_documents(id INTEGER,member TEXT);
                INSERT INTO source_documents VALUES(1,'NA/372'),(2,'EU/372'),(3,'NA/395');
                CREATE TABLE ecu_catalog_bindings(document_id INTEGER,definition_id INTEGER);
                INSERT INTO ecu_catalog_bindings VALUES(1,1),(2,2),(3,3);
                CREATE TABLE ecu_catalog_definitions(id INTEGER,data BLOB);
            ''')
            for definition, set_id in [(1, 10), (2, 11), (3, 12)]:
                db.execute('INSERT INTO ecu_catalog_definitions VALUES(?,?)',
                           (definition, zlib.compress(json.dumps({'dids': {'$did_membership': set_id}}).encode())))
        base['source_counts']['ecus'] = 6
        base['region_ECU_rows'] = {'NA': 4, 'EU': 2}
        catalog.save(folder / 'wire.txt', b'Generated read/echo/arithmetic evidence')
        path = root / 'did-review.json'
        review = {'source_id': base['source_id'], 'repository': base['repository'], 'commit': base['commit'],
                  'folder': base['folder'], 'membership_file': 'did-memberships.json', 'membership_categories': 3,
                  'additional_hashes': {'wire.txt': toyota_catalog.sha(folder / 'wire.txt')},
                  'decoder': 'p5-linear-msb0-v1', 'allowed_protocols': [6, 7, 8, 9],
                  'integer_division': 'truncate_toward_zero_before_offset_and_decimal_point',
                  'reuse': 'Generated selected numeric facts',
                  'selected_examples': [{'region': 'NA', 'category_id': 372, 'did': 0x1234, 'definition_id': 101},
                                        {'region': 'NA', 'category_id': 395, 'did': 0x10C1, 'definition_id': 301}],
                  'limits': 'Generated source candidate, no vehicle or route binding'}
        mapping = {'EU:372': 11, 'NA:372': 10, 'NA:395': 12}

        def repin():
            base['hashes'][base['database']] = toyota_catalog.sha(dbfile)
            legacy_path = folder / base['membership_file']
            legacy = json.loads(legacy_path.read_bytes())
            legacy['source_db_sha256'] = base['hashes'][base['database']]
            catalog.save(legacy_path, legacy)
            base['membership_sha256'] = toyota_catalog.sha(legacy_path)
            catalog.save(base_path, base)
            catalog.save(folder / 'metadata.json', {k: base[k] for k in ['repository', 'commit', 'hashes']})
            document = {'schema_version': 1, 'source_db_sha256': base['hashes'][base['database']], 'categories': mapping}
            catalog.save(folder / review['membership_file'], (json.dumps(document, separators=(',', ':')) + '\n').encode())
            review['membership_sha256'] = toyota_catalog.sha(folder / review['membership_file'])
            review['base_review_sha256'] = toyota_catalog.sha(base_path)
            catalog.save(path, review)

        repin()
        with patch.object(toyota_did, 'REVIEW_PATH', path):
            yield root, folder, review, path, repin


def read(root, **changes):
    return toyota_did.inspect(root, **({'region': 'NA', 'category_id': 372, 'did': 0x1234,
         'definition_id': 101, 'protocol': 6, 'application_response': '6212347800'} | changes))


class ToyotaDIDTests(unittest.TestCase):
    def test_group_identifier_not_alternate_and_echo_offset_select_the_quantity(self):
        with fixture() as (root, _, _, _, _):
            result = read(root)
            self.assertEqual(result['status'], 'decoded_source_candidate')
            self.assertEqual(result['decoded']['value_decimal'], '80.0')
            self.assertEqual(result['decoded']['raw_unsigned'], 30720)
            self.assertEqual(result['definition']['source_application_request'], '221234')
            self.assertEqual(result['definition']['alternate_did'], 0x3234)
            self.assertEqual(read(root, application_response='6232347800')['status'], 'response_echo_mismatch')
            self.assertEqual(read(root, did=0x3234, application_response='6232347800')['status'], 'selector_not_found')
            for key in ['healthy_assessment']:
                self.assertIsNone(result[key])
            self.assertEqual(result['metric_configuration_binding'], 'not_established')
            self.assertFalse(result['native_equivalence_established'])
            self.assertFalse(result['live_vehicle_connection'])

    def test_signed_division_toward_zero_and_nonbyte_aligned_MSB0_fields(self):
        with fixture() as (root, _, _, _, _):
            signed = read(root, definition_id=102, application_response='621234FFFF')['decoded']
            self.assertEqual((signed['raw_signed'], signed['value_decimal']), (-1, '-0.1'))
            field = read(root, definition_id=103, application_response='621234ABCD')['decoded']
            self.assertEqual(field['raw_unsigned'], 1510)
            self.assertEqual(field['value_decimal'], '1510')

    def test_negative_pending_truncated_and_wrong_protocol_never_return_values(self):
        with fixture() as (root, _, _, _, _):
            cases = [({'protocol': 3}, 'unsupported_protocol'),
                     ({'application_response': '7F2278'}, 'response_pending'),
                     ({'application_response': '7F2231'}, 'negative_response'),
                     ({'application_response': '7F2131'}, 'malformed_or_unrelated_negative_response'),
                     ({'application_response': '7F22'}, 'malformed_or_unrelated_negative_response'),
                     ({'application_response': '62123478'}, 'short_signal_data'),
                     ({'application_response': '6212357800'}, 'response_echo_mismatch')]
            for args, status in cases:
                with self.subTest(args=args):
                    result = read(root, **args)
                    self.assertEqual(result['status'], status)
                    self.assertIsNone(result['decoded'])

    def test_states_unitless_and_P6_are_held_without_zero_fallbacks(self):
        with fixture() as (root, _, _, _, _):
            for definition, status in [(104, 'state_mapping_held_no_engineering_value'),
                                       (105, 'missing_engineering_unit'), (106, 'unreviewed_decoder')]:
                result = read(root, definition_id=definition)
                self.assertEqual(result['status'], status)
                self.assertIsNone(result['decoded'])
            row = toyota_did.search(root, 'NA', 372, query='Temperature')[0]
            for change, status in [({'div': 0}, 'unreviewed_physical_metadata'),
                                   ({'mul': None}, 'missing_or_invalid_physical_metadata'),
                                   ({'signed': 2}, 'unreviewed_physical_metadata'),
                                   ({'bit_end': 64}, 'unreviewed_field_width'),
                                   ({'decimal_point_count': 9}, 'unreviewed_physical_metadata')]:
                result = toyota_did.calculate(row | change, bytes.fromhex('7800'))
                self.assertEqual(result, (status, None))

    def test_exact_region_category_and_duplicate_membership_do_not_choose_silently(self):
        with fixture() as (root, folder, _, _, repin):
            self.assertEqual(read(root, region='EU')['status'], 'selector_not_found')
            self.assertEqual(read(root, category_id=395)['status'], 'selector_not_found')
            with closing(sqlite3.connect(folder / 'catalog.sqlite')) as db, db:
                db.execute('INSERT INTO did_membership_rows VALUES(10,0,10,101)')
            repin()
            result = read(root)
            self.assertEqual(result['status'], 'ambiguous_source_membership')
            self.assertIsNone(result['decoded'])

    def test_source_membership_and_review_policy_changes_are_rejected(self):
        for name in ['wire.txt', 'did-memberships.json', 'catalog.sqlite']:
            with self.subTest(name=name), fixture() as (root, folder, _, _, _):
                path = folder / name
                path.write_bytes(path.read_bytes() + b'changed')
                with self.assertRaises(ValueError):
                    read(root)
        with fixture() as (root, _, review, path, _):
            review['allowed_protocols'] = [3]
            catalog.save(path, review)
            with self.assertRaisesRegex(ValueError, 'policy'):
                read(root)

    def test_bounded_MCP_search_and_calculation_are_read_only(self):
        with fixture() as (root, folder, _, _, _):
            before = {p.name: toyota_catalog.sha(p) for p in folder.iterdir() if p.is_file()}
            rows = mcp.call('diagnostic_toyota_did_signals', {'region': 'NA', 'category_id': 372, 'query': '%_'}, root)
            self.assertEqual([r['definition_id'] for r in rows], [107])
            args = {'region': 'NA', 'category_id': 372, 'did': 0x1234, 'definition_id': 101,
                    'protocol': 6, 'application_response': '6212347800'}
            self.assertEqual(mcp.call('diagnostic_toyota_did_signal', args, root), read(root))
            for extra in [{'execute': True}, {'transmit_id': '7E0'}, {'owner': 'other'}]:
                with self.assertRaises(ValueError):
                    mcp.call('diagnostic_toyota_did_signal', args | extra, root)
            for change in [{'definition_id': None}, {'definition_id': True}, {'did': True},
                           {'protocol': True}, {'application_response': '0'}, {'application_response': '00' * 4099}]:
                with self.assertRaises(ValueError):
                    read(root, **change)
            self.assertEqual(before, {p.name: toyota_catalog.sha(p) for p in folder.iterdir() if p.is_file()})

    def test_inventory_and_published_descriptors_do_not_claim_measured_values(self):
        with fixture() as (root, _, _, _, _):
            data = toyota_did.inventory(root)
            self.assertEqual(data['categories'], 3)
            self.assertEqual(data['definition_records_by_signal_generation'], {'5': 8, '6': 1})
            records = list(toyota_did.records(root))
            self.assertEqual(len(records), 3)
            fact = records[2]
            self.assertEqual(fact['key'], 'toyota-did:NA:395:10C1:301')
            self.assertEqual(fact['definition']['source_application_request'], '2210C1')
            self.assertEqual(fact['definition']['alternate_did'], 0x30C1)
            self.assertIsNone(fact['definition']['value'])

    def test_preparation_reproduces_pinned_membership_and_refuses_changed_output(self):
        with fixture() as (root, folder, review, path, _):
            original = (folder / review['membership_file']).read_bytes()
            self.assertEqual(toyota_did.build_memberships(root)['categories'], 3)
            self.assertEqual((folder / review['membership_file']).read_bytes(), original)
            review['membership_sha256'] = 'f' * 64
            catalog.save(path, review)
            with self.assertRaisesRegex(ValueError, 'extraction disagrees'):
                toyota_did.build_memberships(root)
            self.assertEqual((folder / review['membership_file']).read_bytes(), original)


if __name__ == '__main__':
    unittest.main()
