import copy
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, captures, catalog, elm, mcp, references, toyota_hybrid as th

# Source's documented acceptance bytes, MIT attribution in NOTICE-BETSY.txt.
ACCEPTANCE = ('61CE6D810B85ED85EB85E285DF85F085F685F185F385F485F385EB85E585E485E1'
              'D00E000000000000000085DF0385F605' + '13'*14 +
              'CF8CD180C54EAA000900008C498C1B8C54')
OWNER = '11111111-1111-4111-8111-111111111111'
OTHER = '22222222-2222-4222-8222-222222222222'


def can_text(payload, ecu='7EB'):
    data = bytes.fromhex(payload)
    if len(data) <= 7:
        return ecu + f' {len(data):02X} ' + data.hex(' ').upper()
    rows = [ecu + f' {0x10 | len(data)//256:02X} {len(data)%256:02X} ' + data[:6].hex(' ').upper()]
    for i, offset in enumerate(range(6, len(data), 7), 1):
        rows.append(ecu + f' {0x20 | i%16:02X} ' + data[offset:offset+7].hex(' ').upper())
    return '\n'.join(rows)


def document(owner=OWNER, request='21CED0CF', payload=ACCEPTANCE):
    tx, rx, _ = th.REQUESTS[request]
    return {'schema_version': 1, 'owner': owner, 'origin': 'simulator',
            'vehicle': {'reference': 'generated-prius', 'dataset': 'Toyota-Prius', 'year': 2009},
            'adapter': 'Generated test frames, not physical evidence',
            'events': [{'observed_at': '2026-12-07T12:00:00Z', 'protocol': 6,
                        'request': request, 'text': can_text(payload, rx),
                        'transmit_id': tx, 'receive_id': rx, 'decoder_profile': th.PROFILE}]}


def generated_snapshot(root):
    pins = {**th.PINS, 'hashes': {}}
    for name in ['LICENSE', 'NOTICE', 'README.md', th.PROTOCOL, th.GEN2, th.INF]:
        payload = ('Generated isolated test evidence: ' + name).encode()
        catalog.save(root / th.FOLDER / name, payload)
        pins['hashes'][name] = hashlib.sha256(payload).hexdigest()
    return pins


def values(result):
    return {row['id']: row['value'] for row in result['measurements']}


class ToyotaHybridTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.patcher = patch.object(th, 'PINS', generated_snapshot(self.root))
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def decode(self, request='21CED0CF', response=ACCEPTANCE, ecu='7EB'):
        return th.inspect(self.root, profile_id=th.PROFILE, request=request,
                          response_ecu=ecu, application_response=response)

    def test_source_acceptance_quantities_and_formulas(self):
        result = self.decode()
        v = values(result)
        self.assertEqual(len(v), 38)
        self.assertEqual((v['soc'], v['pack_current']), (54.5, 2.67))
        self.assertEqual((v['block_voltage_01'], v['block_voltage_14']), (15.17, 15.05))
        self.assertEqual(v['block_resistance_14'], 19)
        self.assertEqual(v['auxiliary_voltage'], 13.8)
        self.assertEqual((v['charge_control_limit'], v['discharge_control_limit']), (-25, 21))
        self.assertEqual([v[f'battery_temperature_{i}'] for i in (1, 2, 3)], [31.5, 31, 31.6])
        self.assertEqual(result['derived']['sum_of_block_voltages_V'], 212.15)
        self.assertEqual(result['derived']['block_voltage_spread_V'], 0.23)
        self.assertFalse(result['vehicle_fitment_verified'])
        self.assertIsNone(result['healthy_assessment'])

    def test_standalone_and_combined_return_identical_fields(self):
        raw = bytes.fromhex(ACCEPTANCE)
        separate = {}
        for req, data in [('21CE', raw[:33]), ('21D0', b'\x61' + raw[33:63]), ('21CF', b'\x61' + raw[63:])]:
            separate.update(values(self.decode(req, data.hex())))
        self.assertEqual(separate, values(self.decode()))

    def test_section_marker_bytes_inside_sensor_data_are_not_tags(self):
        raw = bytearray.fromhex(ACCEPTANCE)
        raw[31:33] = bytes.fromhex('85D0')
        raw[49] = 0xCF
        v = values(self.decode(response=raw.hex()))
        self.assertEqual(v['block_voltage_14'], 14.88)
        self.assertEqual(v['block_resistance_01'], 207)
        for offset in (33, 63):
            wrong = raw.copy()
            wrong[offset] = 0
            with self.assertRaisesRegex(ValueError, 'section tag'):
                self.decode(response=wrong.hex())

    def test_offset_binary_sign_and_no_clamping(self):
        for word, expected in [(0, -327.68), (32767, -0.01), (32768, 0), (65535, 327.67)]:
            raw = bytearray.fromhex(ACCEPTANCE)
            raw[3:5] = word.to_bytes(2, 'big')
            raw[5:7] = word.to_bytes(2, 'big')
            v = values(self.decode(response=raw.hex()))
            self.assertEqual(v['pack_current'], expected)
            self.assertEqual(v['block_voltage_01'], expected)
        raw[2] = 255
        raw[70] = 255
        v = values(self.decode(response=raw.hex()))
        self.assertEqual((v['soc'], v['delta_soc']), (127.5, 127.5))

    def test_temperature_integer_division_boundaries(self):
        for word, expected in [(0, -327.6), (9, -327.6), (10, -327.5),
                               (32759, -0.1), (32760, 0), (32769, 0), (32770, 0.1), (65535, 327.7)]:
            raw = bytearray.fromhex(ACCEPTANCE)
            raw[74:76] = word.to_bytes(2, 'big')
            self.assertEqual(values(self.decode(response=raw.hex()))['battery_temperature_1'], expected)

    def test_non14_layouts_and_ambiguous_extra_or_missing_bytes_rejected(self):
        for raw in [ACCEPTANCE[:-2], ACCEPTANCE + '00', '050' + ACCEPTANCE,
                    '10' + ACCEPTANCE, ACCEPTANCE.replace('D00E', 'D00F', 1),
                    ACCEPTANCE.replace('D00E', 'D000', 1), '621234' + ACCEPTANCE]:
            with self.subTest(raw=raw[:20]), self.assertRaises(ValueError):
                self.decode(response=raw)
        for request, start, end in [('21CE', 0, 33), ('21D0', 33, 63), ('21CF', 63, 80)]:
            data = bytes.fromhex(ACCEPTANCE)[start:end]
            if start:
                data = b'\x61' + data
            with self.assertRaises(ValueError):
                self.decode(request, data[:-1].hex())

    def test_exact_ecu_profile_and_read_request_required(self):
        for args in [dict(ecu='7EA'), dict(ecu='000007EB'), dict(request='2181'),
                     dict(request='14'), dict(response='GG'), dict(response='A'), dict(response='61 CE 0')]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.decode(**args)
        with self.assertRaises(ValueError):
            th.decode_payload('21CE', '7EB', ACCEPTANCE, profile_id='gen3')
        for request in ['21CECF', '21CED0', '22CED0CF', '21CED0CF00', '2701']:
            with self.subTest(request=request), self.assertRaises(ValueError):
                elm.request_bytes(request)
        self.assertEqual(elm.request_bytes('21CED0CF'), bytes.fromhex('21CED0CF'))

    def test_negative_response_keeps_code_and_no_values(self):
        r = self.decode(response='7F2111')
        self.assertEqual(r['status'], 'negative_response')
        self.assertEqual(r['negative_response_code'], 17)
        self.assertEqual(r['measurements'], [])

    def test_selected_combined_read_uses_actual_ELM_stream(self):
        from diagnostics.test_elm import ELMClientTests
        helper = ELMClientTests()
        self.addCleanup(helper.doCleanups)
        client, received, errors = helper.serve([
            ('ATSH7E3', 'OK\r'), ('ATCRA7EB', 'OK\r'),
            ('21CED0CF', can_text(ACCEPTANCE) + '\r')])
        client.protocol = 6
        result = client.read('21CED0CF', '7E3', '7EB')
        th.annotate(result, 6, '21CED0CF', '7E3')
        self.assertEqual(values(result['messages'][0]['toyota_hybrid_observation'])['soc'], 54.5)
        self.assertEqual(received, ['ATSH7E3', 'ATCRA7EB', '21CED0CF'])
        self.assertEqual(errors, [])
        client.close()

    def test_indexed_public_capture_labels_do_not_become_verified_origin(self):
        name = 'captures/synthetic/generated.md'
        data = b'---\norigin: simulator\ncar: "Gen3 label only"\n---\n- HV ECU (7E2): P0571\n7E2/21C7  61C7\nELM == 03261C70000\n'
        catalog.save(self.root / th.FOLDER / name, data)
        th.PINS['hashes'][name] = hashlib.sha256(data).hexdigest()
        references.index(self.root)
        row = references.search(self.root, 'P0571', 'reader_app_capture_reference')[0]
        self.assertEqual(row['definition']['source_labels']['origin'], 'simulator')
        self.assertEqual(row['definition']['source_request_labels'], ['21C7'])
        self.assertFalse(row['definition']['independently_verified_origin'])
        self.assertFalse(row['vehicle_verified'])
        self.assertEqual(row['definition']['normalized_response_shortfall_count'], 1)
        issue = references.search(self.root, 'short-declared-responses', 'reader_app_source_issue')[0]
        self.assertEqual(issue['definition']['occurrence_count'], 1)

    def test_compact_inf_unsigned_zero_and_unknown_ownership(self):
        for request in [f'21{x:02X}' for x in range(0xC6, 0xCB)]:
            raw = bytearray.fromhex('61' + request[2:] + '00'*48)
            for word in [0, 115, 65535]:
                raw[31:33] = word.to_bytes(2, 'big')
                r = self.decode(request, raw.hex(), '7EA')
                self.assertEqual(r['detail_code'], word or None)
                self.assertIsNone(r['DTC_ownership'])
                self.assertIsNone(r['meaning'])
                self.assertTrue(r['page_complete'])
            with self.assertRaises(ValueError):
                self.decode(request, raw[:-1].hex(), '7EA')

    def test_pins_license_absence_tampering_and_symlink_checks(self):
        for name in th.PINS['hashes']:
            path = self.root / th.FOLDER / name
            original = path.read_bytes()
            path.write_bytes(original + b' ')
            with self.assertRaisesRegex(ValueError, 'integrity'):
                self.decode()
            path.write_bytes(original)
        path.unlink()
        with self.assertRaisesRegex(ValueError, 'evidence'):
            list(th.records(self.root))
        target = self.root / 'outside.txt'
        target.write_bytes(original)
        path.symlink_to(target)
        with self.assertRaisesRegex(ValueError, 'evidence'):
            self.decode()
        with tempfile.TemporaryDirectory() as empty:
            self.assertEqual(list(th.records(Path(empty))), [])

    def test_reference_ingestion_MCP_and_year_scopes_preserve_claims(self):
        result = references.index(self.root)
        rows = references.search(self.root, '', 'toyota_hybrid_metric', limit=100)
        self.assertEqual(len(rows), 38)
        self.assertTrue(all(not row['definition']['auto_execute'] for row in rows))
        result = mcp.call('diagnostic_toyota_hybrid', {'profile_id': th.PROFILE, 'request': '21CED0CF',
            'response_ecu': '7EB', 'application_response': ACCEPTANCE}, self.root)
        self.assertEqual(values(result)['soc'], 54.5)
        with sqlite3.connect(self.root / 'read-plans.sqlite3') as db:
            db.execute('CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)')
        with patch.object(catalog, 'scope', return_value={'nameplates': ['Toyota-Prius']}):
            applicability.build(self.root)
        for year in (2003, 2004, 2009, 2010):
            context = applicability.context(self.root, 'Toyota-Prius', year)
            self.assertEqual(len(context['reader_app_vehicle_scope_references']), int(2004 <= year <= 2009))
            self.assertEqual(len(context['reader_profile_references']), int(year == 2009))
            self.assertFalse(context['catalog_ready'])

    def test_explicit_capture_selection_owner_scope_and_full_retained_fields(self):
        payload = json.dumps(document()).encode()
        summary = captures.retain(self.root, payload)
        self.assertEqual(summary['origin'], 'simulator')
        preview = summary['event_previews'][0]['messages'][0]['toyota_hybrid_observation']
        self.assertEqual(preview['measurement_count'], 38)
        self.assertFalse(preview['measurements_truncated'])
        self.assertEqual(len(preview['measurements']), 38)
        self.assertIn('formula', preview['measurement_details_omitted'])
        event = captures.inspect(self.root, OWNER, summary['capture_id'])['event']
        self.assertEqual(event['capture']['messages'][0]['status'], 'positive_response')
        self.assertEqual(len(event['capture']['messages'][0]['toyota_hybrid_observation']['measurements']), 38)
        self.assertEqual(captures.search(self.root, OTHER), [])
        with self.assertRaisesRegex(ValueError, 'owner'):
            captures.inspect(self.root, OTHER, summary['capture_id'])
        doc = document()
        del doc['events'][0]['decoder_profile']
        _, _, events = captures.compile_payload(json.dumps(doc).encode())
        self.assertNotIn('toyota_hybrid_observation', events[0]['capture']['messages'][0])

    def test_capture_route_selection_malformed_and_partial_data_remain_explicit(self):
        for update in [{'decoder_profile': 'gen3'}, {'transmit_id': '7E2'},
                       {'receive_id': '7EA'}, {'receive_extension': 0}, {'protocol': 7}]:
            doc = document()
            doc['events'][0].update(update)
            with self.subTest(update=update), self.assertRaises(ValueError):
                captures.compile_payload(json.dumps(doc).encode())
        doc = document(payload=ACCEPTANCE[:-2])
        _, summary, events = captures.compile_payload(json.dumps(doc).encode())
        message = events[0]['capture']['messages'][0]
        self.assertIsNone(message['toyota_hybrid_observation'])
        self.assertIn('exactly 80', message['toyota_hybrid_decode_issue'])
        doc = document()
        doc['events'][0]['text'] = doc['events'][0]['text'].splitlines()[0]
        _, summary, events = captures.compile_payload(json.dumps(doc).encode())
        self.assertFalse(summary['event_previews'][0]['capture_complete'])
        self.assertEqual(events[0]['capture']['messages'], [])


if __name__ == '__main__':
    unittest.main()
