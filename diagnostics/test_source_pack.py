"""Real clean-stage compilation, retention and public boundary checks."""
from contextlib import closing, redirect_stdout
import io
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, emission_faults, references, source_pack, standard_core


class SourcePackTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.store = self.root / 'packs'

    def active(self):
        return Path(source_pack.status(self.store)['root'])

    def test_offline_prepare_is_useful_and_byte_reproducible_without_hidden_catalog(self):
        first = source_pack.prepare(self.store)
        root = self.active()
        self.assertEqual(first['status'], 'prepared')
        rows, _ = standard_core.audit(root)
        self.assertEqual(len(rows), 24)
        for name in source_pack.INDEXES:
            with closing(sqlite3.connect(root / name)) as db:
                self.assertEqual(db.execute('PRAGMA integrity_check').fetchone(), ('ok',))
        self.assertTrue(catalog.search(root, 'engine', dataset='SAEJ1979'))
        app_rows = references.search(root, 'reader-map:', kind='reader_app_capability_map')
        self.assertEqual(len(app_rows), 5)
        for row in app_rows:
            self.assertFalse(row['vehicle_verified'])
            self.assertFalse(row['auto_execute'])
            self.assertIsNone(row['installed_binding'])
        self.assertIn('diagnostics/reader-capabilities.json', first['changes']['recipe']['after'])
        states = first['optional_packs']
        self.assertEqual(states['readiness']['state'], 'verified_prerequisites')
        self.assertEqual(states['standard-identity']['state'], 'verified_prerequisites')
        self.assertEqual(states['emission-fault']['state'], 'unavailable')
        self.assertIn('protocol-references/j1979-2002/j1979-2002.pdf', states['emission-fault']['missing'])
        with self.assertRaisesRegex(ValueError, 'Missing or invalid bounded emission-fault evidence'):
            emission_faults.audit(root)
        other = self.root / 'independent'
        second = source_pack.prepare(other)
        self.assertEqual(first['version'], second['version'])
        independent = Path(source_pack.status(other)['root'])
        self.assertEqual((root / source_pack.MANIFEST).read_bytes(), (independent / source_pack.MANIFEST).read_bytes())
        self.assertTrue(source_pack.prepare(self.store)['reused'])

    def test_independent_process_hash_seeds_have_identical_output(self):
        roots = []
        for seed in ('1', '2'):
            store = self.root / ('seed-' + seed)
            result = subprocess.run(
                [sys.executable, '-S', '-m', 'diagnostics.source_pack', 'prepare', '--store', str(store)],
                cwd=catalog.PACKAGE.parent, env={**os.environ, 'PYTHONHASHSEED': seed},
                capture_output=True, timeout=60, check=True)
            self.assertEqual(json.loads(result.stdout)['status'], 'prepared')
            roots.append(Path(source_pack.status(store)['root']))
        self.assertEqual((roots[0] / source_pack.MANIFEST).read_bytes(),
                         (roots[1] / source_pack.MANIFEST).read_bytes())

    def test_incremental_reuse_policy_change_retains_both_valid_versions(self):
        original = source_pack.prepare(self.store)
        old = self.active()
        old_bytes = (old / source_pack.MANIFEST).read_bytes()
        lock = json.loads(source_pack.LOCK.read_bytes())
        lock['sources'][0]['reuse'] += ' Reviewed distribution clarification.'
        lock['sources'][0]['revision'] += '-test-policy-revision'
        inputs = self.root / 'refreshed-inputs'
        shutil.copytree(source_pack.INPUTS, inputs)
        member = 'references/brendan-w--python-OBD/README.md'
        (inputs / member).write_bytes((inputs / member).read_bytes() + b'\nGenerated refresh test.\n')
        lock['files'][member] = source_pack.pins((inputs / member).read_bytes())
        metadata_member = 'references/brendan-w--python-OBD/metadata.json'
        metadata = json.loads((inputs / metadata_member).read_bytes())
        metadata['hashes']['README.md'] = lock['files'][member]['sha256']
        (inputs / metadata_member).write_bytes(source_pack.encoded(metadata))
        lock['files'][metadata_member] = source_pack.pins((inputs / metadata_member).read_bytes())
        path = self.root / 'updated-lock.json'
        path.write_bytes(source_pack.encoded(lock))
        with patch.object(source_pack, 'LOCK', path), patch.object(source_pack, 'INPUTS', inputs):
            refreshed = source_pack.prepare(self.store)
        self.assertNotEqual(refreshed['version'], original['version'])
        self.assertEqual(refreshed['previous_version'], original['version'])
        self.assertIn('sources', refreshed['changes'])
        self.assertIn('files', refreshed['changes'])
        self.assertEqual(refreshed['changes']['sources']['before'][0]['reuse'], original['changes']['sources']['after'][0]['reuse'])
        self.assertEqual(len(source_pack.status(self.store)['versions']), 2)
        self.assertEqual((old / source_pack.MANIFEST).read_bytes(), old_bytes)
        self.assertEqual(source_pack.verify(old)['status'], 'verified')

    def test_incomplete_refresh_preserves_active_and_old_version_and_reports_unavailable(self):
        source_pack.prepare(self.store)
        old = self.active()
        lock = json.loads(source_pack.LOCK.read_bytes())
        lock['id'] += '-new'
        path = self.root / 'next-lock.json'
        path.write_bytes(source_pack.encoded(lock))

        def interrupted(stage):
            (stage / 'catalog.sqlite3').write_bytes(b'incomplete')
            raise RuntimeError('simulated interrupted index construction')

        with patch.object(source_pack, 'LOCK', path), patch.object(source_pack.vehicle_pack, 'compile_catalog', interrupted):
            with self.assertRaisesRegex(RuntimeError, 'interrupted'):
                source_pack.prepare(self.store)
        self.assertEqual(self.active(), old)
        self.assertEqual(source_pack.verify(old)['status'], 'verified')
        self.assertEqual(list(self.store.glob('.prepare-*')), [])
        receipt = json.loads((self.store / 'last-attempt.json').read_bytes())
        self.assertEqual(receipt['status'], 'unavailable')
        self.assertEqual(receipt['active_version'], old.name)
        self.assertEqual(len(source_pack.status(self.store)['versions']), 1)

    def test_real_sqlite_full_refresh_reports_unavailable_without_losing_active(self):
        source_pack.prepare(self.store)
        old = self.active()

        def disk_full(stage):
            with catalog.database_build(stage / 'catalog.sqlite3') as db:
                db.execute('PRAGMA max_page_count=1')
                db.execute('CREATE TABLE exceeds_one_page (value TEXT)')

        with patch.object(source_pack, 'recipe', return_value={'new_sqlite_build': True}), \
                patch.object(source_pack.vehicle_pack, 'compile_catalog', disk_full):
            with self.assertRaisesRegex(sqlite3.OperationalError, 'full'):
                source_pack.prepare(self.store)
        self.assertEqual(self.active(), old)
        self.assertEqual(source_pack.verify(old)['status'], 'verified')
        self.assertEqual(list(self.store.glob('.prepare-*')), [])
        attempt = json.loads((self.store / 'last-attempt.json').read_bytes())
        self.assertEqual(attempt['status'], 'unavailable')
        self.assertIn('full', attempt['error'])
        self.assertEqual(source_pack.status(self.store)['last_attempt']['status'], 'unavailable')
        output = io.StringIO()
        empty = self.root / 'first-failed-preparation'
        with patch.object(sys, 'argv', ['source_pack', 'prepare', '--store', str(empty)]), \
                patch.object(source_pack.vehicle_pack, 'compile_catalog', disk_full), \
                redirect_stdout(output):
            with self.assertRaises(SystemExit) as error:
                source_pack.main()
        self.assertEqual(error.exception.code, 1)
        failure = json.loads(output.getvalue())
        self.assertEqual(failure['status'], 'unavailable')
        self.assertIn('full', failure['error'])
        first = source_pack.status(empty)
        self.assertEqual(first['status'], 'unavailable')
        self.assertEqual(first['last_attempt']['status'], 'unavailable')
        self.assertFalse(first['last_attempt']['active_preserved'])
        self.assertFalse((empty / 'active').exists())
        self.assertEqual(list(empty.glob('.prepare-*')), [])

    def test_pinned_input_corruption_never_activates_new_version(self):
        source_pack.prepare(self.store)
        old = self.active()
        inputs = self.root / 'input'
        shutil.copytree(source_pack.INPUTS, inputs)
        (inputs / 'sources/SAEJ1979/default.json').write_bytes(b'invalid input')
        with patch.object(source_pack, 'INPUTS', inputs), patch.object(source_pack, 'recipe', return_value={'changed': True}):
            with self.assertRaisesRegex(ValueError, 'integrity failure'):
                source_pack.prepare(self.store)
        self.assertEqual(self.active(), old)
        self.assertEqual(json.loads((self.store / 'last-attempt.json').read_bytes())['status'], 'unavailable')

    def test_positive_input_boundary_does_not_copy_owner_capture_credentials_or_OEM_database(self):
        inputs = self.root / 'inputs'
        shutil.copytree(source_pack.INPUTS, inputs)
        for name in ('.env', 'owner/capture.json', 'references/honda/hondascan.db',
                     'sources/SAEJ1979/private-source.json'):
            target = inputs / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text('private owner secret')
        with patch.object(source_pack, 'INPUTS', inputs):
            source_pack.prepare(self.store)
        root = self.active()
        self.assertFalse(any(b'private owner secret' in p.read_bytes() for p in root.rglob('*') if p.is_file()))
        self.assertFalse((root / '.env').exists())

    def test_verify_rejects_tampering_extra_members_and_symlinks(self):
        source_pack.prepare(self.store)
        root = self.active()
        extra = root / 'owner.json'
        extra.write_text('private')
        with self.assertRaisesRegex(ValueError, 'unlisted'):
            source_pack.verify(root)
        extra.unlink()
        member = root / 'catalog.sqlite3'
        saved = member.read_bytes()
        member.write_bytes(b'corrupt')
        with self.assertRaisesRegex(ValueError, 'integrity failure'):
            source_pack.verify(root)
        member.unlink()
        target = self.root / 'saved-index'
        target.write_bytes(saved)
        member.symlink_to(target)
        with self.assertRaisesRegex(ValueError, 'symlinks'):
            source_pack.verify(root)

    def test_empty_store_has_explicit_unavailable_state(self):
        self.assertEqual(source_pack.status(self.store)['status'], 'unavailable')


if __name__ == '__main__':
    unittest.main()
