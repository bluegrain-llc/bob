import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, vehicle_pack


class VehiclePackTests(unittest.TestCase):
    def test_allowlist_export_excludes_owner_files_and_verifies_compiled_output(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source, output = root / 'source', root / 'output'
            data = b'generated public source evidence'
            catalog.save(source / 'sources/example/LICENSE', data)
            catalog.save(source / 'owner/capture.json', b'private owner data')
            catalog.save(source / '.env', b'private credentials')
            lock = {'schema_version': 1, 'id': 'generated', 'vehicles': {'Mitsubishi-Montero': [2000]},
                    'files': {'sources/example/LICENSE': {'bytes': len(data), 'sha256': hashlib.sha256(data).hexdigest()}}}
            lock_path = root / 'lock.json'
            catalog.save(lock_path, lock)

            def compile_fixture(target):
                card = {'configuration_count': 1, 'source_replayed_OEM_data': {'enhanced_source_year_candidate_count': 0}}
                with sqlite3.connect(target / 'coverage-cards.sqlite3') as db:
                    db.execute('CREATE TABLE cards(dataset, year, card)')
                    db.execute('INSERT INTO cards VALUES(?,?,?)', ('Mitsubishi-Montero', 2000, json.dumps(card)))
                catalog.save(target / 'coverage.json', {'definition_records': 0})
                # Compiled knowledge adds immutable files beyond the source
                # allowlist's independent two-thousand-file bound.
                for i in range(2001):
                    catalog.save(target / 'knowledge/objects' / f'{i:064x}.json', b'{}')

            with patch.object(vehicle_pack, 'LOCK_PATH', lock_path), patch.object(vehicle_pack, 'compile_catalog', compile_fixture):
                result = vehicle_pack.build(source, output)
                self.assertEqual(result['vehicles']['Mitsubishi-Montero']['configuration_rows'], 1)
                self.assertFalse((output / 'owner').exists())
                self.assertFalse((output / '.env').exists())
                verification = vehicle_pack.verify(output)
                self.assertEqual(verification['status'], 'verified')
                self.assertGreater(verification['files'], 2000)
                self.assertEqual(len(list((output / 'knowledge/objects').glob('*.json'))), 2001)
                before = (output / vehicle_pack.MANIFEST).read_bytes()
                with self.assertRaisesRegex(ValueError, 'already exists'):
                    vehicle_pack.build(source, output)
                self.assertEqual((output / vehicle_pack.MANIFEST).read_bytes(), before)
                (output / 'knowledge/objects' / f'{2000:064x}.json').write_text('{"modified":true}')
                with self.assertRaisesRegex(ValueError, 'integrity failure'):
                    vehicle_pack.verify(output)

    def test_bad_pins_links_and_paths_never_publish_a_pack(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            catalog.save(root / 'input/LICENSE', b'expected')
            expected = {'bytes': 8, 'sha256': hashlib.sha256(b'expected').hexdigest()}
            for name in ('../input/LICENSE', '/input/LICENSE'):
                with self.assertRaisesRegex(ValueError, 'Invalid pack member path'):
                    vehicle_pack.checked_bytes(root / 'input', name, expected)
            (root / 'input/link').symlink_to(root / 'input/LICENSE')
            with self.assertRaisesRegex(ValueError, 'symlinks'):
                vehicle_pack.checked_bytes(root / 'input', 'link', expected)
            lock_path = root / 'lock.json'
            catalog.save(lock_path, {'schema_version': 1, 'id': 'generated', 'vehicles': {}, 'files': {'LICENSE': expected}})
            (root / 'input/LICENSE').write_bytes(b'modified')
            with patch.object(vehicle_pack, 'LOCK_PATH', lock_path):
                with self.assertRaisesRegex(ValueError, 'integrity failure'):
                    vehicle_pack.build(root / 'input', root / 'output')
            self.assertFalse((root / 'output').exists())
            self.assertEqual(list(root.glob('.vehicle-pack-*')), [])


if __name__ == '__main__':
    unittest.main()
