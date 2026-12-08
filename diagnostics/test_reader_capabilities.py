"""Offline capability references must not become fitment or vendor importers."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

from diagnostics import catalog, mcp, reader_capabilities, references


class ReaderCapabilityTests(unittest.TestCase):
    def test_offline_reference_and_mcp_lookup_preserve_identity_and_limits(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            references.index(root)
            rows = mcp.call('diagnostic_reference_search', {
                'query': 'reader-map:car-scanner-ios',
                'kind': 'reader_app_capability_map', 'limit': 10,
            }, root)
            self.assertEqual(len(rows), 1)
            row = rows[0]
            self.assertEqual(row['definition']['identity']['app_store_id'], 1259933623)
            self.assertEqual(row['definition']['identity']['version'], '2.2.61')
            self.assertEqual(row['definition']['garageaid_import'], 'unavailable_no_csv_or_brc_parser')
            self.assertEqual({gap['id'] for gap in row['definition']['gaps']},
                             {'CS-CSV', 'CS-BRC', 'ENHANCED-ROUTES'})
            self.assertTrue(all(gap['needed_evidence'] and gap['next_action']
                                for gap in row['definition']['gaps']))
            self.assertFalse(row['vehicle_verified'])
            self.assertFalse(row['auto_execute'])
            self.assertIsNone(row['installed_binding'])
            self.assertEqual(row['provenance']['reviewed_at'], '2026-12-08')
            self.assertEqual(row['provenance']['review_sha256'], hashlib.sha256(
                (catalog.PACKAGE / 'reader-capabilities.json').read_bytes()).hexdigest())
            self.assertEqual({e['id'] for e in row['provenance']['evidence']},
                             {'carscanner-store', 'carscanner-lookup', 'carscanner-recording'})
            self.assertFalse((root / 'catalog.sqlite3').exists())
            self.assertFalse((root / 'reader-app-references').exists())

    def test_all_records_have_bound_evidence_and_actionable_unavailable_states(self):
        document = json.loads((catalog.PACKAGE / 'reader-capabilities.json').read_bytes())
        rows = list(reader_capabilities.records())
        self.assertEqual(len(rows), 5)
        self.assertEqual(len({r['key'] for r in rows}), 5)
        evidence = {e['id']: e for e in document['evidence']}
        for row in rows:
            for item in row['provenance']['evidence']:
                self.assertEqual(item, evidence[item['id']])
                self.assertRegex(item['sha256'], r'^[a-f0-9]{64}$')
                self.assertFalse(item['redistributed'])
            self.assertFalse(row['auto_execute'])
            self.assertFalse(row['vehicle_verified'])
            self.assertIsNone(row['installed_binding'])
            for gap in row['definition']['gaps']:
                self.assertIn(gap, document['gaps'])
        diagzone = rows[0]['definition']
        self.assertNotEqual(diagzone['identity']['inspected_version'],
                            diagzone['identity']['offered_latest_label'])
        self.assertTrue(diagzone['identity']['offered_artifact_matches_inspected_apk'])
        self.assertEqual(diagzone['identity']['offered_manifest_version'], '2.00.033')
        self.assertFalse(diagzone['identity']['cryptographic_apk_signature_verified'])
        ios = rows[1]['definition']
        self.assertIsNone(ios['identity']['verified_app_store_id'])
        self.assertEqual(ios['identity']['storefront'], 'US')


if __name__ == '__main__':
    unittest.main()
