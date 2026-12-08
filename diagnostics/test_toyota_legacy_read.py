from contextlib import closing, contextmanager
import json
import sqlite3
import unittest
from unittest.mock import patch

from diagnostics import catalog, mcp, toyota_catalog, toyota_legacy_read as legacy
from diagnostics.test_toyota_did import fixture as did_fixture


def args(**changes):
    return dict(region='NA',category_id=1,entry_id=1,protocol_family='p3',request_hex='21B4',
                application_response_hex='61B40064',support_hex=None, frame_id=1,conversion_context='live_pid',vehicle_type=None,connection_id=None) | changes


@contextmanager
def fixture():
    with did_fixture() as (root,folder,_,_,base_repin):
        with closing(sqlite3.connect(folder/'catalog.sqlite')) as db, db:
            db.executescript('''ALTER TABLE freeze_physical_defs ADD COLUMN pattern_list_id INTEGER;
                UPDATE freeze_physical_defs SET bit_width=8,div=1,pattern_list_id=1;
                UPDATE legacy_freeze_definitions SET bit_start=8,bit_end=15 WHERE id=1;
                UPDATE text_values SET value='gtsplus-104' WHERE id=3;
                CREATE TABLE freeze_pattern_lists(id INTEGER,entry_count INTEGER);
                INSERT INTO freeze_pattern_lists VALUES(1,0);
                CREATE TABLE search_regions(id INTEGER,name TEXT); INSERT INTO search_regions VALUES(1,'NA');
                CREATE TABLE vehicle_definitions(id INTEGER,region_id INTEGER,vehicle_type INTEGER);
                INSERT INTO vehicle_definitions VALUES(1,1,10042),(2,1,10099);
                CREATE TABLE vehicle_install_references(vehicle_id INTEGER,install_set_id INTEGER);
                INSERT INTO vehicle_install_references VALUES(1,7),(2,8);
                CREATE TABLE install_set_owners(region_id INTEGER,install_set_id INTEGER,definition_id INTEGER);
                INSERT INTO install_set_owners VALUES(1,7,9),(1,8,10);
                CREATE TABLE install_set_members(definition_id INTEGER,connection_id INTEGER);
                INSERT INTO install_set_members VALUES(9,11),(10,12);
                CREATE TABLE vehicle_connections(id INTEGER,category_id INTEGER,comm_set_id INTEGER,route_selector INTEGER,has_route INTEGER,frame_id INTEGER);
                INSERT INTO vehicle_connections VALUES(11,1,1,33,1,100),(12,50,1,34,0,101);''')
        base_repin()
        original=json.loads(legacy.REVIEW_PATH.read_bytes())
        review={**original,'folder':'runtime-source','hashes':{'facts.txt':'pending'}}
        evidence=root/review['folder'];evidence.mkdir()
        catalog.save(evidence/'facts.txt',b'Generated runtime evidence')
        review['hashes']['facts.txt']=toyota_catalog.sha(evidence/'facts.txt')
        path=root/'legacy-read-review.json'
        frames={'schema_version':1,'source_db_sha256':None,'categories':{'NA:1':{'protocol_family':'p3','source_database':'GeneratedP3.ddb','frames':[dict(frame_id=1,comm_set=1,request_template_hex='2100',response_mask_hex='',positive_check_hex='61',timeout=100,retry_count=0,source_frame_id='0x27A6',native_selector=107),dict(frame_id=2,comm_set=1,request_template_hex='210000',response_mask_hex='',positive_check_hex='61',timeout=100,retry_count=0,source_frame_id='generated',native_selector=107)]},'NA:50':{'protocol_family':'p4','source_database':'GeneratedP4.ddb','frames':[dict(frame_id=1,comm_set=1,request_template_hex='2100',response_mask_hex='',positive_check_hex='61',timeout=100,retry_count=0,source_frame_id='generated',native_selector=107)]}}}
        def repin():
            base_repin();review['base_review_sha256']=toyota_catalog.sha(toyota_catalog.REVIEW_PATH)
            base=json.loads(toyota_catalog.REVIEW_PATH.read_bytes());frames['source_db_sha256']=base['hashes'][base['database']]
            catalog.save(folder/review['frame_membership_file'],frames);review['frame_membership_sha256']=toyota_catalog.sha(folder/review['frame_membership_file']);catalog.save(path,review)
        repin()
        with patch.object(legacy,'REVIEW_PATH',path):
            yield root,folder,review,repin


