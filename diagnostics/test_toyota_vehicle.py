from contextlib import closing, contextmanager
import json
from pathlib import Path
import sqlite3
import unittest
from unittest.mock import patch

from diagnostics import catalog, mcp, toyota_catalog, toyota_did, toyota_vehicle
from diagnostics.test_toyota_did import fixture as did_fixture


@contextmanager
def fixture():
    with did_fixture() as (root, folder, did, did_path, base_repin):
        path = root / 'vehicle-review.json'
        with closing(sqlite3.connect(folder / 'catalog.sqlite')) as db, db:
            db.executescript('''ALTER TABLE ecus ADD COLUMN name TEXT;
            UPDATE ecus SET name='Generated ECU';
            CREATE TABLE search_regions(id INTEGER,name TEXT);
            INSERT INTO search_regions VALUES(1,'NA'),(2,'EU'),(3,'JP');
            INSERT INTO text_values VALUES(1000,'Camry'),(1001,'sensor%_literal'),
                (1002,'unrecovered-source-raw-field'),(1003,'iso15765-phase-family'),(1004,'Controller');
            CREATE TABLE vehicle_definitions(id INTEGER,region_id INTEGER,vehicle_type INTEGER,name_id INTEGER,install_count INTEGER);
            INSERT INTO vehicle_definitions VALUES(1,1,100,1000,3),(2,2,100,1000,1),(3,1,101,1001,0);
            CREATE TABLE vehicle_install_references(vehicle_id INTEGER,position INTEGER,install_set_id INTEGER);
            INSERT INTO vehicle_install_references VALUES(1,0,10),(1,1,11),(1,2,10),(2,0,10);
            CREATE TABLE install_set_owners(region_id INTEGER,install_set_id INTEGER,definition_id INTEGER);
            INSERT INTO install_set_owners VALUES(1,10,1),(2,10,2);
            CREATE TABLE install_set_definitions(id INTEGER,member_count INTEGER);
            INSERT INTO install_set_definitions VALUES(1,3),(2,1);
            CREATE TABLE install_set_members(definition_id INTEGER,position INTEGER,connection_id INTEGER);
            INSERT INTO install_set_members VALUES(1,0,1),(1,1,2),(1,2,3),(2,0,4);
            CREATE TABLE vehicle_connections(id INTEGER,category_id INTEGER,comm_set_id INTEGER,frame_id INTEGER,route_selector INTEGER,has_route INTEGER);
            INSERT INTO vehicle_connections VALUES(1,372,9,0,17,1),(2,1,1,0,17,0),(3,999,1,0,18,1),(4,372,9,0,17,1);
            CREATE TABLE vehicle_route_owners(region_id INTEGER,category_id INTEGER,route_selector INTEGER,definition_id INTEGER);
            INSERT INTO vehicle_route_owners VALUES(1,372,17,1),(2,372,17,2),(1,1,17,1);
            CREATE TABLE vehicle_route_definitions(id INTEGER,address_extension INTEGER,change_comm_if_case INTEGER,
                functional_address INTEGER,functional_address_field INTEGER,legislated_request_address INTEGER,
                protocol_info_id INTEGER,request_address INTEGER,request_address_field INTEGER,request_mask INTEGER,
                response_mask INTEGER,route_selector INTEGER,functional_request_address INTEGER,physical_request_address INTEGER,
                physical_response_address INTEGER,controller_id INTEGER,request_address_field_semantics_id INTEGER,transport_kind_id INTEGER);
            INSERT INTO vehicle_route_definitions VALUES(1,0,1,0,0,0,54,16,16,8,8,17,NULL,NULL,NULL,NULL,1002,1003),
                (2,0,1,0,0,0,54,24,24,8,8,17,NULL,2016,2024,1004,1002,1003);
            ''')
            db.executemany('INSERT INTO vehicle_definitions VALUES(?,1,?,1000,0)', [(i, 100+i) for i in range(10,40)])
        catalog.save(folder / 'vehicle-facts.txt', b'Generated vehicle/installation/route evidence')
        review = {'schema_version':1,'kind':'vehicle-install-route-v1',
            **{k:did[k] for k in ('source_id','repository','commit','folder')},
            'additional_hashes':{'vehicle-facts.txt':toyota_catalog.sha(folder/'vehicle-facts.txt')},
            'limits':'Generated source associations, not year/engine/vehicle support',
            'selected_examples':[{'region':'NA','vehicle_type':100,'dataset_research_lead':'Toyota-Camry','source_label':'Camry'}]}
        def repin():
            base_repin()
            review['base_review_sha256']=toyota_catalog.sha(toyota_catalog.REVIEW_PATH)
            review['did_review_sha256']=toyota_catalog.sha(toyota_did.REVIEW_PATH)
            catalog.save(path,review)
        repin()
        with patch.object(toyota_vehicle,'REVIEW_PATH',path):
            yield root,folder,review,repin


