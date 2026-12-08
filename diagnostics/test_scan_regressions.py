"""Regression cases from scan 10, using generated inputs only."""
from contextlib import closing
import hashlib
import io
import json
import os
from pathlib import Path
import sqlite3
import stat
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import captures, catalog, decode, elm, fixtures, identity, plans, references, ssm
from diagnostics.test_ssm import XML
from diagnostics.test_xgauge import generated_evidence, decode as decode_xgauge


class ScanRegressionTests(unittest.TestCase):
    def test_standard_replay_pins_its_formula_and_retains_qualified_negative_support(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            pointer = '/commands/0/signals/0'
            definition = {'dataset': 'SAEJ1979', 'pointer': pointer, 'provenance': {'commit': '0' * 40},
                          'request': {'hdr': '7DF', 'cmd': {'01': '05'}},
                          'signal': {'id': 'ECT', 'fmt': {'len': 8, 'add': -40}}}
            with closing(sqlite3.connect(root / 'catalog.sqlite3')) as db, db:
                db.execute('CREATE TABLE definitions(definition TEXT)')
                db.execute('INSERT INTO definitions VALUES(?)', (json.dumps(definition),))
            example = {'dataset': 'Toyota-Sienna', 'year': 2018, 'command_id': '7E0.0105', 'status': 'matched',
                       'source_url': 'https://example.invalid/fixture', 'source_sha256': '0' * 64, 'license': 'test', 'case_index': 0,
                       'results': [{'status': 'matched_source_expected', 'formula_dataset': 'SAEJ1979',
                                    'matching_definition_pointers': [pointer], 'decoded_attempts': [
                                        {'definition_pointer': pointer, 'definition_sha256': fixtures.definition_digest(definition), 'value': 60}]}]}
            with closing(sqlite3.connect(root / 'fixture-evidence.sqlite3')) as db, db:
                db.execute('CREATE TABLE evidence(dataset TEXT,year INTEGER,command_id TEXT,status TEXT,evidence TEXT)')
                db.execute('INSERT INTO evidence VALUES(?,?,?,?,?)', ('Toyota-Sienna', 2018, '7E0.0105', 'matched', json.dumps(example)))
            name = 'tests/test_cases/2018/command_support.yaml'
            payload = b'model_year: 2018\nunsupported_commands_by_ecu:\n  7E0: ["7E0.0105:ECT"]\n'
            folder = root / 'fixtures/Toyota-Sienna'
            catalog.save(folder / name, payload)
            catalog.save(folder / 'manifest.json', {'dataset': 'Toyota-Sienna', 'commit': '1' * 40, 'license': 'test',
                         'hashes': {name: hashlib.sha256(payload).hexdigest()}})
            plans.build(root)
            plan = plans.search(root, 'Toyota-Sienna', 2018)[0]
            self.assertIn('upstream_unsupported_report_for_this_year', plan['warnings'])
            definition['signal']['fmt']['add'] = 0
            with closing(sqlite3.connect(root / 'catalog.sqlite3')) as db, db:
                db.execute('UPDATE definitions SET definition=?', (json.dumps(definition),))
            with self.assertRaisesRegex(ValueError, 'formula snapshot'):
                plans.build(root)

    def test_mcp_survives_bad_maps_nested_json_and_nonfinite_ids(self):
        messages = [json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize"}),
                    json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"})]
        for bad in (None, []):
            with self.assertRaises(ValueError):
                decode.decode_signal({"fmt": {"len": 8, "map": bad}}, "00")
            messages.append(json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {
                "name": "diagnostic_decode_signal", "arguments": {"signal": {"fmt": {"len": 8, "map": bad}}, "signal_bytes": "00"}}}))
        messages += ['{"jsonrpc":"2.0","id":1e400,"method":"ping"}', '[' * 2000 + '0' + ']' * 2000,
                     '{"jsonrpc":"2.0","id":3,"method":"ping"}']
        result = subprocess.run([sys.executable, "-m", "diagnostics.mcp"], input="\n".join(messages) + "\n",
                                text=True, capture_output=True, timeout=10, check=True)
        responses = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertTrue(responses[1]["result"]["isError"])
        self.assertTrue(responses[2]["result"]["isError"])
        self.assertIsNone(responses[3]["id"])
        self.assertIn("error", responses[4])
        self.assertEqual(responses[-1], {"jsonrpc": "2.0", "id": 3, "result": {}})

    def test_isotp_does_not_cross_a_command_prompt(self):
        with self.assertRaisesRegex(ValueError, "prompt-delimited"):
            elm.parse_response('7E8 10 0A 62 12 34 01 02 03\r>\r7E8 21 04 05 06 07\r>', 6, '221234')
        self.assertTrue(elm.parse_response('7E8 03 41 05 64\r>', 6, '0105')["capture_complete"])

    def test_overlapping_database_builds_publish_their_own_complete_output(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'catalog.sqlite3'
            with catalog.database_build(target) as first:
                first.execute('CREATE TABLE marker(value TEXT)')
                first.execute("INSERT INTO marker VALUES('first')")
                with catalog.database_build(target) as second:
                    second.execute('CREATE TABLE marker(value TEXT)')
                    second.execute("INSERT INTO marker VALUES('second')")
                with closing(sqlite3.connect(target)) as reader:
                    self.assertEqual(reader.execute('SELECT value FROM marker').fetchone()[0], 'second')
            with closing(sqlite3.connect(target)) as reader:
                self.assertEqual(reader.execute('SELECT value FROM marker').fetchone()[0], 'first')
            with self.assertRaises(RuntimeError):
                with catalog.database_build(target):
                    raise RuntimeError('interrupted')
            self.assertEqual(list(Path(temporary).glob('*.build.*')), [])

    def test_immutable_capture_syncs_its_directory(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary) / 'captures'
            synced_directories = []
            original = os.fsync
            def record(fd):
                if stat.S_ISDIR(os.fstat(fd).st_mode):
                    synced_directories.append(True)
                original(fd)
            with patch.object(captures.os, 'fsync', record):
                digest = captures.publish_json(folder, b'{}')
            self.assertEqual((folder / (digest + '.json')).read_bytes(), b'{}')
            self.assertEqual(synced_directories, [True])

    def test_future_year_range_preserves_in_scope_years(self):
        profiles = identity.parse_platforms(b'class CAR(Platforms):\n A = Config([HondaCarDocs("Honda HR-V 2023-27")])\n')
        self.assertEqual(profiles['A']['explicit_car_docs'][0]['source_year_claims'], [2023, 2024, 2025, 2026])

    def test_boolean_switch_is_held_without_a_reviewed_bit_decoder(self):
        source = XML.replace(b'id="Coolant Temperature"', b'id="A/C Switch" type="bool"')
        rows = list(ssm.compile_records(source, {}))
        switch = next(row['definition'] for row in rows if row['definition']['parameter']['id'] == 'A/C Switch')
        self.assertIn('Switch bit extraction', switch['decoder_issue'])
        self.assertFalse(ssm.supported(switch, bytes([255]) * 96))

    def test_fuel_level_alias_keeps_the_same_source_review_block(self):
        with tempfile.TemporaryDirectory() as temporary:
            with generated_evidence(Path(temporary)):
                for recipe in ('ford-60:flv', 'ford-can:flv'):
                    self.assertEqual(decode_xgauge(recipe, '6216C18000')['status'], 'blocked_source_review')

    def test_dbc_archive_cannot_escape_catalog(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / 'catalog'
            folder = root / 'references/commaai--opendbc'
            folder.mkdir(parents=True)
            archive = folder / 'source.tar.gz'
            name = 'snapshot/opendbc/dbc/../../../../../honda_target.dbc'
            with tarfile.open(archive, 'w:gz') as stream:
                member = tarfile.TarInfo(name)
                member.size = 4
                stream.addfile(member, io.BytesIO(b'evil'))
            catalog.save(folder / 'metadata.json', {'repository': 'commaai/opendbc', 'commit': '0' * 40,
                         'hashes': {'source.tar.gz': hashlib.sha256(archive.read_bytes()).hexdigest()}})
            with self.assertRaisesRegex(ValueError, 'Unsafe DBC archive path'):
                references.index(root)
            self.assertFalse((Path(temporary) / 'honda_target.dbc').exists())