class ToyotaLegacyReadTests(unittest.TestCase):
    def test_P3_framing_and_exact_source_membership(self):
        with fixture() as (root,*_):
            result=legacy.inspect(root,**args())
            self.assertEqual(result['decoded']['raw_unsigned'],100)
            self.assertEqual(result['decoded']['value_decimal'],'60')
            self.assertEqual(result['payload_hex'],'0064')
            self.assertIsNone(result['selected_value']);self.assertTrue(result['request_template_verified'])
            self.assertFalse(result['native_DLL_equivalence_established'])
            extra=legacy.inspect(root,**args(frame_id=2,request_hex='21B400',application_response_hex='61B4AA0064'))
            self.assertEqual(extra['decoded'],result['decoded'])
            for change in [dict(entry_id=3),dict(region='EU'),dict(category_id=50),dict(request_hex='2105')]:
                with self.assertRaises(ValueError): legacy.inspect(root,**args(**change))

    def test_P4_nonzero_support_bytes_expand_without_bitmasking_and_preserve_unused(self):
        with fixture() as (root,folder,*_):
            frames_path=folder/json.loads(legacy.REVIEW_PATH.read_bytes())['frame_membership_file']
            frames=json.loads(frames_path.read_bytes());frames['categories']['NA:1']['protocol_family']='p4';catalog.save(frames_path,frames)
            r=json.loads(legacy.REVIEW_PATH.read_bytes());r['frame_membership_sha256']=toyota_catalog.sha(frames_path);catalog.save(legacy.REVIEW_PATH,r)
            p4=legacy.inspect(root,**args(protocol_family='p4',application_response_hex='61B464',support_hex='0001'))
            self.assertEqual(p4['payload_hex'],'0064');self.assertEqual(p4['decoded']['value_decimal'],'60')
            extra=legacy.inspect(root,**args(protocol_family='p4',application_response_hex='61B46412',support_hex='0001'))
            self.assertEqual(extra['unused_trailing_response_hex'],'12')
            for support,reply in [('FFFF','61B464'),('FF','61B46412'),('00','61B4')]:
                result=legacy.inspect(root,**args(protocol_family='p4',application_response_hex=reply,support_hex=support))
                self.assertEqual(result['status'],'invalid_P4_compact_support_lengths')

    def test_source_service01_and_template_length_cannot_be_invented(self):
        with fixture() as (root,folder,review,_):
            path=folder/review['frame_membership_file'];frames=json.loads(path.read_bytes())
            frames['categories']['NA:1']['frames'][0].update(request_template_hex='0100',positive_check_hex='41')
            catalog.save(path,frames);review['frame_membership_sha256']=toyota_catalog.sha(path);catalog.save(legacy.REVIEW_PATH,review)
            good=legacy.inspect(root,**args(request_hex='01B4',application_response_hex='41B40064'))
            self.assertEqual(good['decoded']['value_decimal'],'60')
            self.assertTrue(good['request_template_verified'])
            for change in [dict(request_hex='21B4'),dict(request_hex='01B400'),dict(frame_id=200),dict(protocol_family='p4',support_hex='FFFF')]:
                with self.assertRaises(ValueError):legacy.inspect(root,**args(**change))
            self.assertEqual(legacy.inspect(root,**args(request_hex='01B4',application_response_hex='7F0178'))['status'],'response_pending')
            self.assertEqual(legacy.inspect(root,**args(request_hex='01B4',application_response_hex='7F2178'))['status'],'malformed_or_unrelated_negative_response')
            frames['categories']['NA:1']['frames'].append(frames['categories']['NA:1']['frames'][0])
            catalog.save(path,frames);review['frame_membership_sha256']=toyota_catalog.sha(path);catalog.save(legacy.REVIEW_PATH,review)
            with self.assertRaises(ValueError):legacy.inspect(root,**args(request_hex='01B4'))

    def test_exact_vehicle_connection_is_source_graph_not_year_engine_or_CAN_address(self):
        with fixture() as (root,*_):
            result=legacy.inspect(root,**args(vehicle_type=10042,connection_id=11))
            self.assertEqual(result['source_vehicle_association']['route_selector'],33)
            self.assertIsNone(result['source_vehicle_association']['installed_ECU_binding'])
            self.assertFalse(result['transport_validated'])
            for changes in [dict(vehicle_type=10099,connection_id=11),dict(vehicle_type=10042,connection_id=12),dict(vehicle_type=10042),dict(connection_id=11)]:
                with self.assertRaises(ValueError):legacy.inspect(root,**args(**changes))

    def test_freeze_basic_and_packed_time_are_distinct_numeric_contexts(self):
        with fixture() as (root,*_):
            with legacy.source(root) as (db,base,review,members,frames,source):
                frame=legacy.frame_descriptor(frames,'NA',1,'p3',1)
                row=legacy.descriptor(db,base,members,'NA',1,1)|dict(bit_start=0,bit_end=15,physical_bit_width=16,freeze_member=1,mul=1,div=1,offset=0,data_type=19,decimal_point_count=2)
                live=legacy.interpret(row,source,review,**args(application_response_hex='61B4007D'),frame=frame)['decoded']
                self.assertEqual(live['live_converted_integer'],0x0205)
                self.assertIsNone(live['value_decimal']);self.assertEqual(live['packed_time_display']['text'],'2:05')
                frozen=legacy.interpret(row,source,review,**args(conversion_context='freeze_basic',application_response_hex='61B4007D'),frame=frame)['decoded']
                self.assertEqual(frozen['value_decimal'],'1.25');self.assertIsNone(frozen['packed_time_display'])
                self.assertFalse(frozen['special_live_format'])
                for kind in (6,7,8,9,10,11,19,24):
                    r=row|dict(data_type=kind)
                    candidate=legacy.interpret(r,source,review,**args(conversion_context='freeze_basic',application_response_hex='61B4007D'),frame=frame)
                    self.assertEqual(candidate['decoded']['live_converted_integer'],candidate['decoded']['basic_converted_integer'])
                negative=legacy.interpret(row|dict(offset=-250),source,review,**args(application_response_hex='61B4007D'),frame=frame)
                self.assertEqual(negative['decoded']['packed_time_display']['text'],'-2:05')
                held=legacy.interpret(row|dict(freeze_member=0),source,review,**args(conversion_context='freeze_basic'),frame=frame)
                self.assertEqual(held['status'],'not_a_source_freeze_member')

    def test_frame_index_and_research_tamper_are_rejected(self):
        with fixture() as (root,folder,review,_):
            path=folder/review['frame_membership_file'];path.write_bytes(path.read_bytes()+b' ')
            with self.assertRaises(ValueError):legacy.inspect(root,**args())
        with fixture() as (root,folder,review,_):
            path=folder/review['frame_membership_file'];frames=json.loads(path.read_bytes());frames['source_db_sha256']='0'*64
            catalog.save(path,frames);review['frame_membership_sha256']=toyota_catalog.sha(path);catalog.save(legacy.REVIEW_PATH,review)
            with self.assertRaises(ValueError):legacy.inspect(root,**args())

    def test_native_scalar_vectors_sign_wrap_and_division(self):
        vectors=[((0x81,8,1,1,0,1),-127),((0x81,8,1,1,0,3),-1),((0x80,8,1,1,0,3),0),
                 ((0xFD,8,3,2,1,1),-3),((3,8,2,0,1,0),7),((3,8,2,-2,1,0),-2),
                 ((0xFFFFFFFF,32,1,2,0,0),0x7FFFFFFF),((0x7FFFFFFF,32,2,1,3,0),1)]
        for inputs,expected in vectors:
            self.assertEqual(legacy.scalar(*inputs),expected)
        for mode in [0,2,4,255]:self.assertEqual(legacy.scalar(0x81,8,1,1,0,mode),129)

    def test_live_special_dispatch_is_separate_from_freeze_basic(self):
        row=dict(mul=1,div=1,offset=0)
        for kind,raw,expected in [(6,0,0),(6,100,250),(6,10,19600),(19,125,0x0205),
                                  (24,3000,1500),(24,3001,1508),(7,0x80,1),(10,0x81,-1),
                                  (8,0x80,1),(9,0x80,1),(11,0x80,1)]:
            self.assertEqual(legacy.live(raw,row|dict(data_type=kind),123456),expected,(kind,raw))
        self.assertEqual(legacy.live(1,row|dict(data_type=2),123456),123456)

    def test_gates_echo_short_pending_and_negative_never_produce_selected_values(self):
        with fixture() as (root,*_):
            with legacy.source(root) as (db,base,review,memberships,frames,source):
                row=legacy.descriptor(db,base,memberships,'NA',1,1)
                for change,status in [({'dynamic_count':1},'dynamic_LSB_requires_runtime_context'),
                    ({'support_count':1},'source_support_conditions_unresolved'),({'exception_handler_flag':2},'source_exception_selection_required'),
                    ({'pattern_count':1},'state_mapping_held'),({'live_member':0},'not_a_source_live_member'),
                    ({'bit_end':40},'unreviewed_scalar_geometry'),({'unit':''},'missing_engineering_unit')]:
                    result=legacy.interpret(row|change,source,review,**args(),frame=legacy.frame_descriptor(frames,'NA',1,'p3',1))
                    self.assertEqual(result['status'],status);self.assertIsNone(result['decoded'])
                for reply,status in [('61B400','short_signal_data'),('61B50064','response_echo_mismatch'),
                    ('7F2178','response_pending'),('7F2131','negative_response'),('7F2231','malformed_or_unrelated_negative_response')]:
                    result=legacy.interpret(row,source,review,**args(application_response_hex=reply),frame=legacy.frame_descriptor(frames,'NA',1,'p3',1))
                    self.assertEqual(result['status'],status);self.assertIsNone(result['selected_value'])

    def test_MCP_strict_geometry_and_source_evidence(self):
        with fixture() as (root,folder,review,_):
            self.assertEqual(mcp.call('diagnostic_toyota_legacy_read',args(),root),legacy.inspect(root,**args()))
            for change in [dict(request_hex='2FB4'),dict(support_hex='FF'),dict(protocol_family='p4'),dict(protocol_family='uds'),
                dict(entry_id=True),dict(request_hex='21 B4'),dict(application_response_hex=''),dict(execute=True),dict(owner='other')]:
                with self.assertRaises(ValueError):mcp.call('diagnostic_toyota_legacy_read',args(**change),root)
            for key in args():
                a=args();del a[key]
                with self.assertRaises(ValueError):mcp.call('diagnostic_toyota_legacy_read',a,root)
            path=root/review['folder']/'facts.txt';path.write_bytes(b'changed')
            with self.assertRaises(ValueError):legacy.inspect(root,**args())


