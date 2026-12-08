"""Generated/source-vector tests are preparation evidence, not physical ECU tests."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import captures, mcp, standard_identity as identity

OWNER='12345678-1234-4234-8234-123456789abc'
OTHER='12345678-1234-4234-8234-123456789abd'
VECTORS=json.loads((identity.catalog.PACKAGE/'standard-identity-vectors.json').read_text())['cases']

@contextmanager
def source_fixture(root):
    review=json.loads(identity.REVIEW.read_text())
    for i,path in enumerate(review['source_sha256']):
        payload=f'fixture source {i}'.encode()
        target=root/path;target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(payload)
        review['source_sha256'][path]=hashlib.sha256(payload).hexdigest()
    fixture=root/'review.json';fixture.write_text(json.dumps(review))
    cal=json.loads(identity.CAL_REVIEW.read_text());raw=b'fixture bulletin'
    target=root/'manufacturer-references/toyota-calibrations'/cal['document']['file']
    target.parent.mkdir(parents=True);target.write_bytes(raw)
    cal['document']['sha256']=hashlib.sha256(raw).hexdigest()
    # Deliberately shared ID source rows exercise intersection/ambiguity.
    cal['configurations'][0]['previous_calibration_ids'].append('SHARED')
    cal['configurations'][1]['previous_calibration_ids'].append('SHARED')
    calpath=root/'cal-review.json';calpath.write_text(json.dumps(cal))
    with patch.object(identity,'REVIEW',fixture),patch.object(identity,'CAL_REVIEW',calpath): yield review

class StandardIdentityTests(unittest.TestCase):
    def test_missing_and_malformed_transport_are_explicit(self):
        for text,status in [('NO DATA\r','missing_identity_reply'),('7E8 22 00\r','capture_parse_error'),('490201313233\r','capture_parse_error')]:
            result=identity.interpret([{'protocol':6,'request':'0902','text':text}],0)
            self.assertEqual(result['status'],status)
            self.assertEqual(result['groups'],[])

    def test_source_vectors_and_held_evidence(self):
        for case in VECTORS:
            with self.subTest(case=case['name']):
                result=identity.interpret(case['events'],case['event_index'])
                if case.get('transport_error'):
                    self.assertEqual(result['status'],case['expected_status'])
                    self.assertEqual(result['groups'],[])
                    self.assertIsNotNone(result['parse_issue'])
                    continue
                self.assertEqual(result['groups'][0]['status'],case['expected_status'])
                if case['expected_raw_hex']:
                    self.assertEqual(result['groups'][0]['records'][0]['raw_hex'],case['expected_raw_hex'])
                else:self.assertEqual(result['groups'][0]['records'],[])
        ordered=identity.interpret(VECTORS[1]['events'],1)['groups'][0]
        self.assertEqual(ordered['sequence_observed'],[3,1,5,2,4])
        self.assertTrue(ordered['sequence_reordered'])

    def test_VIN_syntax_checkdigit_and_padding_are_distinct(self):
        for vin,syntax,status in [('1M8GDM9AXKP042788',True,'matches'),('1M8GDM9A0KP042788',True,'mismatch'),('1M8GDM9AIKP042788',False,'not_evaluated_invalid_syntax'),('1m8GDM9AXKP042788',False,'not_evaluated_invalid_syntax')]:
            with self.subTest(vin=vin):
                result=identity.vin(vin.encode())
                self.assertEqual((result['syntax_valid'],result['check_digit_status']),(syntax,status))
                self.assertFalse(result['vehicle_identity_verified'])
        self.assertEqual(identity.records(4,b'A B '+bytes(12))[0]['calibration_id'],'A B ')
        self.assertIsNone(identity.records(4,b'A\0B'+bytes(13))[0]['calibration_id'])
        self.assertEqual(identity.records(6,bytes(4))[0]['calibration_verification_number_hex'],'00000000')

    def test_mixed_ECU_shared_and_conflicting_VINs_never_select_identity(self):
        case=VECTORS[10];event=dict(case['events'][0]);text=event['text']
        event['text']=text+text.replace('7E8','7E9')
        shared=identity.interpret([event],0)
        self.assertEqual(len(shared['identity_relationships']['shared_observed_identifiers']),1)
        event['text']=text+text.replace('7E8','7E9').replace('32333637','32333638')
        result=identity.interpret([event],0)
        self.assertEqual(result['identity_relationships']['VIN_conflict_status'],'conflicting_observed_VINs')
        self.assertFalse(result['vehicle_verified'])

    def test_earlier_counts_never_union_protocols_headers_or_future_events(self):
        case=VECTORS[0];count,reply=case['events']
        for events,index in [([reply,count],0),([dict(count,protocol=2),reply],1),([dict(count,text=count['text'].replace('486B10','496B10')),reply],1)]:
            result=identity.interpret(events,index)
            self.assertEqual(result['groups'][0]['status'],'identity_held')
            self.assertEqual(result['groups'][0]['records'],[])

    def test_authenticated_helper_raw_source_corruption_and_malformed_transport(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            with source_fixture(root) as review:
                doc={'schema_version':1,'owner':OWNER,'origin':'simulator','vehicle':{'reference':'one-car','dataset':'Ford-F-150','year':2000},'adapter':'simulator','events':VECTORS[10]['events']}
                raw=json.dumps(doc).encode();capture_id=captures.publish_json(root/'captures',raw)
                result=mcp.call('diagnostic_capture_identity',{'capture_id':capture_id,'event_index':0},root,capture_owner=OWNER)
                self.assertEqual(result['groups'][0]['records'][0]['vin'],'1G1JC5444R7252367')
                self.assertEqual(result['vehicle_claim'],doc['vehicle']);self.assertEqual(result['raw_sha256'],capture_id)
                self.assertTrue(result['source']['source_integrity_verified'])
                for owner in [None,OTHER]:
                    with self.assertRaises(ValueError):mcp.call('diagnostic_capture_identity',{'capture_id':capture_id,'event_index':0},root,capture_owner=owner)
                with self.assertRaises(ValueError):mcp.call('diagnostic_capture_identity',{'capture_id':capture_id,'event_index':0,'owner':OWNER},root,capture_owner=OWNER)
                path=root/next(iter(review['source_sha256']));path.write_bytes(b'corrupt')
                with self.assertRaises(ValueError):identity.retained(root,OWNER,capture_id,0,root)

    def test_calibration_candidates_missing_shared_conflicting_and_claims(self):
        def group(ids):return {'ecu':'7E8','records':[{'calibration_id':v} for v in ids]}
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            with source_fixture(root):
                for ids,status in [([], 'missing_identity'),(['UNKNOWN'],'missing_source_match'),(['SHARED'],'shared_source_candidates'),(['30717000','30677000'],'conflicting_source_matches'),(['30677000'],'single_source_candidate_unverified')]:
                    result=identity.calibration_matches(root,[group(ids)],{'dataset':'Ford-F-150','year':2000})
                    self.assertEqual(result['groups'][0]['status'],status)
                    self.assertIsNone(result['selected_engine']);self.assertIsNone(result['selected_vehicle'])
                    if ids==['30677000']:
                        c=result['groups'][0]['observations'][0]['candidates'][0]
                        self.assertFalse(c['claim_year_matches']);self.assertFalse(c['claim_dataset_matches'])
                path=root/'manufacturer-references/toyota-calibrations'/json.loads(identity.CAL_REVIEW.read_text())['document']['file']
                path.write_bytes(b'corrupt')
                with self.assertRaises(ValueError):identity.calibration_matches(root,[group(['30677000'])],{})

    def test_independent_responder_counts_and_unattributed_malformed_count(self):
        for case in [c for c in VECTORS if c['name'].startswith('independent_responder_count_')]:
            result=identity.interpret(case['events'],case['event_index'])
            group=result['groups'][0]
            self.assertEqual(group['status'],'identity_observed_unverified')
            self.assertEqual(group['count_evidence']['event_indices'],[0])
            self.assertEqual(group['records'][0]['raw_hex'],case['expected_raw_hex'])
        case=next(c for c in VECTORS if c['name']=='unattributable_malformed_count')
        group=identity.interpret(case['events'],case['event_index'])['groups'][0]
        self.assertEqual(group['count_evidence']['status'],'unattributed_earlier_count_parse_error')
        self.assertEqual(group['count_evidence']['unattributed_count_event_indices'],[1])
        self.assertEqual(group['records'],[])

    def test_prompt_boundary_never_assembles_identity_or_loses_raw_evidence(self):
        for case in [c for c in VECTORS if c.get('transport_error')]:
            with tempfile.TemporaryDirectory() as folder:
                root=Path(folder)
                with source_fixture(root):
                    doc={'schema_version':1,'owner':OWNER,'origin':'simulator','vehicle':{'reference':'car','dataset':'Ford-F-150','year':2000},'events':case['events']}
                    raw=json.dumps(doc).encode();capture_id=captures.publish_json(root/'captures',raw)
                    r=mcp.call('diagnostic_capture_identity',{'capture_id':capture_id,'event_index':case['event_index']},root,capture_owner=OWNER)
                    self.assertEqual(r['status'],'capture_parse_error');self.assertEqual(r['groups'],[])
                    self.assertEqual(r['raw_event']['text'],case['events'][case['event_index']]['text'])
                    self.assertEqual((root/'captures'/(capture_id+'.json')).read_bytes(),raw)

    def test_optional_calibration_enrichment_unavailable_preserves_identity(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            with source_fixture(root):
                doc={'schema_version':1,'owner':OWNER,'origin':'simulator','vehicle':{'reference':'car','dataset':'Ford-F-150','year':2000},'events':next(c for c in VECTORS if c['name']=='retained_Toyota_exact_CALID')['events']}
                raw=json.dumps(doc).encode();capture_id=captures.publish_json(root/'captures',raw)
                path=root/'manufacturer-references/toyota-calibrations'/json.loads(identity.CAL_REVIEW.read_text())['document']['file']
                for operation in [lambda:path.unlink(),lambda:path.write_bytes(b'corrupt')]:
                    operation()
                    result=identity.retained(root,OWNER,capture_id,0,root)
                    self.assertEqual(result['groups'][0]['records'][0]['calibration_id'],'30677000')
                    self.assertEqual(result['source_candidates']['status'],'calibration_reference_unavailable')
                    self.assertIsNone(result['source_candidates']['selected_vehicle'])

    def test_raw_hash_and_malformed_original_retained(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            with source_fixture(root):
                doc={'schema_version':1,'owner':OWNER,'origin':'simulator','vehicle':{'reference':'car','dataset':'Ford-F-150','year':2000},'events':[{'protocol':6,'request':'0902','text':'7E8 22 00\r'}]}
                raw=json.dumps(doc).encode();capture_id=captures.publish_json(root/'captures',raw)
                r=identity.retained(root,OWNER,capture_id,0,root)
                self.assertIsNotNone(r['parse_issue']);self.assertEqual(r['raw_event']['text'],'7E8 22 00\r')
                (root/'captures'/(capture_id+'.json')).write_bytes(b'{}')
                with self.assertRaises(ValueError):identity.retained(root,OWNER,capture_id,0,root)

if __name__=='__main__':unittest.main()