def args(**changes):
    return dict(operation='connections',region='NA',query='',vehicle_type=100,offset=0,**{}) | changes


class ToyotaVehicleTests(unittest.TestCase):
    def test_extra_fetch_is_pinned_and_refuses_changed_local_evidence(self):
        with fixture() as (root,folder,_,_):
            path=folder/'vehicle-facts.txt';data=path.read_bytes();path.unlink()
            with patch.object(catalog,'download',return_value=data) as download:
                toyota_vehicle.fetch(root);self.assertEqual(download.call_count,1)
                self.assertEqual(path.read_bytes(),data)
                toyota_vehicle.fetch(root);self.assertEqual(download.call_count,1)
                path.write_bytes(data+b'changed')
                with self.assertRaisesRegex(ValueError,'evidence changed'):toyota_vehicle.fetch(root)
                self.assertEqual(download.call_count,1)
    def test_source_route_research_does_not_assign_an_example_to_a_year_card(self):
        from diagnostics import coverage_cards
        from diagnostics.test_coverage_cards import standard_fixture,card_fixture
        with fixture() as (root,_,_,_),standard_fixture(root):
            card_fixture(root)
            with sqlite3.connect(root/'references.sqlite3') as db:
                for row in toyota_vehicle.records(root):
                    raw=json.dumps(row);db.execute('INSERT INTO records VALUES(?,?,?,?,?)',(row['kind'],row['scope'],row['key'],raw,raw))
            coverage_cards.build(root)
            with sqlite3.connect(root/'coverage-cards.sqlite3') as db:
                cards=[json.loads(raw) for raw, in db.execute('SELECT card FROM cards')]
            leads=[c for c in cards if c['toyota_vehicle_route_research_lead']]
            self.assertEqual({(c['dataset'],c['year']) for c in leads},{('Toyota-Camry',2000),('Toyota-Camry',2005)})
            for c in leads:
                self.assertEqual(c['installed_engine_ECU_binding'],'not_established')
                self.assertIsNone(c['toyota_vehicle_route_research_lead']['installed_ECU_binding'])
            with sqlite3.connect(root/'references.sqlite3') as db:
                db.execute("DELETE FROM records WHERE key='toyota-source-vehicles:inventory'")
            with self.assertRaisesRegex(ValueError,'route facts'):coverage_cards.build(root)

    def test_source_vehicles_are_bounded_literal_paged_and_never_model_years(self):
        with fixture() as (root,_,_,_):
            first=toyota_vehicle.inspect(root,**args(operation='vehicles',vehicle_type=None,query='camry'))
            second=toyota_vehicle.inspect(root,**args(operation='vehicles',vehicle_type=None,query='camry',offset=20))
            self.assertEqual(first['total_entries'],31);self.assertEqual(len(first['results']),20)
            self.assertEqual(first['next_offset'],20);self.assertEqual(len(second['results']),11)
            self.assertIsNone(second['next_offset'])
            for row in first['results']:
                self.assertIsNone(row['model_year']);self.assertIsNone(row['engine'])
            literal=toyota_vehicle.inspect(root,**args(operation='vehicles',vehicle_type=None,query='%_'))
            self.assertEqual([r['vehicle_type'] for r in literal['results']],[101])
            empty=toyota_vehicle.inspect(root,**args(operation='vehicles',vehicle_type=None,query='nonexistent'))
            self.assertEqual(empty['results'],[])

    def test_region_ownership_duplicates_and_missing_edges_stay_visible(self):
        with fixture() as (root,_,_,_):
            na=toyota_vehicle.inspect(root,**args());eu=toyota_vehicle.inspect(root,**args(region='EU'))
            self.assertEqual(na['total_entries'],7)
            self.assertEqual(na['results'][0]['connection'],na['results'][4]['connection'])
            self.assertEqual(na['results'][3]['status'],'install_set_owner_missing')
            no_route=na['results'][1]['connection'];self.assertIsNone(no_route['route'])
            self.assertEqual(no_route['route_status'],'connection_has_no_route')
            missing=na['results'][2]['connection'];self.assertIsNone(missing['category'])
            self.assertEqual(missing['category_status'],'category_missing')
            self.assertEqual(missing['route_status'],'route_owner_missing')
            self.assertIsNone(na['results'][0]['connection']['route']['physical_request_address'])
            self.assertEqual(eu['results'][0]['connection']['route']['physical_request_address'],2016)
            self.assertIsNone(na['vehicle']['engine']);self.assertFalse(na['auto_execute'])

    def test_partial_route_fields_are_not_converted_into_CAN_addresses(self):
        with fixture() as (root,_,_,_):
            result=mcp.call('diagnostic_toyota_vehicle',args(),root)
            route=result['results'][0]['connection']['route']
            self.assertEqual(route['request_address'],16)
            self.assertEqual(route['request_address_field_semantics'],'unrecovered-source-raw-field')
            self.assertIsNone(route['physical_request_address']);self.assertIsNone(route['physical_response_address'])
            self.assertFalse(result['results'][0]['connection']['phone_route_binding_implemented'])

    def test_invalid_selectors_unknown_fields_and_union_types_are_rejected(self):
        with fixture() as (root,_,_,_):
            for change in [{'operation':'scan'},{'region':'US'},{'vehicle_type':True},{'vehicle_type':0},
                           {'vehicle_type':65536},{'vehicle_type':None},{'query':'Camry'},{'offset':-1},
                           {'offset':True},{'offset':100001},{'owner':'other'},{'execute':True},{'year':2000},
                           {'query':'é'*65},{'operation':'vehicles','vehicle_type':100}]:
                with self.subTest(change=change),self.assertRaises(ValueError):
                    mcp.call('diagnostic_toyota_vehicle',args(**change),root)
            for value in [True,{},'100',[],1.0]:
                with self.assertRaises(ValueError): mcp.validate(value,{'type':['integer','null'],'minimum':1,'maximum':65535})
            for value in [None,1,65535]:mcp.validate(value,{'type':['integer','null'],'minimum':1,'maximum':65535})
            with self.assertRaises(ValueError):mcp.validate(None,{'type':['integer','null'],'enum':[1]})

    def test_missing_source_owners_are_not_filled_from_another_region(self):
        with fixture() as (root,folder,_,repin):
            with sqlite3.connect(folder/'catalog.sqlite') as db:db.execute('DELETE FROM install_set_owners WHERE region_id=1')
            repin();result=toyota_vehicle.inspect(root,**args())
            self.assertEqual(len(result['results']),3)
            self.assertTrue(all(r['status']=='install_set_owner_missing' for r in result['results']))

    def test_structural_count_order_and_route_mismatch_do_not_silently_drop_records(self):
        mutations=['UPDATE vehicle_definitions SET install_count=2 WHERE id=1',
            'UPDATE vehicle_install_references SET position=4 WHERE vehicle_id=1 AND position=2',
            'UPDATE install_set_definitions SET member_count=2 WHERE id=1',
            'DELETE FROM vehicle_connections WHERE id=1',
            'UPDATE vehicle_connections SET has_route=2 WHERE id=1',
            'UPDATE vehicle_route_definitions SET route_selector=18 WHERE id=1',
            'DELETE FROM vehicle_route_definitions WHERE id=1',
            'INSERT INTO install_set_owners VALUES(1,10,2)']
        for sql in mutations:
            with self.subTest(sql=sql),fixture() as (root,folder,_,repin):
                with sqlite3.connect(folder/'catalog.sqlite') as db:db.execute(sql)
                repin()
                with self.assertRaises(ValueError):toyota_vehicle.inspect(root,**args())

    def test_source_extra_provenance_and_symlink_changes_fail(self):
        for name in ['catalog.sqlite','vehicle-facts.txt','wire.txt','metadata.json']:
            with self.subTest(name=name),fixture() as (root,folder,_,_):
                p=folder/name;p.write_bytes(p.read_bytes()+b'changed')
                with self.assertRaises(ValueError):toyota_vehicle.inspect(root,**args())
        with fixture() as (root,folder,_,_):
            p=folder/'vehicle-facts.txt';p.rename(root/'original');p.symlink_to(root/'original')
            with self.assertRaises(ValueError):toyota_vehicle.inspect(root,**args())

    def test_lookup_never_mutates_sources_or_creates_observations(self):
        with fixture() as (root,folder,_,_):
            before={p.relative_to(root):p.read_bytes() for p in root.rglob('*') if p.is_file()}
            result=toyota_vehicle.inspect(root,**args(offset=100))
            self.assertEqual(result['results'],[]);self.assertIsNone(result['next_offset'])
            self.assertEqual(before,{p.relative_to(root):p.read_bytes() for p in root.rglob('*') if p.is_file()})


if __name__=='__main__':unittest.main()
