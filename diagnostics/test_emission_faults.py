from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import captures, elm, emission_faults as faults, mcp, standard_core
from diagnostics.test_captures import document, encode, OWNER, OTHER
from diagnostics.test_coverage_cards import standard_fixture


@contextmanager
def fault_fixture(root):
    r = faults.review()
    r['source_sha256'] = {}
    for name in ('references/source.py', 'references/LICENSE'):
        data = ('Generated static test evidence: ' + name).encode()
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        r['source_sha256'][name] = hashlib.sha256(data).hexdigest()
    review_path = root / 'emission-fault-reviews.json'
    review_path.write_text(json.dumps(r))
    with patch.object(faults, 'REVIEW_PATH', review_path):
        yield


class EmissionFaultTests(unittest.TestCase):
    def test_can_categories_counts_identifiers_and_duplicates(self):
        for protocol in range(6, 10):
            for request, response, category in [('03', '43', 'stored'), ('07', '47', 'pending'), ('0A', '4A', 'permanent')]:
                r = faults.decode_dtcs(response + '0501335133A133D0160133', protocol, request)
                self.assertEqual(r['codes'], ['P0133', 'C1133', 'B2133', 'U1016', 'P0133'])
                self.assertEqual(r['fault_category'], category)
                self.assertEqual(r['reported_count'], 5)
                self.assertEqual(r['duplicate_codes'], ['P0133'])
                self.assertTrue(r['complete_list_in_this_application_reply'])
                self.assertEqual(faults.decode_dtcs(response + '00', protocol, request)['codes'], [])

    def test_can_count_truncation_excess_empty_slot_and_wrong_service_fail(self):
        for payload in ('43', '430101', '430101330000', '43010000', '43000000', '47010133', '7F0711', '7F031100'):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                faults.decode_dtcs(payload, 6, '03')
        r = faults.decode_dtcs('43FF' + '0133' * 255, 6, '03')
        self.assertEqual(r['decoded_count'], 255)
        self.assertEqual(len(r['slots']), 255)

    def test_legacy_fragments_have_no_count_and_empty_slots_are_not_codes(self):
        for protocol in range(1, 6):
            for request, response in [('03', '43'), ('07', '47')]:
                r = faults.decode_dtcs(response + '01330000D016', protocol, request)
                self.assertEqual(r['codes'], ['P0133', 'U1016'])
                self.assertIsNone(r['reported_count'])
                self.assertIsNone(r['slots'][1]['code'])
                self.assertFalse(r['complete_list_in_this_application_reply'])
                self.assertTrue(r['empty_fragment_does_not_prove_no_other_replies'])
                self.assertEqual(faults.decode_dtcs(response + '000000000000', protocol, request)['codes'], [])
                with self.assertRaises(ValueError):
                    faults.decode_dtcs(response + '010133', protocol, request)
            self.assertEqual(faults.decode_dtcs('4A010133', protocol, '0A')['status'], 'layout_not_reviewed')

    def test_pending_and_unsupported_are_not_empty_fault_lists(self):
        for request in ('03', '07', '0A'):
            for code, status in [('78', 'response_pending'), ('11', 'negative_response'), ('22', 'negative_response')]:
                r = faults.decode_dtcs('7F' + request + code, 6, request)
                self.assertEqual(r['status'], status)
                self.assertNotIn('codes', r)
                self.assertEqual(r['support_conclusion'], 'unknown')

    def test_can_interleaving_multiframe_padding_malformed_and_wrong_replies_stay_separate(self):
        text = ('7E8 10 0A 43 04 01 33 D0 16\n7E9 02 43 00 FF FF FF FF FF\n'
                '7E8 21 01 33 51 33 FF FF FF\n7EA 03 7F 03 78\n'
                '7EB 04 7F 03 11 00\n7EC 04 43 02 01 33\n7ED 04 47 01 01 33')
        c = faults.annotate(elm.parse_response(text, 6, '03'), 6, '03')
        by_ecu = {m['ecu']: m for m in c['messages']}
        self.assertEqual(by_ecu['7E8']['dtc_observation']['codes'], ['P0133', 'U1016', 'P0133', 'C1133'])
        self.assertEqual(by_ecu['7E9']['dtc_observation']['codes'], [])
        self.assertEqual(by_ecu['7EA']['dtc_observation']['status'], 'response_pending')
        for ecu in ('7EB', '7EC'):
            self.assertIsNone(by_ecu[ecu]['dtc_observation'])
            self.assertIn('emissions_decode_issue', by_ecu[ecu])
        self.assertIsNone(by_ecu['7ED']['dtc_observation'])
        self.assertEqual(by_ecu['7ED']['status'], 'does_not_match_request')

    def test_legacy_same_ecu_fragments_are_preserved_without_merge_or_checksum_claim(self):
        text = '486B104303000302030300\n486B184300000000000000\n486B104303040000000000'
        c = faults.annotate(elm.parse_response(text, 2, '03'), 2, '03')
        self.assertEqual([m['ecu'] for m in c['messages']], ['486B10', '486B18', '486B10'])
        self.assertEqual(c['messages'][0]['dtc_observation']['codes'], ['P0300', 'P0302', 'P0303'])
        self.assertEqual(c['messages'][2]['dtc_observation']['codes'], ['P0304'])
        self.assertTrue(all(not m['checksum_checked_by_this_module'] for m in c['messages']))

    def test_freeze_cause_bitmap_frame_and_storage_states(self):
        self.assertEqual(faults.decode_freeze('4202000130', 6, '020200')['cause_dtc'], 'P0130')
        absent = faults.decode_freeze('4202000000', 2, '020200')
        self.assertIsNone(absent['cause_dtc'])
        self.assertEqual(absent['frame_storage_status'], 'reported_not_stored')
        bitmap = faults.decode_freeze('42000080000001', 6, '020000')
        self.assertEqual(bitmap['advertised_pids'], ['01', '20'])
        terminal = faults.decode_freeze('42E00000000001', 6, '02E000')
        self.assertTrue(terminal['terminal_reserved_bit_set'])
        self.assertEqual(terminal['advertised_pids'], [])
        additional = faults.decode_freeze('420C012080', 6, '020C01')
        self.assertIsNone(additional['value'])
        self.assertEqual(additional['quantity_interpretation'], 'manufacturer_additional_frame_layout_not_reviewed')
        for payload in ('420C012080', '420D002080', '420C0020', '420C00208000'):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                faults.decode_freeze(payload, 6, '020C00')

    def test_freeze_all_24_formulas_keep_actual_service_context_and_source_issues(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                for row in standard_core.REVIEW['metrics']:
                    raw = 128 if row['byte_width'] == 1 else 1024
                    payload = '42' + row['id'][2:] + '00' + raw.to_bytes(row['byte_width'], 'big').hex()
                    r = faults.interpret_freeze(root, payload, 2, '02' + row['id'][2:] + '00')
                    rule = row['reference_arithmetic']
                    self.assertAlmostEqual(r['value'], raw * rule['mul'] / rule['div'] + rule['add'])
                    self.assertTrue(r['payload'].startswith('42'))
                    self.assertEqual(r['frame_storage_status'], 'not_established')
                    self.assertEqual(r['source_issue_ids'], row['source_issue_ids'])
                    self.assertIsNone(r['healthy_assessment'])
                r = faults.interpret_freeze(root, '422F0000', 6, '022F00')
                self.assertIsNone(r['value'])
                self.assertEqual(r['reference_arithmetic_alternative'], 0)
                self.assertFalse(r['alternative_is_selected_value'])
                self.assertEqual(faults.interpret_freeze(root, '7F0278', 6, '020C00')['status'], 'response_pending')

    def test_frame_echo_is_checked_by_transport_and_capture_preview_preserves_owner_boundaries(self):
        d = document()
        d['events'] = [dict(d['events'][0], request='03', text='7E8 04 43 01 01 33\n7E9 04 43 02 01 33'),
                       dict(d['events'][0], request='020C00', text='7E8 05 42 0C 00 20 80\n7E9 05 42 0C 01 20 80'),
                       dict(d['events'][0], request='020200', text='7E8 05 42 02 00 00 00')]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            s = captures.retain(root, encode(d))
            preview = s['event_previews']
            self.assertEqual(preview[0]['messages'][0]['dtc_observation']['codes'], ['P0133'])
            self.assertIn('emissions_decode_issue', preview[0]['messages'][1])
            frame = preview[1]['messages']
            self.assertEqual(frame[0]['freeze_frame_observation']['frame_number'], 0)
            self.assertEqual(frame[0]['freeze_frame_observation']['data_hex'], '2080')
            self.assertEqual(frame[1]['status'], 'does_not_match_request')
            self.assertIsNone(frame[1]['freeze_frame_observation'])
            self.assertEqual(preview[2]['messages'][0]['freeze_frame_observation']['frame_storage_status'], 'reported_not_stored')
            self.assertFalse(captures.search(root, OTHER))
            full = mcp.call('diagnostic_capture_event', {'capture_id': s['capture_id']}, root, capture_owner=OWNER)
            self.assertIn('dtc_observation', full['event']['capture']['messages'][0])

    def test_preview_bounds_faults_while_full_event_preserves_every_code(self):
        payload = '4320' + '0133' * 32
        # Build an ISO-TP stream; non-application padding remains outside declared length.
        raw = bytes.fromhex(payload)
        lines = ['7E8 ' + (bytes([0x10, len(raw)]) + raw[:6]).hex(' ')]
        for i, start in enumerate(range(6, len(raw), 7), 1):
            lines.append('7E8 ' + (bytes([0x20 | (i % 16)]) + raw[start:start+7]).hex(' '))
        d = document();d['events'] = [dict(d['events'][0], request='03', text='\n'.join(lines))]
        _, summary, events = captures.compile_payload(encode(d))
        preview = summary['event_previews'][0]['messages'][0]['dtc_observation']
        self.assertEqual(len(preview['codes']), 16)
        self.assertTrue(preview['codes_truncated'])
        self.assertEqual(len(events[0]['capture']['messages'][0]['dtc_observation']['codes']), 32)

    def test_source_integrity_read_only_MCP_and_argument_bounds(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with fault_fixture(root):
                before = {p: p.read_bytes() for p in root.rglob('*') if p.is_file()}
                r = mcp.call('diagnostic_decode_emission_faults', {'protocol': 6, 'request': '07', 'payload': '47010133'}, root)
                self.assertEqual(r['codes'], ['P0133'])
                self.assertEqual({p: p.read_bytes() for p in before}, before)
                self.assertEqual(len(list(faults.records(root))), 5)
                many = '\n'.join(f'{0x600+i:03X} 02 43 00' for i in range(65))
                with self.assertRaisesRegex(ValueError, 'At most64'):
                    faults.decode_input(root, 6, '03', text=many)
                for arguments in ({'protocol': True, 'request': '03', 'payload': '4300'},
                                  {'protocol': 6, 'request': '04', 'payload': '4400'},
                                  {'protocol': 6, 'request': '03', 'payload': '4300', 'text': 'NO DATA'},
                                  {'protocol': 6, 'request': '03', 'payload': '4300', 'receive_extension': 1}):
                    with self.assertRaises(ValueError):
                        mcp.call('diagnostic_decode_emission_faults', arguments, root)
                (root / 'references/source.py').write_bytes(b'changed')
                with self.assertRaisesRegex(ValueError, 'integrity'):
                    faults.decode_input(root, 6, '03', payload='4300')

    def test_no_data_and_incomplete_streams_are_explicit_without_codes(self):
        for text in ('NO DATA', '7E8 10 0A 43 04 01 33 D0 16'):
            c = faults.annotate(elm.parse_response(text, 6, '03'), 6, '03')
            self.assertEqual(c['messages'], [])
            self.assertFalse(c['capture_complete'] if c['incomplete'] else False)
        c = faults.annotate(elm.parse_response('18DAF110F10443010133', 7, '03', 241), 7, '03')
        self.assertEqual(c['messages'][0]['dtc_observation']['codes'], ['P0133'])


if __name__ == '__main__':
    unittest.main()
