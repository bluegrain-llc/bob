"""Generated regression inputs for scan 11; no physical adapter assertions."""
import base64
from contextlib import closing
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

from diagnostics import captures, catalog, coverage_cards, mcp, plans, references, standard_identity
from diagnostics.test_captures import document
from diagnostics.test_coverage_cards import card_fixture, standard_fixture
from diagnostics.test_standard_identity import VECTORS, source_fixture


class Scan11RegressionTests(unittest.TestCase):
    def test_mcp_echoes_surrogate_id_without_losing_the_next_request(self):
        messages = [{"jsonrpc": "2.0", "id": "\ud800", "method": "ping"},
                    {"jsonrpc": "2.0", "id": 2, "method": "ping"}]
        result = subprocess.run([sys.executable, '-m', 'diagnostics.mcp'],
                                input=''.join(json.dumps(m) + '\n' for m in messages),
                                capture_output=True, text=True, timeout=10, check=True,
                                env={**os.environ, 'PYTHONIOENCODING': 'utf-8:strict'})
        self.assertEqual([r['id'] for r in map(json.loads, result.stdout.splitlines())], ['\ud800', 2])

    def test_scripted_vehicle_and_setup_evidence_round_trip(self):
        evidence = {'package_sha256': 'a' * 64, 'source_sha256': 'b' * 64, 'host_sha256': 'c' * 64,
                    'bridge_major': 1, 'rhino': '1.9.2', 'normalized': False,
                    'write_may_have_been_accepted': True, 'write_completed': True,
                    'wire_reply_base64': base64.b64encode(b'OK\r>').decode(),
                    'wire_command_base64': base64.b64encode(b'ATZ\r').decode()}
        doc = document()
        doc['events'][0]['adapter_evidence'] = dict(evidence)
        from diagnostics.standard_core import REVIEW
        doc['acquisition'] = {'protocol': 6, 'ecu': '7E8', 'interrupted': True,
                              'results': [{'request': r['id'], 'status': 'not_attempted', 'event_index': None}
                                          for r in REVIEW['metrics']],
                              'setup_events': [{'observed_at': '2026-12-07T12:00:00Z', 'command': 'ATZ',
                                                'text': 'OK\r', 'complete': True, 'adapter_evidence': dict(evidence)}]}
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            setup = doc['acquisition']['setup_events'][0]
            for count in (1, 11, 32):
                with self.subTest(setup_count=count):
                    doc['acquisition']['setup_events'] = [dict(setup) for _ in range(count)]
                    capture_id = captures.publish_json(root / 'captures', json.dumps(doc).encode())
                    summary, events = captures.load(root, capture_id, doc['owner'])
                    self.assertEqual(summary['acquisition_claim']['setup_event_count'], count)
                    self.assertEqual(events[0]['observation']['adapter_evidence'], evidence)
                    self.assertEqual(json.loads((root / 'captures' / (capture_id + '.json')).read_bytes()), doc)
            doc['acquisition']['setup_events'].append(dict(setup))
            with self.assertRaises(ValueError):
                captures.compile_payload(json.dumps(doc).encode())
            doc['acquisition']['setup_events'].pop()
        for field, value in [('wire_reply_base64', 'not-base64'), ('normalized', 1), ('bridge_major', True),
                             ('source_sha256', 'z' * 64), ('wire_reply_base64', base64.b64encode(b'x' * 65537).decode())]:
            with self.subTest(field=field, value=str(value)[:50]):
                doc['events'][0]['adapter_evidence'] = dict(evidence, **{field: value})
                with self.assertRaises(ValueError):
                    captures.compile_payload(json.dumps(doc).encode())
        doc['events'][0]['adapter_evidence'] = dict(evidence)
        del doc['acquisition']['setup_events'][0]['adapter_evidence']
        with self.assertRaises(ValueError):
            captures.compile_payload(json.dumps(doc).encode())

    def test_failed_catalog_save_removes_its_temporary_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            destination = root / 'snapshot.json'
            destination.write_bytes(b'old')
            with patch.object(catalog.os, 'replace', side_effect=OSError('publication failed')):
                with self.assertRaises(OSError):
                    catalog.save(destination, b'new')
            self.assertEqual(list(root.iterdir()), [destination])
            self.assertEqual(destination.read_bytes(), b'old')
            original = tempfile.NamedTemporaryFile
            def failing_file(*args, **kwargs):
                stream = original(*args, **kwargs)
                stream.write = lambda data: (_ for _ in ()).throw(OSError('write failed'))
                return stream
            with patch.object(catalog.tempfile, 'NamedTemporaryFile', side_effect=failing_file):
                with self.assertRaises(OSError):
                    catalog.save(destination, b'new')
            self.assertEqual(list(root.iterdir()), [destination])

    def test_malformed_dataset_is_a_fetch_failure_not_a_worker_exception(self):
        commit = type('Remote', (), {'stdout': '0' * 40 + '\trefs/heads/main\n'})()
        with tempfile.TemporaryDirectory() as temporary:
            inputs = [json.dumps(source).encode() for source in
                      [[], {'commands': [None]}, {'commands': [{'signals': None}]},
                       {'commands': [{'signals': [{'id': 'x', 'fmt': []}]}]},
                       {'commands': [{'signals': [{'id': ['x'], 'fmt': {}}]}]},
                       {'commands': [{'signals': [{'id': 'x', 'name': [], 'fmt': {'len': 8}}]}]},
                       {'commands': [{'signals': [{'id': 'x', 'name': {}, 'fmt': {'len': 8}}]}]},
                       {'commands': [{'signals': [{'id': 'x', 'name': '\ud800', 'fmt': {'len': 8}}]}]},
                       {'commands': [{'signals': [{'id': '\ud800', 'fmt': {'len': 8}}]}]},
                       *[{'commands': [{'signals': [{'id': 'x', field: '\ud800', 'fmt': {'len': 8}}]}]}
                         for field in ('path', 'description', 'suggestedMetric')],
                       {'commands': [{'signals': [{'id': 'x', 'fmt': {'len': 8}}]}], 'ecu': [None]},
                       {'commands': [], 'ecu': None},
                       {'commands': [{'signals': [None]}]},
                       {'commands': [], 'synthetics': None}]]
            inputs.append(b'{"commands":[{"signals":' + b'[' * 2000 + b'0' + b']' * 2000 + b'}]}')
            for index, content in enumerate(inputs):
                with self.subTest(input_index=index), patch.object(catalog.subprocess, 'run', return_value=commit), \
                     patch.object(catalog, 'download', side_effect=[content, b'Generated Attribution-ShareAlike 4.0 license']) as fetch:
                    result = catalog.fetch_one(Path(temporary), 'Generated-Model')
                    self.assertEqual(result['status'], 'fetch_failed')
                    self.assertEqual(fetch.call_count, 1)
            self.assertEqual(list(Path(temporary).iterdir()), [Path(temporary) / '.catalog-sources.lock'])

    def test_hash_valid_malformed_cached_source_is_refetched(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            folder = root / 'sources/Generated-Model'
            malformed = json.dumps({'commands': [{'signals': [{'id': 'x', 'fmt': []}]}]}).encode()
            license_data = b'Generated Attribution-ShareAlike 4.0 license fixture'
            catalog.save(folder / 'default.json', malformed)
            catalog.save(folder / 'LICENSE', license_data)
            catalog.save(folder / 'provenance.json', {'id': 'obdb:Generated-Model', 'status': 'snapshot_imported',
                         'hashes': {'default.json': hashlib.sha256(malformed).hexdigest(),
                                    'LICENSE': hashlib.sha256(license_data).hexdigest()}})
            valid = json.dumps({'commands': [{'signals': [{'id': 'x', 'fmt': {'len': 8}}]}]}).encode()
            commit = type('Remote', (), {'stdout': '0' * 40 + '\trefs/heads/main\n'})()
            with patch.object(catalog.subprocess, 'run', return_value=commit), \
                 patch.object(catalog, 'download', side_effect=[valid, license_data]) as fetch:
                result = catalog.fetch_one(root, 'Generated-Model')
            self.assertEqual(result['status'], 'snapshot_imported')
            self.assertEqual(fetch.call_count, 2)
            self.assertEqual((folder / 'default.json').read_bytes(), valid)
            self.assertEqual(catalog.build(root)['definition_records'], 1)

    def test_failed_malformed_cache_replacement_preserves_other_sources_and_reports_failure(self):
        commit = type('Remote', (), {'stdout': '0' * 40 + '\trefs/heads/main\n'})()
        valid = json.dumps({'commands': [{'signals': [{'id': 'x', 'name': 'Generated', 'fmt': {'len': 8}}]}]}).encode()
        license_data = b'Generated Attribution-ShareAlike 4.0 license fixture'
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name in ('Generated-Good', 'Generated-Bad'):
                with patch.object(catalog.subprocess, 'run', return_value=commit), \
                     patch.object(catalog, 'download', side_effect=[valid, license_data]):
                    self.assertEqual(catalog.fetch_one(root, name)['status'], 'snapshot_imported')
            malformed = json.dumps({'commands': [{'signals': [{'id': 'x', 'fmt': []}]}]}).encode()
            folder = root / 'sources/Generated-Bad'
            catalog.save(folder / 'default.json', malformed)
            metadata = json.loads((folder / 'provenance.json').read_bytes())
            metadata['hashes']['default.json'] = hashlib.sha256(malformed).hexdigest()
            catalog.save(folder / 'provenance.json', metadata)
            output = io.StringIO()
            with patch.object(sys, 'argv', ['catalog', '--root', str(root), 'fetch', 'Generated-Bad']), \
                 patch.object(catalog.subprocess, 'run', return_value=commit), \
                 patch.object(catalog, 'download', side_effect=OSError('replacement unavailable')), \
                 patch.object(sys, 'stdout', output):
                catalog.main()
            result = json.loads(output.getvalue())
            self.assertEqual([(failure['dataset'], failure['status']) for failure in result['failures']],
                             [('Generated-Bad', 'fetch_failed')])
            self.assertIn('replacement unavailable', result['failures'][0]['error'])
            coverage = result['coverage']
            self.assertEqual(coverage['snapshots'], 1)
            self.assertEqual(coverage['definition_records'], 1)
            self.assertEqual([source['dataset'] for source in coverage['rejected_sources']], ['Generated-Bad'])
            self.assertIn('format objects', coverage['rejected_sources'][0]['error'])
            self.assertEqual((folder / 'default.json').read_bytes(), malformed)
            self.assertEqual([item['dataset'] for item in catalog.search(root, 'Generated')], ['Generated-Good'])

    def test_late_source_replacement_failures_preserve_the_complete_old_triplet(self):
        commit = type('Remote', (), {'stdout': '0' * 40 + '\trefs/heads/main\n'})()
        valid = json.dumps({'commands': [{'signals': [{'id': 'x', 'name': 'Generated', 'fmt': {'len': 8}}]}]}).encode()
        license_data = b'Generated Attribution-ShareAlike 4.0 license fixture'
        for failure in ('default.json', 'LICENSE', 'provenance.json', 'metadata', 'activation', 'rollback'):
            with self.subTest(failure=failure), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                for name in ('Generated-Good', 'Generated-Bad'):
                    with patch.object(catalog.subprocess, 'run', return_value=commit), \
                         patch.object(catalog, 'download', side_effect=[valid, license_data]):
                        self.assertEqual(catalog.fetch_one(root, name)['status'], 'snapshot_imported')
                folder = root / 'sources/Generated-Bad'
                backup = root / '.source-previous-Generated-Bad'
                malformed = json.dumps({'commands': [{'signals': [{'id': 'x', 'fmt': []}]}]}).encode()
                catalog.save(folder / 'default.json', malformed)
                metadata = json.loads((folder / 'provenance.json').read_bytes())
                metadata['hashes']['default.json'] = hashlib.sha256(malformed).hexdigest()
                catalog.save(folder / 'provenance.json', metadata)
                before = {path.name: path.read_bytes() for path in folder.iterdir()}
                replacement = json.dumps({'commands': [], 'notice': '\ud800'}).encode() if failure == 'metadata' else valid
                save, replace = catalog.save, catalog.os.replace
                def fail_save(path, value):
                    if Path(path).parent.name == 'snapshot' and Path(path).name == failure:
                        raise OSError('staged write failed')
                    return save(path, value)
                def fail_replace(src, dst):
                    if Path(dst) == folder and (Path(src).name == 'snapshot' and failure in ('activation', 'rollback')
                                                or Path(src) == backup and failure == 'rollback'):
                        raise OSError('activation or rollback failed')
                    return replace(src, dst)
                with patch.object(catalog.subprocess, 'run', return_value=commit), \
                     patch.object(catalog, 'download', side_effect=[replacement, license_data]), \
                     patch.object(catalog, 'save', side_effect=fail_save), \
                     patch.object(catalog.os, 'replace', side_effect=fail_replace):
                    result = catalog.fetch_one(root, 'Generated-Bad')
                self.assertEqual(result['status'], 'fetch_failed')
                if failure == 'rollback':
                    self.assertFalse(folder.exists())
                    self.assertEqual({path.name: path.read_bytes() for path in backup.iterdir()}, before)
                coverage = catalog.build(root)
                self.assertEqual({path.name: path.read_bytes() for path in folder.iterdir()}, before)
                self.assertEqual(coverage['definition_records'], 1)
                self.assertEqual([source['dataset'] for source in coverage['rejected_sources']], ['Generated-Bad'])
                self.assertEqual([item['dataset'] for item in catalog.search(root, 'Generated')], ['Generated-Good'])
                self.assertEqual(list(root.glob('.source-refresh-*')), [])
                self.assertFalse(backup.exists())

    def test_catalog_build_recovers_interrupted_source_switches(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            commit = type('Remote', (), {'stdout': '0' * 40 + '\trefs/heads/main\n'})()
            content = json.dumps({'commands': [{'signals': [{'id': 'x', 'fmt': {'len': 8}}]}]}).encode()
            with patch.object(catalog.subprocess, 'run', return_value=commit), \
                 patch.object(catalog, 'download', side_effect=[content, b'Generated Attribution-ShareAlike 4.0 license']):
                self.assertEqual(catalog.fetch_one(root, 'Generated-Model')['status'], 'snapshot_imported')
            folder = root / 'sources/Generated-Model'
            before = {path.name: path.read_bytes() for path in folder.iterdir()}
            backup = root / '.source-previous-Generated-Model'
            os.replace(folder, backup)
            self.assertEqual(catalog.build(root)['definition_records'], 1)
            self.assertEqual({path.name: path.read_bytes() for path in folder.iterdir()}, before)
            shutil.copytree(folder, backup)
            (backup / 'obsolete').write_bytes(b'old snapshot marker')
            self.assertEqual(catalog.build(root)['definition_records'], 1)
            self.assertEqual({path.name: path.read_bytes() for path in folder.iterdir()}, before)
            self.assertFalse(backup.exists())

    def test_reference_refresh_preserves_old_snapshot_on_download_or_publish_failure(self):
        source = {'id': 'generated', 'url': 'https://github.com/test/repo', 'inspected_commit': '1' * 40,
                  'evidence_files': ['one.txt', 'two.txt'], 'reuse': 'generated test inputs'}
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            registry = root / 'registry'
            registry.mkdir()
            catalog.save(registry / 'sources.json', {'sources': [source]})
            folder = root / 'references/test--repo'
            catalog.save(folder / 'one.txt', b'old one')
            catalog.save(folder / 'two.txt', b'old two')
            catalog.save(folder / 'metadata.json', {'repository': 'test/repo', 'commit': '0' * 40,
                         'hashes': {name: hashlib.sha256((folder / name).read_bytes()).hexdigest()
                                    for name in ('one.txt', 'two.txt')}})
            before = {p.name: p.read_bytes() for p in folder.iterdir()}
            with patch.object(references, 'PACKAGE', registry), \
                 patch.object(references, 'download', side_effect=[b'new one', OSError('download failed')]):
                with self.assertRaises(OSError):
                    references.fetch(root)
            self.assertEqual({p.name: p.read_bytes() for p in folder.iterdir()}, before)
            replace = os.replace
            def fail_activation(src, dst):
                if Path(src).name == 'snapshot':
                    raise OSError('activation failed')
                return replace(src, dst)
            with patch.object(references, 'PACKAGE', registry), patch.object(references, 'download', return_value=b'new'), \
                 patch.object(references.os, 'replace', side_effect=fail_activation):
                with self.assertRaises(OSError):
                    references.fetch(root)
            self.assertEqual({p.name: p.read_bytes() for p in folder.iterdir()}, before)
            self.assertEqual(list(root.glob('.reference-*')), [])
            # A process interrupted between directory renames is repaired before indexing.
            folder.rename(root / '.reference-previous-test--repo')
            references.index(root)
            self.assertEqual({p.name: p.read_bytes() for p in folder.iterdir()}, before)
            with patch.object(references, 'PACKAGE', registry), patch.object(references, 'download', return_value=b'new'):
                references.fetch(root)
            self.assertEqual((folder / 'one.txt').read_bytes(), b'new')
            self.assertEqual(json.loads((folder / 'metadata.json').read_text())['commit'], '1' * 40)

    def test_only_hashed_logger_and_poll_members_are_indexed(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            logger = root / 'references/PcmHammer--PcmHammer'
            listed = 'Apps/UI/WindowsForms/PcmLogger/Parameters.RAM.xml'
            extra = 'Apps/UI/WindowsForms/PcmLogger/Parameters.Stale.xml'
            payload = b'<Parameters><RamParameter id="generated" /></Parameters>'
            for name in (listed, extra):
                catalog.save(logger / name, payload)
            catalog.save(logger / 'metadata.json', {'repository': 'PcmHammer/PcmHammer', 'commit': '0' * 40,
                         'hashes': {listed: hashlib.sha256(payload).hexdigest()}})
            poll_root = root / 'references/openvehicles--Open-Vehicle-Monitoring-System-3'
            poll = 'vehicle/OVMS.V3/components/vehicle_generated/src/poll.cpp'
            catalog.save(poll_root / poll, b'{ 0x7E0, 0x7E8, VEHICLE_POLL_TYPE_OBDIIEXTENDED, 0x1234, },\n')
            catalog.save(poll_root / 'metadata.json', {'repository': 'openvehicles/Open-Vehicle-Monitoring-System-3',
                         'commit': '0' * 40, 'hashes': {}})
            references.index(root)
            with closing(sqlite3.connect(root / 'references.sqlite3')) as db:
                rows = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind IN ('gm_ram_logger_parameter', 'ovms_poll_reference')")]
            self.assertEqual([r['provenance']['path'] for r in rows], [listed])

    def test_spaced_retained_requests_match_their_earlier_counts(self):
        case = VECTORS[0]
        events = [dict(event, request=' '.join(event['request'][i:i+2] for i in range(0, len(event['request']), 2)))
                  for event in case['events']]
        result = standard_identity.interpret(events, case['event_index'])
        expected = standard_identity.interpret(case['events'], case['event_index'])
        self.assertEqual(result, expected)
        self.assertEqual(result['groups'][0]['count_evidence']['status'], 'observed_earlier_count')

    def test_unrelated_malformed_prior_request_does_not_block_retained_identity(self):
        case = VECTORS[0]
        expected = standard_identity.interpret(case['events'], case['event_index'])['groups'][0]['records']
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with source_fixture(root):
                for request in ('ATZ', '', '09', '09 ZZ'):
                    with self.subTest(request=request):
                        doc = document()
                        doc['events'] = [dict(case['events'][0], request=request)] + case['events']
                        payload = json.dumps(doc).encode()
                        capture_id = captures.publish_json(root / 'captures', payload)
                        result = mcp.call('diagnostic_capture_identity', {'capture_id': capture_id, 'event_index': 2},
                                          root, capture_owner=doc['owner'])
                        self.assertEqual(result['groups'][0]['records'], expected)
                        count = result['groups'][0]['count_evidence']
                        self.assertEqual(count['status'], 'observed_earlier_count')
                        self.assertEqual(count['event_indices'], [1])
                        self.assertEqual((root / 'captures' / (capture_id + '.json')).read_bytes(), payload)

    def test_spaced_retained_calibration_request_keeps_source_enrichment(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with source_fixture(root):
                doc = document()
                event = next(case for case in VECTORS if case['name'] == 'retained_Toyota_exact_CALID')['events'][0]
                results = []
                for request in ('0904', '09 04'):
                    doc['events'] = [dict(event, request=request)]
                    capture_id = captures.publish_json(root / 'captures', json.dumps(doc).encode())
                    result = mcp.call('diagnostic_capture_identity', {'capture_id': capture_id, 'event_index': 0},
                                      root, capture_owner=doc['owner'])
                    results.append(result)
                    self.assertEqual(result['raw_event']['request'], request)
                self.assertEqual(results[0]['groups'], results[1]['groups'])
                self.assertEqual(results[0]['source_candidates'], results[1]['source_candidates'])
                self.assertNotEqual(results[1]['source_candidates'].get('status'), 'calibration_reference_unavailable')
                review = json.loads(standard_identity.CAL_REVIEW.read_bytes())
                (root / 'manufacturer-references/toyota-calibrations' / review['document']['file']).unlink()
                result = mcp.call('diagnostic_capture_identity', {'capture_id': capture_id, 'event_index': 0},
                                  root, capture_owner=doc['owner'])
                self.assertEqual(result['groups'], results[1]['groups'])
                self.assertEqual(result['source_candidates']['status'], 'calibration_reference_unavailable')

    def concurrent_builds(self, build, root, database):
        gate = threading.Barrier(2)
        replace = os.replace
        paths = []
        def publish(src, dst):
            if Path(dst).name == database:
                paths.append(Path(src))
                gate.wait(timeout=15)
            return replace(src, dst)
        with patch.object(catalog.os, 'replace', side_effect=publish), ThreadPoolExecutor(max_workers=2) as pool:
            jobs = [pool.submit(build, root) for _ in range(2)]
            for job in jobs:
                job.result(timeout=30)
        self.assertEqual(len(set(paths)), 2)
        self.assertTrue(all(not p.exists() for p in paths))
        with closing(sqlite3.connect(root / database)) as db:
            self.assertEqual(db.execute('PRAGMA integrity_check').fetchone()[0], 'ok')

    def test_concurrent_plan_builders_publish_their_own_complete_database(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with closing(sqlite3.connect(root / 'catalog.sqlite3')) as db, db:
                db.execute('CREATE TABLE definitions(definition TEXT)')
            with closing(sqlite3.connect(root / 'fixture-evidence.sqlite3')) as db, db:
                db.execute('CREATE TABLE evidence(dataset TEXT,year INTEGER,command_id TEXT,status TEXT,evidence TEXT)')
            self.concurrent_builds(plans.build, root, 'read-plans.sqlite3')
            with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db:
                self.assertEqual(db.execute('SELECT count(*) FROM plans').fetchone()[0], 0)

    def test_concurrent_card_builders_publish_their_own_complete_database(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with standard_fixture(root):
                card_fixture(root)
                self.concurrent_builds(coverage_cards.build, root, 'coverage-cards.sqlite3')
                self.assertEqual(coverage_cards.query(root, 'Toyota-Camry', 2005)['dataset'], 'Toyota-Camry')


if __name__ == '__main__':
    unittest.main()
