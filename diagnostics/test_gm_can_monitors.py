"""Generated replies and evidence: no real CAN bus, ECU, dongle or manufacturer PDF in CI."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, captures, catalog, elm, gm_can_monitors as gm, mcp, mode06

OWNER='11111111-1111-4111-8111-111111111111'
OTHER='22222222-2222-4222-8222-222222222222'


def generated_evidence(root):
    review=json.loads((catalog.PACKAGE/'gm-can-monitor-reviews.json').read_bytes())
    data=b'Generated GMLAN PDF placeholder, not publisher evidence or a car capture.'
    review['document']['sha256']=hashlib.sha256(data).hexdigest()
    catalog.save(root/gm.FOLDER/review['document']['file'],data)
    path=root/'generated-gm-can-review.json'
    catalog.save(path,review)
    return path


def payload(mid='A2',tid='0B',uid='24',value=2,low=0,high=10):
    return '46'+mid+tid+uid+''.join(f'{v&65535:04X}' for v in [value,low,high])


def frame(application,ecu='7E8'):
    data=bytes.fromhex(application)
    if len(data)<=7:
        frames=[bytes([len(data)])+data]
    else:
        frames=[bytes([0x10 | len(data)>>8,len(data)&255])+data[:6]]
        frames += [bytes([0x20 | (i+1)&15])+data[6+i*7:13+i*7] for i in range((len(data)-6+6)//7)]
    return '\n'.join(ecu+' '+' '.join(f'{v:02X}' for v in part.ljust(8,b'\x00')) for part in frames)


def document(owner=OWNER):
    replies=[frame(payload()),frame(payload(value=3)),frame(payload(value=4),'7E9'),
             frame('7F0678','7EA'),frame('46A20B24','7EB'),frame(payload(mid='A3'),'7EC')]
    return {'schema_version':1,'owner':owner,'origin':'simulator',
            'vehicle':{'reference':'generated-GM-CAN','dataset':'Chevrolet-Malibu','year':2005},
            'adapter':'Generated CAN ISO-TP text; no physical dongle',
            'events':[{'observed_at':'2026-12-07T12:00:00Z','protocol':6,'request':'06A2','text':'\n'.join(replies)}]}


class GMCanMonitorTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        self.review=generated_evidence(self.root)
        patcher=patch.object(gm,'REVIEWS',self.review)
        patcher.start();self.addCleanup(patcher.stop)

    def inspect(self, application=None, **args):
        return gm.inspect(self.root, application or payload(), protocol=6,
            **dict(dict(year=2005,model_label='Chevrolet Malibu',engine_liters=3.5,vin_engine_code='8'),**args))

    def caveat(self,application=None,n=4,**args):
        result=self.inspect(application,**args)
        return next(c for c in result['records'][0]['manufacturer_caveats'] if c['source']['definition']['footnote']==n)

    def test_only_misfire_test_value_multiplied_for_six_MIDs_limits_unchanged(self):
        for mid in range(0xA2,0xA8):
            item=self.caveat(payload(mid=f'{mid:02X}',value=2,high=10))
            self.assertEqual(item['interpretation']['manufacturer_adjusted_values'],{'test_value':20,'minimum':0,'maximum':10})
            self.assertFalse(item['interpretation']['numeric_within_adjusted_reported_limits'])
        self.assertEqual(self.inspect(payload(tid='0C'))['records'][0]['manufacturer_caveats'],[])
        self.assertEqual(self.inspect(payload(mid='A8'))['records'][0]['manufacturer_caveats'],[])

    def test_signed_time_division_does_not_relabel_as_seconds(self):
        result=self.caveat(payload('01','88','90',-1000,-2000,1000),n=3)['interpretation']
        self.assertEqual(result['manufacturer_adjusted_values'],{'test_value':-1,'minimum':-2,'maximum':1})
        self.assertEqual(result['unadjusted_UAS_values']['test_value'],-1000)
        self.assertEqual(result['unit'],'millisecond')
        self.assertTrue(result['numeric_within_adjusted_reported_limits'])

    def test_pressure_fourfold_correction_clamps_all_three_values_and_keeps_raw(self):
        result=self.inspect(payload('31','A9','FD',10000,-32768,32767),year=2006,
            model_label='Cadillac DTS',engine_liters=4.6,vin_engine_code='9')
        record=result['records'][0]
        effect=record['manufacturer_caveats'][0]['interpretation']
        self.assertEqual(record['raw_unsigned'],{'test_value':10000,'minimum':32768,'maximum':32767})
        self.assertEqual(effect['manufacturer_adjusted_values'],{'test_value':32.767,'minimum':-32.768,'maximum':32.767})
        self.assertEqual(effect['unit'],'kilopascal')
        self.assertFalse(result['raw_parse_unit_conversion_performed'])
        self.assertEqual(result['candidate_manufacturer_adjustment_count'],1)
        self.assertEqual(result['candidate_limit_comparison_count'],1)
        self.assertNotIn('unit_conversion_performed',result)
        self.assertFalse(result['vehicle_engine_ECU_binding_verified'])
        self.assertIsNone(result['healthy_assessment'])
        inverted=self.caveat(payload('31','A9','FD',0,2,-2),n=6,year=2006,model_label='Cadillac DTS',engine_liters=4.6,vin_engine_code='Y')
        self.assertIsNone(inverted['interpretation']['numeric_within_adjusted_reported_limits'])

    def test_missing_conflicting_qualifiers_and_wrong_UAS_never_adjust(self):
        for args,status in [({'model_label':None},'qualifiers_missing'),({'vin_engine_code':None},'qualifiers_missing'),
                ({'engine_liters':None},'qualifiers_missing'),({'year':2006},'source_scope_contradicted'),
                ({'vin_engine_code':'F'},'source_scope_contradicted'),({'model_label':'Chevrolet Equinox'},'source_scope_contradicted')]:
            item=self.caveat(**args)
            self.assertEqual(item['scope_assessment']['status'],status)
            self.assertIsNone(item['interpretation']['manufacturer_adjusted_values'])
        item=self.caveat(payload(uid='10'))
        self.assertEqual(item['interpretation']['status'],'source_UASID_does_not_match')
        self.assertIsNone(item['interpretation']['manufacturer_adjusted_values'])
        item=self.caveat(model_label='Chevrolet Equinox',engine_liters=3.4,vin_engine_code='F')
        self.assertEqual(item['interpretation']['manufacturer_adjusted_values']['test_value'],20)

    def test_cylinder_mapping_and_variant_scope_never_promote_base_Cobalt(self):
        for mid,expected in [('A3',3),('A4',4),('A5',2)]:
            item=self.caveat(payload(mid,tid='0C'),n=7,year=2007,model_label='Saturn Sky',engine_liters=2,vin_engine_code='X')
            self.assertEqual(item['interpretation']['source_cylinder_assignment'],expected)
        args=dict(year=2010,model_label='Chevrolet Cobalt',engine_liters=2,vin_engine_code='X')
        self.assertEqual(self.caveat(payload('02','81','0A'),n=8,**args)['scope_assessment']['status'],'qualifiers_missing')
        self.assertEqual(self.caveat(payload('02','81','0A'),n=8,variant='LS',**args)['scope_assessment']['status'],'source_scope_contradicted')
        self.assertEqual(self.caveat(payload('02','81','0A'),n=8,variant='SS',**args)['interpretation']['status'],'equality_cannot_establish_passing')

    def test_alias_unsupported_availability_and_ID_conflict_are_distinct(self):
        args=dict(year=2004,model_label='Cadillac SRX',engine_liters=4.6,vin_engine_code='A')
        alias=self.caveat(payload('01','89','06'),n=1,**args)
        self.assertFalse(alias['source']['definition']['automatic_ID_rewrite'])
        self.assertEqual(alias['interpretation']['status'],'guidance_only')
        self.assertEqual(self.caveat(payload('39','3B','32'),n=2,**args)['interpretation']['source_value_validity'],'invalid_by_source')
        cruze=dict(year=2011,model_label='Chevrolet Cruze',engine_liters=1.8,vin_engine_code='H')
        self.assertEqual(self.caveat(payload('01','91','90'),n=11,**cruze)['interpretation']['source_value_validity'],'invalid_by_source')
        self.assertEqual(self.caveat(payload('01','80','2B'),n=10,**cruze)['interpretation']['status'],'guidance_only')
        self.assertEqual(self.caveat(payload('01','80','16'),n=10,**cruze)['interpretation']['status'],'source_UASID_does_not_match')
        for tid in ['6C','C6']:
            item=self.caveat(payload('3D',tid,'11',89,0,88),n=5,year=2007,model_label='Buick Lucerne',engine_liters=3.8,vin_engine_code='2')
            self.assertEqual(item['interpretation']['status'],'source_identifier_conflict_no_interpretation')
            self.assertEqual(item['interpretation']['source_value_validity'],'not_established')

    def test_exact_reply_pattern_warning_does_not_apply_to_other_UAS(self):
        item=self.caveat(payload('3A','C0','31',100,0,100),n=12)
        self.assertEqual(item['scope_assessment']['status'],'source_reply_pattern_only')
        self.assertTrue(item['interpretation']['raw_test_equals_reported_maximum'])
        self.assertIsNone(item['interpretation']['failure_state'])
        other=self.caveat(payload('3A','C0','FD'),n=12)
        self.assertEqual(other['interpretation']['status'],'source_UASID_does_not_match')

    def test_reference_context_clauses_and_literal_era_notes_remain_unverified(self):
        rows=list(gm.records(self.root))
        self.assertEqual(Counter(r['kind'] for r in rows),{'gm_can_monitor_caveat':12,'gm_can_monitor_scope_reference':9,'gm_can_monitor_source_issue':1,'vehicle_monitor_applicability':7})
        issue=next(r for r in rows if r['kind']=='gm_can_monitor_source_issue')
        self.assertFalse(issue['definition']['executable'])
        later=next(r for r in rows if r['key']=='GM-GMLAN-footnote-21')
        self.assertEqual(later['definition']['model_year_min'],2022)
        era=next(r for r in rows if r['key']=='GM-GMLAN-footnote-15')['definition']
        self.assertEqual(era['source_only_scope']['source_model_labels'][0],'Chevrolet Cololrado')
        self.assertEqual(era['source_only_scope']['engine_alternatives'][0]['engine_rpo'],'LKH')
        with sqlite3.connect(self.root/'references.sqlite3') as db:
            db.execute('CREATE TABLE records(kind TEXT, scope TEXT, key TEXT, definition TEXT)')
            db.executemany('INSERT INTO records VALUES(?,?,?,?)',[(r['kind'],r['scope'],r['key'],json.dumps(r)) for r in rows])
        context=applicability.context(self.root,'Chevrolet-Cobalt',2010)
        monitor=next(r for r in context['manufacturer_monitor_references'] if r['key']=='GM-GMLAN:Chevrolet-Cobalt:2010')
        self.assertEqual(monitor['definition']['source_scope_clauses'][0]['clause']['variant'],'SS')
        self.assertFalse(context['catalog_ready'])

    def test_source_integrity_and_input_validation(self):
        for args in [{'year':True},{'year':1999},{'engine_liters':True},{'engine_liters':float('nan')},
                     {'vin_engine_code':'xx'},{'model_label':'bad\nlabel'},{'variant':False}]:
            with self.assertRaises(ValueError):self.inspect(**args)
        with self.assertRaises(ValueError):gm.inspect(self.root,payload(),2,2005)
        with self.assertRaises(ValueError):self.inspect('46'+'AA'*512)
        doc=json.loads(self.review.read_bytes())['document']
        (self.root/gm.FOLDER/doc['file']).write_bytes(b'changed')
        with self.assertRaises(ValueError):list(gm.records(self.root))
        with self.assertRaises(ValueError):self.inspect()

    def test_MCP_real_stdio_preserves_raw_and_candidate_adjustment(self):
        requests=[{'jsonrpc':'2.0','id':1,'method':'initialize','params':{'protocolVersion':'2025-11-25'}},
                  {'jsonrpc':'2.0','method':'notifications/initialized'},
                  {'jsonrpc':'2.0','id':2,'method':'tools/list'},
                  {'jsonrpc':'2.0','id':3,'method':'tools/call','params':{'name':'diagnostic_gm_can_monitor','arguments':{'payload':payload(),'protocol':6,'year':2005,'model_label':'Chevrolet Malibu','engine_liters':3.5,'vin_engine_code':'8'}}}]
        # This subprocess uses an explicitly generated review override.
        command='from pathlib import Path; from diagnostics import gm_can_monitors,mcp; gm_can_monitors.REVIEWS=Path(__import__("sys").argv[1]); mcp.serve(Path(__import__("sys").argv[2]))'
        process=subprocess.run([sys.executable,'-c',command,str(self.review),str(self.root)],input=''.join(json.dumps(r)+'\n' for r in requests),text=True,capture_output=True,check=True)
        replies={r['id']:r for r in map(json.loads,process.stdout.splitlines())}
        names=[t['name'] for t in replies[2]['result']['tools']]
        self.assertEqual(len(names),len(set(names)))
        result=json.loads(replies[3]['result']['content'][0]['text'])
        record=result['records'][0]
        self.assertEqual(record['raw_unsigned']['test_value'],2)
        self.assertEqual(record['manufacturer_caveats'][0]['interpretation']['manufacturer_adjusted_values']['test_value'],20)
        self.assertIsNone(result['healthy_assessment'])


class RawCanMonitorObservationTests(unittest.TestCase):
    def test_availability_negative_and_strict_grammar_on_all_classic_CAN_protocols(self):
        for protocol in (6,7,8,9):
            availability=mode06.decode_raw_payload('46E000000003',protocol,0xE0)
            self.assertEqual(availability['records'][0]['supported_mids'],['FF'])
            self.assertEqual(availability['records'][0]['reserved_out_of_byte_bits'],['100'])
            self.assertEqual(mode06.decode_raw_payload('7F0678',protocol)['negative_response_code'],'78')
            for malformed in ['46','46A20B24','46A20B2400020000000A00','460000000000A20B2400020000000A']:
                with self.assertRaises(ValueError):mode06.decode_raw_payload(malformed,protocol)
            with self.assertRaises(ValueError):mode06.decode_raw_payload(payload(mid='A3'),protocol,0xA2)

    def test_raw_parser_all_unit_bytes_and_word_boundaries_without_catalog_access(self):
        with patch.object(mode06,'_definitions',side_effect=AssertionError('raw parser must not read catalog')):
            for uid in range(256):
                for value in (0,32767,32768,65535):
                    result=mode06.decode_raw_payload(payload(uid=f'{uid:02X}',value=value,low=32768,high=65535),6)
                    record=result['records'][0]
                    self.assertEqual(record['raw_unsigned'],{'test_value':value,'minimum':32768,'maximum':65535})
                    self.assertEqual(record['unit_and_scaling_id'],f'{uid:02X}')
                    self.assertIsNone(record['decoded'])
                    self.assertFalse(result['unit_conversion_performed'])
                    self.assertFalse(result['limit_comparison_performed'])

    def test_capture_retention_keeps_ECUs_duplicates_errors_and_owner_scope(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            summary=captures.retain(root,json.dumps(document()).encode())
            detail=captures.inspect(root,OWNER,summary['capture_id'])
            self.assertTrue(detail['raw_integrity_verified'])
            messages=detail['event']['capture']['messages']
            self.assertEqual([m['ecu'] for m in messages],['7E8','7E8','7E9','7EA','7EB','7EC'])
            self.assertTrue(messages[0]['can_monitor_response']['records'][0]['duplicate_record_key'])
            self.assertTrue(messages[1]['can_monitor_response']['records'][0]['duplicate_record_key'])
            self.assertFalse(messages[2]['can_monitor_response']['records'][0]['duplicate_record_key'])
            self.assertEqual(messages[3]['can_monitor_response']['negative_response_code'],'78')
            self.assertIn('can_monitor_decode_issue',messages[4])
            self.assertIsNone(messages[5]['can_monitor_response'])
            self.assertEqual(messages[5]['status'],'does_not_match_request')
            self.assertEqual(captures.search(root,OTHER),[])
            preview=summary['event_previews'][0]['messages'][0]['can_monitor_response']
            self.assertEqual(preview['records'][0]['raw_unsigned']['test_value'],2)
            self.assertIsNone(preview['records'][0]['decoded'])

    def test_bounded_preview_does_not_drop_full_records_or_incomplete_streams(self):
        doc=document()
        multi='46'+''.join(payload(tid=f'{i:02X}')[2:] for i in range(6))
        doc['events'][0]['text']=frame(multi)+'\n7E9 10 0A 46 A2 0B 24 00 01'
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            summary=captures.retain(root,json.dumps(doc).encode())
            preview=summary['event_previews'][0]
            self.assertFalse(preview['capture_complete'])
            monitor=preview['messages'][0]['can_monitor_response']
            self.assertEqual(monitor['record_count'],6)
            self.assertEqual(len(monitor['records']),4)
            self.assertTrue(monitor['records_truncated'])
            full=captures.inspect(root,OWNER,summary['capture_id'])['event']['capture']['messages'][0]['can_monitor_response']
            self.assertEqual(len(full['records']),6)

    def test_old_summary_requires_explicit_reimport_without_changing_content_identity(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            original=json.dumps(document()).encode()
            summary=captures.retain(root,original)
            old=json.loads(json.dumps(summary))
            for item in old['event_previews'][0]['messages']:
                item.pop('can_monitor_response',None)
            with sqlite3.connect(root/'captures.sqlite3') as db:
                db.execute('UPDATE captures SET summary=?',(json.dumps(old),))
            with self.assertRaisesRegex(ValueError,'re-import to repair'):
                captures.search(root,OWNER)
            repaired=captures.retain(root,original)
            self.assertEqual(repaired,summary)
            self.assertEqual(repaired['capture_id'],hashlib.sha256(original).hexdigest())
            self.assertEqual(captures.search(root,OWNER),[repaired])

    def test_reader_attaches_raw_monitor_without_catalog_or_vehicle_inference(self):
        from diagnostics.test_elm import ELMClientTests
        # Reuse the local socket server helper; no external TCP endpoint is opened.
        helper=ELMClientTests();self.addCleanup(helper.doCleanups)
        client,received,errors=helper.serve([('ATSH7DF','OK'),('ATCRA','OK'),('06A2',frame(payload()))])
        client.protocol=6
        self.addCleanup(client.close)
        result=client.read('06A2')
        monitor=result['messages'][0]['can_monitor_response']
        self.assertEqual(monitor['records'][0]['raw_unsigned']['test_value'],2)
        self.assertFalse(monitor['unit_conversion_performed'])
        self.assertEqual(received,['ATSH7DF','ATCRA','06A2'])
        self.assertEqual(errors,[])


if __name__=='__main__':unittest.main()
