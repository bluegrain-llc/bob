from contextlib import closing, contextmanager
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import honda_suite, mcp


@contextmanager
def fixture():
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary); folder = root / 'references/test-honda'; folder.mkdir(parents=True)
        db = sqlite3.connect(folder / 'facts.db')
        db.executescript('''CREATE TABLE systems(name TEXT,family TEXT,props TEXT);
            CREATE TABLE can_signal_parts(system TEXT,did INTEGER,signal INTEGER,symbol TEXT,description TEXT,unit TEXT,part INTEGER,offset INTEGER,mask INTEGER,converters TEXT);
            CREATE TABLE can_packets(system TEXT,did INTEGER,size INTEGER);
            CREATE TABLE converters(id INTEGER,equation INTEGER,out_unit INTEGER);
            CREATE TABLE units(id INTEGER,name TEXT);
            CREATE TABLE converter_coefficients(converter INTEGER,idx INTEGER,value REAL);
            CREATE TABLE converter_map(converter INTEGER,idx INTEGER,x REAL,y REAL);
            CREATE TABLE converter_states(converter INTEGER,low REAL,high REAL,text TEXT);
            INSERT INTO systems VALUES('CAN_TEST','VCAN','{}'),('KWP_TEST','VKWP','{"ADDRESS":81}'),('OLD_TEST','HONDA','{}');
            INSERT INTO units VALUES(1,'degC');
            INSERT INTO converters VALUES(7,0,1);
            INSERT INTO converter_coefficients VALUES(7,0,1),(7,1,-40);
            INSERT INTO can_signal_parts VALUES('CAN_TEST',4660,1,'TEMP','Private source description','degC',0,0,255,'7');
            INSERT INTO can_signal_parts VALUES('KWP_TEST',16,1,'TEMP','Private source description','degC',0,0,255,'7');
            INSERT INTO can_signal_parts VALUES('OLD_TEST',16,1,'TEMP','Private source description','degC',0,0,255,'7');
            INSERT INTO can_packets VALUES('CAN_TEST',4660,1);''')
        db.commit(); db.close()
        (folder / 'LICENSE').write_text('Synthetic test license, not upstream')
        review_path = root / 'review.json'
        review = {'source_id':'generated-honda','folder':'references/test-honda','repository':'generated/test','commit':'a'*40,'database':'facts.db','hashes':{},'reuse':'Generated test facts',
            'source_counts':{'systems':3,'can_signal_parts':3,'converters':1},'families':{'VCAN':1,'VKWP':1,'HONDA':1},'unique_wire_selectors':3,'unique_system_signal_ids':3}
        def publish():
            review['hashes'] = {n:hashlib.sha256((folder/n).read_bytes()).hexdigest() for n in ['facts.db','LICENSE']}
            review_path.write_text(json.dumps(review))
            (folder/'metadata.json').write_text(json.dumps({k:review[k] for k in ['repository','commit','hashes']}))
        publish()
        with patch.object(honda_suite,'REVIEW_PATH',review_path):
            yield root, folder, publish


