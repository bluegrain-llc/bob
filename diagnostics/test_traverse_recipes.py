from collections import Counter
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import coverage_cards, decode, mcp, references, traverse_recipes as traverse
from diagnostics.test_coverage_cards import card_fixture, standard_fixture


class TraverseTests(unittest.TestCase):
    def test_all_years_exact_EPA_and_manufacturer_facts_keep_joins_unresolved(self):
        manifest, payloads, _ = traverse.inputs()
        snapshot = json.loads(payloads['Chevrolet-Traverse/default.json'])
        self.assertEqual(len(snapshot['commands']),130)
        self.assertEqual(sum(len(c['signals']) for c in snapshot['commands']),133)
        self.assertEqual(manifest['files']['Chevrolet-Traverse/default.json']['sha256'],traverse.SNAPSHOT)
        self.assertEqual(json.loads(payloads['Chevrolet-Traverse/provenance.json'])['commit'],'a7bdfc6f0ebb31c45c07018e828a89470acfbbf1')
        rows = list(traverse.records())
        self.assertEqual(Counter(r['kind'] for r in rows), {'traverse_manufacturer_fact':18,
            'traverse_source_read_recipe':22, 'traverse_checkpoint_preparation':18,
            'traverse_configuration_preparation':40})
        for year in traverse.YEARS:
            q = traverse.query(year)
            self.assertTrue(q['configurations'])
            self.assertIsNone(q['EPA_to_manufacturer_join'])
            self.assertIsNone(q['checkpoint']['definition']['installed_binding'])
            for config in q['configurations']:
                self.assertIsNone(config['definition']['engine_transmission_controller_calibration_binding'])
                self.assertFalse(config['definition']['auto_execute'])
        for year, engine, labels in [(2010,'LLT',['A-6','AWD-Auto - 6']), (2015,'LLT',['M7V','M7X']),
                                     (2020,'LFY',['M3W','M3V']), (2025,'LK0',['MF8'])]:
            q = traverse.query(year, fact_id=f'gm-matrix:{year}:{engine}')
            fact = q['selected_manufacturer_facts'][0]
            self.assertEqual(fact['transmission_labels'], labels)
            self.assertEqual(fact['source']['provider'], 'General Motors')
            self.assertIsNone(fact['read_route'])
        self.assertEqual(traverse.query(2018, fact_id='gm-matrix:2018:LTGg')['selected_manufacturer_facts'][0]['displacement_liters'],2.0)
        self.assertEqual(traverse.query(2010)['selected_manufacturer_facts'][0]['VIN8_source'],'V')
        self.assertIn('GMT-561',traverse.query(2009)['checkpoint']['definition']['manufacturer_gap'])
        for args in [(2008,None,None),(True,None,None),(2015,'1',None),(2020,None,'gm-matrix:2025:LK0')]:
            with self.assertRaises(ValueError): traverse.query(*args)
        epa_id = traverse.query(2015)['configurations'][0]['definition']['EPA_id']
        self.assertEqual(len(traverse.query(2015,epa_id)['configurations']),1)
        with self.assertRaises(ValueError): traverse.query(2020,epa_id)

    def test_eight_thermal_routes_never_merge_DID_or_ECU_and_all_source_formulas(self):
        recipes = list(traverse._recipes(*traverse.inputs()))
        thermal = [r for r in recipes if 'ATF_T' in r['signal']['id'] or 'TF_T_FLTED' in r['signal']['id']]
        self.assertEqual(len(thermal),8)
        self.assertEqual(len({(r['transmit_id'],r['response_ecu'],r['request']) for r in thermal}),8)
        for row in thermal:
            self.assertEqual(row['application_bytes'],4)
            self.assertEqual([decode.decode_signal(row['signal'],bytes([n]))['value'] for n in (0,40,125,255)],[-40,0,85,215])
        expected = {'TRAVERSE_MAF':('04D2',12.34), 'TRAVERSE_ETHANOL_CONTENT_FUEL':('FF',100),
                    'TRAVERSE_EOP_DA11':('7D',500), 'TRAVERSE_EOT_DA11':('7D',85),
                    'TRAVERSE_TC_SLIP_VSS':('FFF8',-1), 'TRAVERSE_FUEL_RATE':('0064',5),
                    'TRAVERSE_TOTAL_FUEL_CONSUMPTION_RATE':('0064',2),
                    'TRAVERSE_FUEL_INJECTION_C1':('03E8',1), 'TRAVERSE_FUEL_INJECTION_C2':('FFFF',1000)}
        for signal,(raw,value) in expected.items():
            recipe = next(r for r in recipes if r['signal']['id']==signal)
            self.assertAlmostEqual(decode.decode_signal(recipe['signal'],raw)['value'],value)
            self.assertFalse(recipe['auto_execute'])
            self.assertIsNone(recipe['installed_binding'])

    def test_original_replay_audit_rejects_wrong_geometry_and_expected_values(self):
        report=traverse.audit()
        self.assertEqual(Counter(r['status'] for r in report['source_replays']),
            {'matched_exact_route_and_geometry':105,'rejected_source_geometry':5,'rejected_source_expected_value':2})
        failed=[r for r in report['source_replays'] if r['status']=='rejected_source_expected_value']
        self.assertEqual({r['source_year'] for r in failed},{2012,2015})
        self.assertEqual({r['recipe'] for r in failed},{'traverse-source:TRAVERSE_EOT_DA11'})
        multi=[r for r in report['source_replays'] if r['source_year']==2012 and 'ATF_T' in r['recipe']]
        self.assertTrue(multi)
        self.assertTrue(all(r['ignored_other_ECU_responses']==1 for r in multi))
        self.assertEqual(report['installed_bindings'],0)

    def test_response_requires_exact_route_length_echo_protocol_and_source_state(self):
        args=dict(recipe_id='traverse-source:TRAVERSE_ATF_T',year=2012,protocol=6,
                  transmit_id='7E2',response_ecu='7EA',application_response='6219407D')
        good=traverse.inspect(**args)
        self.assertEqual(good['source_interpretation']['value'],85)
        self.assertIsNone(good['selected_vehicle_value'])
        other=traverse.inspect(**dict(args,recipe_id='traverse-source:TRAVERSE_ATF_T_VAR_1',transmit_id='7E0',response_ecu='7E8',application_response='6219407C'))
        self.assertEqual(other['source_interpretation']['value'],84)
        for changes in [dict(protocol=7),dict(protocol=True),dict(year=True),dict(transmit_id='7E0'),dict(response_ecu='7E8'),
                        dict(application_response='621940'),dict(application_response='6219407D00'),
                        dict(application_response='6219417D'),dict(application_response='04406219407D'),
                        dict(application_response='7F2331'),dict(application_response='7F223100'),
                        dict(application_response='7'),dict(recipe_id='silverado-can:SILVERADO_ATF_T')]:
            with self.subTest(changes=changes),self.assertRaises(ValueError): traverse.inspect(**dict(args,**changes))
        negative=traverse.inspect(**dict(args,application_response='7F2231'))
        self.assertEqual((negative['status'],negative['negative_response_code']),('negative_response','31'))
        for outcome in ('no_data','timeout','unsupported'):
            result=traverse.inspect(**dict(args,application_response='',outcome=outcome))
            self.assertEqual(result['status'],outcome)
            self.assertIsNone(result['source_interpretation'])
            with self.assertRaises(ValueError): traverse.inspect(**dict(args,outcome=outcome))
        held=traverse.inspect(**dict(args,year=2020))
        self.assertEqual(held['status'],'held_no_interpretation')
        self.assertIsNone(held['source_interpretation'])
        recipes=list(traverse._recipes(*traverse.inputs()))
        unsupported=next((r,y) for r in recipes for y in traverse.YEARS if traverse._state(r,y)=='held_source_unsupported_report')
        row,year=unsupported
        result=traverse.inspect(row['id'],year,6,row['transmit_id'],row['response_ecu'],row['positive_echo']+'00'*(row['application_bytes']-3))
        self.assertEqual(result['source_state'],'held_source_unsupported_report')
        self.assertIsNone(result['source_interpretation'])

    def test_evidence_bytes_symlinks_paths_bounds_and_snapshot_fail_closed(self):
        for mode in ('mutation','symlink','traversal','size','snapshot'):
            with tempfile.TemporaryDirectory() as tmp:
                target=Path(tmp)/'evidence';shutil.copytree(traverse.EVIDENCE,target)
                manifest=json.loads((target/'manifest.json').read_bytes())
                path=target/'Chevrolet-Traverse/default.json'
                if mode=='mutation':path.write_bytes(path.read_bytes()+b' ')
                elif mode=='symlink':
                    original=Path(tmp)/'original';path.rename(original);path.symlink_to(original)
                elif mode=='traversal':manifest['files']['../escape']=manifest['files'].pop('Chevrolet-Traverse/default.json')
                elif mode=='size':manifest['files']['Chevrolet-Traverse/default.json']['bytes']=1024*1024+1
                else:
                    replacement=path.read_bytes()+b' '
                    path.write_bytes(replacement)
                    manifest['files']['Chevrolet-Traverse/default.json']={'bytes':len(replacement),'sha256':hashlib.sha256(replacement).hexdigest()}
                (target/'manifest.json').write_text(json.dumps(manifest))
                with patch.object(traverse,'EVIDENCE',target):
                    if mode=='snapshot':
                        with self.assertRaisesRegex(ValueError,'differs from reviewed snapshot'):traverse.query(2025)
                    else:
                        with self.assertRaises(ValueError):traverse.query(2025)

    def test_runtime_MCP_tools_work_without_site_packages_or_PyYAML(self):
        script = """
import importlib.util
import json
from pathlib import Path
from diagnostics import mcp
assert importlib.util.find_spec('yaml') is None
config=mcp.call('diagnostic_traverse_configuration',{'year':2025},Path('/unused'))
args=dict(recipe_id='traverse-source:TRAVERSE_ATF_T',year=2012,protocol=6,
          transmit_id='7E2',response_ecu='7EA',application_response='6219407D')
reply=mcp.call('diagnostic_traverse_source_response',args,Path('/unused'))
no_data=mcp.call('diagnostic_traverse_source_response',dict(args,application_response='',outcome='no_data'),Path('/unused'))
print(json.dumps([config['checkpoint']['key'],reply['source_interpretation']['value'],no_data['status']]))
"""
        result=subprocess.run([sys.executable,'-S','-c',script],cwd=Path(__file__).resolve().parent.parent,
                              capture_output=True,text=True,timeout=30,check=True)
        self.assertEqual(json.loads(result.stdout),['traverse-checkpoint:2025',85,'no_data'])

    def test_explicit_source_audit_detects_changed_checked_qualification(self):
        with tempfile.TemporaryDirectory() as tmp:
            target=Path(tmp)/'evidence';shutil.copytree(traverse.EVIDENCE,target)
            path=target/'replay-review.json';review=json.loads(path.read_bytes())
            review['recipes']['traverse-source:TRAVERSE_MAF']['replays'][0]['expected']='changed source expectation'
            payload=(json.dumps(review)+'\n').encode();path.write_bytes(payload)
            manifest=json.loads((target/'manifest.json').read_bytes())
            manifest['files'][path.name]={'bytes':len(payload),'sha256':hashlib.sha256(payload).hexdigest()}
            (target/'manifest.json').write_text(json.dumps(manifest))
            with patch.object(traverse,'EVIDENCE',target),self.assertRaisesRegex(ValueError,'differs from original source audit'):
                traverse.audit()

    def test_helper_reference_and_card_expose_manufacturer_selectors_and_gaps(self):
        q=mcp.call('diagnostic_traverse_configuration',{'year':2025,'fact_id':'gm-matrix:2025:LK0'},Path('/unused'))
        self.assertEqual(q['selected_manufacturer_facts'][0]['engine_RPO'],'LK0')
        result=mcp.call('diagnostic_traverse_source_response',dict(recipe_id='traverse-source:TRAVERSE_MAF',year=2023,protocol=6,
            transmit_id='7E0',response_ecu='7E8',application_response='62001004D2'),Path('/unused'))
        self.assertEqual(result['source_interpretation']['value'],12.34)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);references.index(root)
            self.assertEqual(len(references.search(root,'traverse_manufacturer_fact',kind='traverse_manufacturer_fact',limit=100)),18)
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            with standard_fixture(root):
                card_fixture(root);coverage_cards.build(root)
                card=coverage_cards.query(root,'Chevrolet-Traverse',2025)['traverse_configuration_preparation']
                self.assertEqual(card['manufacturer_fact_ids'],['gm-matrix:2025:LK0'])
                self.assertIn('missing_exact',card['module_outcomes']['SRS'])
                self.assertIsNone(card['installed_binding'])
                self.assertIn('traverse_recipes.py',json.loads((root/'coverage-card-summary.json').read_bytes())['input_sha256'])


if __name__=='__main__':unittest.main()
