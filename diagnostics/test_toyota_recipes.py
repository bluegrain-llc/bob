import ast
import __future__
import hashlib
import json
from pathlib import Path
import random
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, mcp, toyota_legacy_read as legacy, toyota_recipes as recipes


class PreparationTests(unittest.TestCase):
    def test_all_eighteen_checkpoints_preserve_exact_epa_and_source_evidence(self):
        rows = list(recipes.records())
        checkpoints = [r for r in rows if r['kind'] == 'toyota_checkpoint_preparation']
        configurations = [r for r in rows if r['kind'] == 'toyota_configuration_preparation']
        reads = {r['key']: r for r in rows if r['kind'] == 'toyota_legacy_read_recipe'}
        self.assertEqual([(r['definition']['year'],r['definition']['dataset']) for r in checkpoints],
                         [(y,d) for y in recipes.YEARS for d in recipes.DATASETS])
        self.assertEqual(len(configurations), 115)
        self.assertEqual(len(reads), 18)
        for checkpoint in checkpoints:
            data = checkpoint['definition']
            exact = [r for r in configurations if r['definition']['checkpoint_reference'] == checkpoint['key']]
            self.assertEqual(data['EPA_ids'], [r['definition']['EPA_id'] for r in exact])
            self.assertEqual(len(data['recipes']), 6)
            for ref in data['recipes']:
                recipe = reads[ref['reference']]['definition']
                self.assertEqual(recipe['dataset'], data['dataset'])
                self.assertIsNone(recipe['installed_engine_ECU_binding'])
                self.assertFalse(recipe['automatic_execution'])
                self.assertEqual(recipe['generated_example']['arguments']['category_id'],recipe['source_connection']['connection']['category_id'])
            for config in exact:
                self.assertEqual(len(config['definition']['standard_core']['requests']),24)
                self.assertIsNone(config['definition']['engine_identity']['manufacturer_engine_code'])
                self.assertFalse(config['definition']['automatic_enhanced_polling'])
            self.assertIsNone(data['identity']['installed_engine_ECU_binding'])
            for platform in data['identity']['platforms']:
                for ecu in platform['engine_ECU_firmware']:
                    self.assertEqual(ecu['ecu'],'engine')
                    self.assertEqual(hashlib.sha256(bytes.fromhex(ecu['version_hex'])).hexdigest(),ecu['version_sha256'])
        with tempfile.TemporaryDirectory() as root:
            result=mcp.call('diagnostic_toyota_configuration',{'dataset':'Toyota-Camry','year':2000},Path(root),False)
            self.assertEqual(result['checkpoint']['key'],'toyota-checkpoint:Toyota-Camry:2000')
        with self.assertRaises(ValueError): recipes.query('Toyota-Camry',2000,epa_id=configurations[-1]['definition']['EPA_id'])
        with self.assertRaises(ValueError): recipes.query('Toyota-Camry',True)

    def test_packaged_fact_tamper_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            import shutil
            target=Path(directory)/'evidence';shutil.copytree(recipes.EVIDENCE,target)
            (target/'source-recipes.json').write_text('{}')
            with patch.object(recipes,'EVIDENCE',target),self.assertRaises(ValueError): recipes.inputs()

    def test_pinned_mit_pure_functions_agree_with_local_arithmetic_and_placement(self):
        """Execute inspected pure MIT functions only, not upstream programs/DLLs."""
        folder=catalog.PACKAGE/'toyota-legacy-evidence'
        review=json.loads(legacy.REVIEW_PATH.read_bytes())
        selected={
            'tools/techstream/native_conversion.py':{'signed32','convert_scalar'},
            'tools/techstream/gts/legacy_freeze.py':{'extract_legacy_scalar','_i32','_trunc_div','_live_value'},
            'tools/techstream/gts/legacy_pid.py':{'expand_p4_pid','legacy_pid_request'},
        }
        namespace={}
        for name,names in selected.items():
            data=(folder/name).read_bytes()
            self.assertEqual(hashlib.sha256(data).hexdigest(),review['hashes'][name])
            tree=ast.parse(data)
            functions=[n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name in names]
            self.assertEqual({n.name for n in functions},names)
            exec(compile(ast.Module(body=functions,type_ignores=[]),name,'exec',
                         flags=__future__.annotations.compiler_flag,dont_inherit=True),namespace)
        rng=random.Random(35)
        for _ in range(300):
            width=rng.randrange(1,33);start=rng.randrange(0,33);end=start+width-1
            payload=rng.randbytes((end+8)//8)
            raw=(int.from_bytes(payload,'big')>>(len(payload)*8-end-1))&((1<<width)-1)
            self.assertEqual(namespace['extract_legacy_scalar'](payload,start,end),raw)
            mul=rng.randrange(-2**31,2**31);div=rng.choice([0,1,-1,2,128,-2**31]);offset=rng.randrange(-2**31,2**31);mode=rng.choice([0,1,3])
            basic=legacy.scalar(raw,width,mul,div,offset,mode)
            self.assertEqual(namespace['convert_scalar'](raw,width,mul,div,offset,mode),basic)
            for kind in legacy.SPECIAL:
                row=dict(data_type=kind,mul=mul,div=div,offset=offset)
                self.assertEqual(legacy.live(raw,row,basic),namespace['_live_value'](raw,kind,row,basic))
        for compact,support in [(b'\xAB\xCD',b'\x80\x00\x01'),(b'\xAB\xCD',b'\x00\x00'),(b'\xAB',b'\x01')]:
            expected=namespace['expand_p4_pid'](compact,support)
            consumed=iter(compact)
            self.assertEqual(expected,bytes(next(consumed) if b else 0 for b in support))
        self.assertEqual(namespace['legacy_pid_request']({'pid':5},bytes.fromhex('010000')),bytes.fromhex('010500'))


if __name__=='__main__': unittest.main()