if __name__=='__main__': unittest.main()


def build_prepared_oracle(root):
    """Retain every row in selected NA P3/P4 engine categories, both overloads.

    Replies are generated all-zero/all-one application bytes, not captures.
    Rust reads the pinned source independently and compares complete results.
    """
    import hashlib
    cases=[]
    with legacy.source(root) as (db,base,review,members,frames,source):
        for category,family in ((1,'p3'),(61,'p4')):
            frame=frames['categories'][f'NA:{category}']['frames'][0]
            for entry in members[f'NA:{category}']:
                row=legacy.descriptor(db,base,members,'NA',category,entry)
                width=max(1,min(255,(row['bit_end']+8)//8))
                request=bytearray.fromhex(frame['request_template_hex']);request[1]=row['source_pid']
                for context in ('live_pid','freeze_basic'):
                    for byte in (0,255):
                        response=bytes([request[0]+64,request[1]])+bytes(len(request)-2)+bytes([byte])*width
                        q=args(category_id=category,entry_id=entry,protocol_family=family,frame_id=frame['frame_id'],
                               request_hex=request.hex().upper(),application_response_hex=response.hex().upper(),
                               support_hex='01'*width if family=='p4' else None,conversion_context=context)
                        result=legacy.interpret(row,source,review,**q,frame=frame)
                        digest=hashlib.sha256(json.dumps(result,sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()).hexdigest()
                        cases.append({'args':q,'expected_sha256':digest})
    from diagnostics import toyota_recipes
    _,_,facts=toyota_recipes.inputs()
    for recipe in facts['recipes']:
        q=recipe['generated_example']['arguments'];result=legacy.inspect(root,**q)
        cases.append({'args':q,'expected_sha256':hashlib.sha256(json.dumps(result,sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()).hexdigest()})
    data=''.join(json.dumps(c,separators=(',',':'))+'\n' for c in cases).encode()
    catalog.save(root/'toyota-legacy-read-oracle.jsonl',data)
    manifest={'cases':len(cases),'sha256':hashlib.sha256(data).hexdigest(),
              'review_sha256':toyota_catalog.sha(legacy.REVIEW_PATH),'python_sha256':toyota_catalog.sha(catalog.PACKAGE/'toyota_legacy_read.py'),
              'scope':'Every source row in NA engine categories1 and61, two generated payloads in live/basic contexts plus18 graph recipes; no physical or original DLL validation'}
    catalog.save(root/'toyota-legacy-read-oracle-build.json',manifest)
    return manifest