class HondaSuiteTests(unittest.TestCase):
    def inspect(self, root, **kwargs):
        return honda_suite.inspect(root, **dict({'system':'CAN_TEST','identifier':4660,'signal':1,'protocol':6,'application_response':'6212347B'},**kwargs))

    def test_exact_can_and_kwp_replies_keep_source_and_no_fitment(self):
        with fixture() as (root, _, _):
            for args in [{}, {'system':'KWP_TEST','identifier':16,'protocol':5,'application_response':'61107B'}]:
                result = self.inspect(root,**args)
                self.assertEqual(result['decoded'],{'value':83,'unit':'degC'})
                self.assertEqual(result['metric_configuration_binding'],'not_established')
                self.assertIsNone(result['healthy_assessment'])
                self.assertFalse(result['live_vehicle_connection'])
            self.assertIn('DIAG_H',self.inspect(root,system='OLD_TEST',identifier=16)['blocked_reasons'][0])
            self.assertIsNone(self.inspect(root,protocol=3)['decoded'])

    def test_short_long_unrelated_and_negative_replies_are_distinct(self):
        with fixture() as (root, _, _):
            for reply in ['621234','6212347B00']:
                self.assertEqual(self.inspect(root,application_response=reply)['blocked_reasons'],['source_packet_length_mismatch'])
            for reply in ['6112347B','6212357B','7F2111','7F227800']:
                with self.assertRaises(ValueError): self.inspect(root,application_response=reply)
            pending=self.inspect(root,application_response='7F2278')
            self.assertEqual(pending['status'],'response_pending');self.assertIsNone(pending['decoded'])
            self.assertEqual(self.inspect(root,application_response='7F2231')['status'],'negative_response')

    def test_missing_coefficients_state_and_missing_converter_never_become_zero(self):
        for mutation in ['DELETE FROM converter_coefficients WHERE idx=1',
                         "INSERT INTO converter_states VALUES(7,0,255,'not exported')",
                         'DELETE FROM converters',
                         "UPDATE can_signal_parts SET converters=''",'UPDATE converters SET equation=3']:
            with self.subTest(mutation=mutation), fixture() as (root, folder, publish):
                with sqlite3.connect(folder/'facts.db') as db: db.execute(mutation)
                publish()
                result=self.inspect(root)
                self.assertIsNone(result['decoded']);self.assertTrue(result['blocked_reasons'])
                self.assertNotIn('not exported',json.dumps(result))

    def test_ambiguous_units_require_explicit_converter_and_bad_masks_are_held(self):
        with fixture() as (root, folder, publish):
            with sqlite3.connect(folder/'facts.db') as db:
                db.executescript("INSERT INTO converters VALUES(8,0,1);INSERT INTO converter_coefficients VALUES(8,0,2),(8,1,0);UPDATE can_signal_parts SET converters='7 8'")
            publish()
            self.assertEqual(self.inspect(root)['blocked_reasons'],['explicit_converter_selection_required'])
            self.assertEqual(self.inspect(root,converter_id=8)['decoded']['value'],246)
            self.assertIsNone(self.inspect(root,converter_id=999)['decoded'])
            with sqlite3.connect(folder/'facts.db') as db: db.execute('UPDATE can_signal_parts SET mask=5')
            publish()
            self.assertEqual(self.inspect(root)['blocked_reasons'],['noncontiguous_source_mask_requires_review'])

    def test_independent_equations_domain_edges_and_step_maps(self):
        self.assertEqual(honda_suite.convert(0,[2,-5],[],[10]),15)
        self.assertEqual(honda_suite.convert(1,[2,-5,30],[],[10]),2)
        self.assertEqual(honda_suite.convert(2,[256,1,-40],[],[1,2]),218)
        points=[(0,0),(10,10),(10,20),(20,40)]
        for x,expected in [(0,0),(5,5),(10,20),(15,30),(20,40)]:
            self.assertEqual(honda_suite.convert(-1,[],points,[x]),expected)
        for args in [(0,[],[],[0]),(1,[1,0,1],[],[0]),(-1,[],points,[-1]),(-1,[],points,[21]),(3,[],[],[0]),(0,[float('nan'),0],[],[1])]:
            with self.assertRaises(ValueError):honda_suite.convert(*args)

    def test_masked_parts_pack_in_declared_order_and_two_input_equation_stays_separate(self):
        for equation, coefficients, expected in [(0,[(0,1),(1,-40)],218),(2,[(0,256),(1,1),(2,-40)],218)]:
            with self.subTest(equation=equation), fixture() as (root, folder, publish):
                with sqlite3.connect(folder/'facts.db') as db:
                    db.execute('UPDATE can_packets SET size=2')
                    db.execute('UPDATE converters SET equation=?',[equation])
                    db.execute('DELETE FROM converter_coefficients')
                    db.executemany('INSERT INTO converter_coefficients VALUES(7,?,?)',coefficients)
                    db.execute("INSERT INTO can_signal_parts VALUES('CAN_TEST',4660,1,'TEMP','Private source description','degC',1,1,255,'7')")
                publish()
                result=self.inspect(root,application_response='6212340102')
                self.assertEqual(result['raw'],258)
                self.assertEqual(result['decoded']['value'],expected)
        with fixture() as (root, folder, publish):
            with sqlite3.connect(folder/'facts.db') as db:db.execute('UPDATE can_signal_parts SET mask=240')
            publish()
            result=self.inspect(root,application_response='621234A5')
            self.assertEqual(result['raw'],10)
            self.assertEqual(result['decoded']['value'],-30)

    def test_search_is_bounded_literal_and_omits_prose(self):
        with fixture() as (root, _, _):
            result=honda_suite.search(root,'CAN_TEST',query='private',limit=1)
            self.assertEqual(result['results'],[{'identifier':4660,'signal':1,'symbol':'TEMP','unit_claim':'degC'}])
            self.assertNotIn('Private source description',json.dumps(result))
            self.assertEqual(honda_suite.search(root,'CAN_TEST',query='% OR 1=1')['results'],[])
            for args in [{'system':'../bad'},{'system':'CAN_TEST','limit':21},{'system':'CAN_TEST','identifier':True}]:
                with self.assertRaises(ValueError):honda_suite.search(root,**args)
            result=mcp.call('diagnostic_honda_signal',{'system':'CAN_TEST','identifier':4660,'signal':1,'protocol':6,'application_response':'6212347B'},root)
            self.assertEqual(result['decoded']['value'],83)

    def test_source_main_image_ignores_unpinned_committed_wal_pages(self):
        with fixture() as (root, folder, publish):
            with closing(sqlite3.connect(folder / 'facts.db')) as writer:
                writer.execute('PRAGMA journal_mode=WAL')
                writer.execute('PRAGMA wal_checkpoint(TRUNCATE)')
                publish()
                before = hashlib.sha256((folder / 'facts.db').read_bytes()).hexdigest()
                writer.execute('UPDATE converter_coefficients SET value=9 WHERE idx=0')
                writer.commit()
                self.assertEqual(hashlib.sha256((folder / 'facts.db').read_bytes()).hexdigest(), before)
                self.assertEqual(self.inspect(root)['decoded'], {'value':83,'unit':'degC'})

    def test_inventory_counts_identifiers_separately_and_license_or_db_tamper_fails(self):
        with fixture() as (root, folder, _):
            data=honda_suite.inventory(root)
            self.assertEqual(data['unique_wire_selectors'],3)
            self.assertEqual(len(list(honda_suite.records(root))),4)
            (folder/'LICENSE').write_text('changed')
            with self.assertRaisesRegex(ValueError,'license evidence'):self.inspect(root)
        with fixture() as (root, folder, _):
            with sqlite3.connect(folder/'facts.db') as db:db.execute('DELETE FROM can_signal_parts')
            with self.assertRaises(ValueError):honda_suite.search(root,'CAN_TEST')


if __name__ == '__main__': unittest.main()
