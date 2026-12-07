from contextlib import contextmanager
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import captures, catalog, elm_parameters, mcp
from diagnostics.test_captures import document, encode, OWNER, OTHER


@contextmanager
def parameter_fixture(root):
    review = deepcopy(elm_parameters.REVIEW)
    payload = b'Generated parameter-reference fixture, not a vendor PDF'
    catalog.save(root / review['source']['path'], payload)
    review['source']['sha256'] = hashlib.sha256(payload).hexdigest()
    path = root / 'generated-parameter-review.json'
    catalog.save(path, review)
    with patch.object(elm_parameters, 'REVIEW', review), patch.object(elm_parameters, 'REVIEW_PATH', path):
        yield review


class ParameterReportTests(unittest.TestCase):
    def test_stored_flags_and_delayed_effect_do_not_become_live_timing_or_capability(self):
        r = elm_parameters.parse_snapshot('AT PPS\r1A:08 N  1B:0A F\r>', 'ELM327 v1.5')
        a, b = r['fast_init_reference_comparison']
        self.assertEqual(a['stored_candidate_ms'], 20)
        self.assertIsNone(b['stored_candidate_ms'])
        self.assertEqual(b['source_factory_reference_ms'], 25)
        self.assertFalse(r['active_timing_established'])
        self.assertFalse(r['command_support_established'])
        self.assertFalse(r['physical_adapter_verified'])
        self.assertFalse(r['source_evidence_verified_here'])
        self.assertIn('after defaults', a['change_effect'])

    def test_every_byte_preserves_numeric_reference_and_off_values_are_not_selected(self):
        for value in range(256):
            r = elm_parameters.parse_snapshot(f'1A:{value:02X} N 1B:{value:02X} F')
            self.assertEqual(r['fast_init_reference_comparison'][0]['stored_candidate_ms'], value * 2.5)
            self.assertIsNone(r['fast_init_reference_comparison'][1]['stored_candidate_ms'])
        # The manufacturer example lists FF even in unsupported slots.
        r = elm_parameters.parse_snapshot(' '.join(f'{i:02X}:FF F' for i in range(48)))
        self.assertTrue(r['complete_00_through_2F_report'])
        self.assertFalse(r['command_support_established'])
        self.assertIsNone(r['fast_init_reference_comparison'][0]['stored_candidate_ms'])

    def test_missing_partial_unsupported_and_malformed_reports_remain_distinct(self):
        r = elm_parameters.parse_snapshot('00:FF F')
        self.assertFalse(r['complete_00_through_2F_report'])
        self.assertEqual(r['fast_init_reference_comparison'][0]['report_status'], 'missing')
        self.assertEqual(elm_parameters.parse_snapshot('AT PPS\r?\r>')['status'], 'PPS_query_reported_unsupported')
        for text in ('', 'OK', '1A:08 N 1A:08 N', '1A:08 X', '1A:08 N1B:08 N',
                     '30:FF F', '1A:8 N', '1A:08 N garbage', '?\n1A:08 N',
                     'AT PP 1A ON\nOK', '1A:08 N > 1B:08 N', '1A:08 N >>',
                     '1A:08 N\x00', 'é', 'x' * 4097):
            with self.subTest(text=text[:30]), self.assertRaises(ValueError):
                elm_parameters.parse_snapshot(text)

    def test_source_checked_MCP_has_no_adapter_connection_and_rejects_changed_reference(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with parameter_fixture(root) as review:
                r = mcp.call('diagnostic_elm_parameters', {'text': '1A:FF F 1B:0A N'}, root)
                self.assertTrue(r['source_evidence_verified_here'])
                self.assertFalse(r['live_vehicle_connection'])
                self.assertEqual(len(list(elm_parameters.records(root))), 3)
                (root / review['source']['path']).write_bytes(b'changed')
                with self.assertRaisesRegex(ValueError, 'integrity'):
                    mcp.call('diagnostic_elm_parameters', {'text': '1A:08 N'}, root)
                with self.assertRaises(ValueError):
                    mcp.call('diagnostic_elm_parameters', {'text': '1A:08 N', 'execute': True}, root)

    def test_owner_capture_keeps_raw_snapshot_and_invalid_report_preserves_vehicle_replies(self):
        for text, expected in [('1A:08 N 1B:0A F', 'reported_parameter_snapshot'),
                               ('unrecognized report', 'malformed_adapter_parameter_report')]:
            with self.subTest(text=text), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                doc = document()
                doc['adapter_parameter_snapshot'] = {'observed_at': '2026-12-07T11:59:00Z',
                                                     'text': text, 'version_claim': 'ELM327 v1.5'}
                payload = encode(doc)
                summary = captures.retain(root, payload)
                self.assertEqual(summary['adapter_parameter_observation']['status'], expected)
                self.assertEqual(summary['event_count'], len(doc['events']))
                self.assertEqual((root / 'captures' / (summary['capture_id'] + '.json')).read_bytes(), payload)
                self.assertEqual(captures.search(root, OTHER), [])
                self.assertEqual(captures.search(root, OWNER)[0]['adapter_parameter_observation']['status'], expected)
                with self.assertRaises(ValueError):
                    captures.inspect(root, OTHER, summary['capture_id'])


if __name__ == '__main__':
    unittest.main()
