import hashlib
import json
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

from diagnostics import captures, catalog, elm, legacy_mode06 as legacy, mcp

OWNER = "11111111-1111-4111-8111-111111111111"
OTHER = "22222222-2222-4222-8222-222222222222"


def generated_evidence(root):
    review = json.loads((catalog.PACKAGE / "legacy-mode06-review.json").read_text())
    payload = b"Generated standards evidence placeholder, not the actual PDF or a vehicle capture."
    review["document"]["sha256"] = hashlib.sha256(payload).hexdigest()
    catalog.save(root / legacy.FOLDER / review["document"]["file"], payload)
    path = root / "generated-legacy-mode06-review.json"
    catalog.save(path, review)
    return path


def frame(payload, header="486B10", check="00"):
    # The check byte is intentionally unvalidated, like caller-supplied ATH1 text.
    return header + payload + check


def document(owner=OWNER):
    return {"schema_version": 1, "owner": owner, "origin": "simulator",
            "vehicle": {"reference": "generated-old-car", "dataset": "Chevrolet-Malibu", "year": 2006},
            "adapter": "Generated legacy ELM replies; no physical vehicle or dongle",
            "events": [{"observed_at": "2026-12-07T12:00:00Z", "protocol": 2,
                        "request": "0602", "text": "\n".join([frame("46028400100000"), frame("46021600320020"),
                            frame("46028400110000", "486B18"), frame("7F0678", "486B20")])}]}


class LegacyMode06Tests(unittest.TestCase):
    def test_two_primary_document_examples_keep_different_components_and_single_limits(self):
        review = json.loads(legacy.REVIEWS.read_text())
        examples = review["references"][3]["facts"]["examples"]
        for example in examples:
            for protocol in legacy.PROTOCOLS:
                result = legacy.decode_payload(example["application_response_hex"], protocol, 2)
                self.assertEqual(result["wire_tltcid"], example["wire_TLTCID_hex"])
                self.assertEqual(result["wire_component_id_low7"], example["component_id_low7_hex"])
                self.assertEqual(result["reported_limit_type"], example["reported_limit_type"])
                self.assertEqual(result["raw_unsigned"], {"test_value": example["raw_test_value"], "limit": example["raw_test_limit"]})
                self.assertIsNone(result["engineering_values"])
                self.assertFalse(result["limit_comparison_performed"])
                self.assertFalse(result["manufacturer_table_ID_binding_established"])
                self.assertFalse(result["test_completion_established"])
                self.assertFalse(result["freshness_established"])
                self.assertIsNone(result["healthy_assessment"])

    def test_every_combined_byte_and_unsigned_boundary_preserves_exact_wire_fields(self):
        for combined in range(256):
            for value, limit in ((0, 65535), (32767, 32768), (32768, 32767), (65535, 0)):
                payload = bytes([0x46, 2, combined]) + value.to_bytes(2, 'big') + limit.to_bytes(2, 'big')
                result = legacy.decode_payload(payload.hex(), 2)
                self.assertEqual(result["wire_tltcid"], f"{combined:02X}")
                self.assertEqual(result["wire_component_id_low7"], f"{combined % 128:02X}")
                self.assertEqual(result["reported_limit_type"], "maximum" if combined < 128 else "minimum")
                self.assertEqual(result["raw_unsigned"], {"test_value": value, "limit": limit})
                self.assertEqual(result["kind"], "test")

    def test_availability_one_hot_bits_all_bases_and_terminal_reserved_bit(self):
        for base in range(0, 256, 32):
            for position in range(32):
                bitmap = (1 << (31 - position)).to_bytes(4, 'big')
                result = legacy.decode_payload((bytes([0x46, base, 0xFF]) + bitmap).hex(), 3, base)
                tid = base + position + 1
                self.assertEqual(result["advertised_tids"], [f"{tid:02X}"] if tid <= 255 else [])
                self.assertEqual(result["reserved_out_of_byte_bits_set"], ["100"] if tid == 256 else [])
                self.assertEqual(result["next_bitmap_tid"], f"{base+32:02X}" if position == 31 and base < 224 else None)
                self.assertEqual(result["filler_byte"], "FF")
        result = legacy.decode_payload("4600FF00000000", 2)
        self.assertEqual(result["advertised_tids"], [])
        self.assertNotIn("wire_tltcid", result)

    def test_negative_response_is_not_a_test_and_does_not_echo_a_TID(self):
        result = legacy.decode_payload("7f0678", 5, 2)
        self.assertEqual(result["status"], "negative_response")
        self.assertEqual(result["negative_response_code"], "78")
        self.assertFalse(result["request_tid_echoed"])
        self.assertNotIn("raw_unsigned", result)
        self.assertNotIn("tid", result)
        for bad in ("7F06", "7F067800", "7F0178"):
            with self.assertRaises(ValueError):
                legacy.decode_payload(bad, 2, 2)

    def test_wrong_namespace_length_filler_request_echo_and_boolean_arguments_rejected(self):
        good = "46028400100000"
        for protocol in (0, 6, 7, 8, 9, True, 2.0, "2"):
            with self.subTest(protocol=protocol), self.assertRaises(ValueError):
                legacy.decode_payload(good, protocol)
        for bad in ("46", "4600", good[:-2], good + "00", good + good, "46000100000000", "4601010B01F4000003E8", "46 02 84 00 10 00 00", "not hex"):
            with self.subTest(payload=bad), self.assertRaises(ValueError):
                legacy.decode_payload(bad, 2)
        for tid in (True, -1, 256, 2.0, "02", 1):
            with self.subTest(tid=tid), self.assertRaises(ValueError):
                legacy.decode_payload(good, 2, tid)
        for args in ({}, {"payload":good,"text":"NO DATA"}, {"text":"NO DATA"}):
            with self.assertRaises(ValueError):
                legacy.decode_input(2, **args)

    def test_interleaved_min_max_duplicates_other_ECUs_errors_and_order_are_retained(self):
        payloads = [("46028400100000", "486B10"), ("46020400200030", "486B10"),
                    ("46028400110000", "486B10"), ("46028400120000", "486B18"),
                    ("46028400", "486B10"), ("46038400100000", "486B10"), ("7F0678", "486B20")]
        text = "\n".join(frame(payload, header) for payload, header in payloads)
        result = legacy.decode_input(2, text=text, requested_tid=2)
        messages = result["capture"]["messages"]
        self.assertEqual([m["payload"] for m in messages], [p for p, _ in payloads])
        self.assertEqual([m["ecu"] for m in messages], [h for _, h in payloads])
        self.assertEqual([m["legacy_monitor_response"]["duplicate_observation_key"] for m in messages[:4]], [True, False, True, False])
        self.assertEqual([m["legacy_monitor_response"]["reported_limit_type"] for m in messages[:2]], ["minimum", "maximum"])
        self.assertIn("legacy_monitor_decode_issue", messages[4])
        self.assertIsNone(messages[4]["legacy_monitor_response"])
        self.assertEqual(messages[5]["status"], "does_not_match_request")
        self.assertIsNone(messages[5]["legacy_monitor_response"])
        self.assertEqual(messages[6]["legacy_monitor_response"]["kind"], "negative_response")
        self.assertTrue(all(m["checksum_checked_by_this_module"] is False for m in messages))
        self.assertIsNone(result["all_ECU_replies_received"])

    def test_no_data_does_not_invent_support_absence_or_health(self):
        for protocol in legacy.PROTOCOLS:
            result = legacy.decode_input(protocol, text="NO DATA\r>", requested_tid=0)
            self.assertEqual(result["capture"]["messages"], [])
            self.assertEqual(result["capture"]["adapter_messages"], ["NO DATA"])
            self.assertIsNone(result["all_ECU_replies_received"])
            self.assertIsNone(result["healthy_assessment"])
        with self.assertRaises(ValueError):
            legacy.decode_input(2, text="BUS ERROR", requested_tid=2)

    def test_capture_retention_owner_scope_and_raw_evidence_keep_annotations(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            payload = json.dumps(document()).encode()
            summary = captures.retain(root, payload)
            self.assertEqual(summary["capture_id"], hashlib.sha256(payload).hexdigest())
            self.assertEqual(summary["origin"], "simulator")
            preview = summary["event_previews"][0]["messages"][0]["legacy_monitor_response"]
            self.assertFalse(summary["event_previews"][0]["messages"][0]["checksum_checked_by_this_module"])
            self.assertEqual(preview["wire_tltcid"], "84")
            self.assertEqual(preview["wire_component_id_low7"], "04")
            self.assertFalse(preview["limit_comparison_performed"])
            full = captures.inspect(root, OWNER, summary["capture_id"], 0)
            message = full["event"]["capture"]["messages"][0]
            self.assertFalse(message["checksum_checked_by_this_module"])
            self.assertIn("layout_source", message["legacy_monitor_response"])
            self.assertTrue(full["raw_integrity_verified"])
            self.assertEqual(captures.search(root, OWNER)[0], summary)
            self.assertEqual(captures.search(root, OTHER), [])
            with self.assertRaisesRegex(ValueError, "owner"):
                captures.inspect(root, OTHER, summary["capture_id"], 0)

    def test_capture_preview_keeps_malformed_decode_issue(self):
        data = document()
        data["events"][0]["text"] = frame("46028400")
        _, summary, events = captures.compile_payload(json.dumps(data).encode())
        preview = summary["event_previews"][0]["messages"][0]
        self.assertIsNone(preview["legacy_monitor_response"])
        self.assertIn("exactly seven", preview["legacy_monitor_decode_issue"])
        self.assertEqual(events[0]["capture"]["messages"][0]["payload"], "46028400")

    def test_reference_import_checks_PDF_hash_and_does_not_claim_vehicle_fitment(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with patch.object(legacy, "REVIEWS", generated_evidence(root)):
                rows = list(legacy.records(root))
                self.assertEqual(len(rows), 4)
                self.assertTrue(all(r["kind"] == legacy.KIND and r["vehicle_verified"] is False for r in rows))
                self.assertEqual(rows[0]["definition"]["application_response_bytes"], 7)
                self.assertEqual(rows[2]["definition"]["limits_per_application_reply"], 1)
                self.assertTrue(all(r["definition"]["vehicle_engine_ECU_binding_verified"] is False for r in rows))
                (root / legacy.FOLDER / 'j1979-2002.pdf').write_bytes(b"wrong")
                with self.assertRaisesRegex(ValueError, "integrity"):
                    list(legacy.records(root))
            self.assertEqual(list(legacy.records(root / 'absent')), [])

    def test_actual_stdio_tool_list_uniqueness_payload_decode_and_errors(self):
        requests = [{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}},
                    {"jsonrpc":"2.0","method":"notifications/initialized"},
                    {"jsonrpc":"2.0","id":2,"method":"tools/list"}]
        for i, args in enumerate([{"protocol":2,"payload":"46028400100000"},
                                 {"protocol":2,"text":"NO DATA","requested_tid":0},
                                 {"protocol":6,"payload":"46028400100000"}], 3):
            requests.append({"jsonrpc":"2.0","id":i,"method":"tools/call","params":{"name":"diagnostic_decode_legacy_monitor","arguments":args}})
        process = subprocess.run([sys.executable,'-m','diagnostics.mcp','--capture-owner',OWNER],
            input=''.join(json.dumps(r)+'\n' for r in requests),text=True,capture_output=True,check=True,timeout=5)
        replies = [json.loads(line) for line in process.stdout.splitlines()]
        names = [t["name"] for t in replies[1]["result"]["tools"]]
        self.assertIn("diagnostic_decode_legacy_monitor", names)
        self.assertEqual(len(names), len(set(names)))
        self.assertFalse(replies[2]["result"]["isError"])
        result = json.loads(replies[2]["result"]["content"][0]["text"])
        self.assertEqual(result["wire_component_id_low7"], "04")
        self.assertFalse(replies[3]["result"]["isError"])
        self.assertTrue(replies[4]["result"]["isError"])
        self.assertEqual(process.stderr, '')
        with self.assertRaises(ValueError):
            mcp.call('diagnostic_decode_legacy_monitor',{'protocol':True,'payload':'46028400100000'},Path('.'))


class LegacyELMTests(unittest.TestCase):
    def serve(self, responses):
        client_socket, server = socket.socketpair()
        received, errors = [], []
        def run():
            try:
                with server:
                    server.settimeout(2)
                    for expected, response in responses:
                        command = bytearray()
                        while not command.endswith(b'\r'):
                            part = server.recv(1)
                            if not part:
                                return
                            command.extend(part)
                        received.append(command[:-1].decode())
                        if received[-1] != expected:
                            raise AssertionError((expected, received[-1]))
                        server.sendall(response.encode())
                        server.sendall(b'>')
            except Exception as error:
                errors.append(error)
        thread = threading.Thread(target=run)
        thread.start()
        self.addCleanup(thread.join, 3)
        self.addCleanup(client_socket.close)
        return elm.ELMClient(client_socket, 1), received, errors

    def test_selected_read_all_legacy_protocols_uses_existing_functional_headers(self):
        for protocol in legacy.PROTOCOLS:
            client, received, errors = self.serve([('0602',frame('46028400100000'))])
            client.protocol = protocol
            result = client.read('0602')
            self.assertEqual(received, ['0602'])
            self.assertEqual(result['request'], '0602')
            self.assertEqual(result['messages'][0]['legacy_monitor_response']['reported_limit_type'], 'minimum')
            self.assertFalse(result['messages'][0]['checksum_checked_by_this_module'])
            client.close()
            self.assertEqual(errors, [])

    def test_custom_legacy_routes_flow_control_and_control_services_remain_rejected_before_IO(self):
        client, received, errors = self.serve([])
        client.protocol = 2
        for request, params in [('0602',{'transmit_id':'10'}),('0602',{'receive_id':'10'}),
                ('0602',{'transmit_extension':1,'receive_extension':2}),('0602',{'force_flow_control':True}),
                ('0801',{}),('04',{}),('2701',{}),('2E123400',{})]:
            with self.assertRaises(ValueError):
                client.read(request, **params)
        self.assertEqual(received, [])
        client.close()
        self.assertEqual(errors, [])

    def test_reader_keeps_negative_and_malformed_observations_alongside_good_reply(self):
        text = '\n'.join([frame('7F0678'),frame('46028400'),frame('46028400100000')])
        client, _, errors = self.serve([('0602',text)])
        client.protocol = 2
        result = client.read('0602')
        messages = result['messages']
        self.assertEqual(messages[0]['legacy_monitor_response']['negative_response_code'], '78')
        self.assertIsNone(messages[1]['legacy_monitor_response'])
        self.assertIn('legacy_monitor_decode_issue', messages[1])
        self.assertEqual(messages[2]['legacy_monitor_response']['raw_unsigned']['test_value'], 16)
        client.close()
        self.assertEqual(errors, [])

    def test_CLI_TCP_handshake_standard_profile_legacy_read_and_capture_retention(self):
        listener = socket.socket()
        listener.bind(('127.0.0.1',0))
        listener.listen(1)
        listener.settimeout(5)
        port = listener.getsockname()[1]
        responses = [(c,'OK') for c in ('ATD','ATE0','ATL0','ATS1','ATH1','ATCAF1','ATCFC1','ATTAF1','ATSP0')]
        responses += [('0100',frame('410080000000')),('ATDPN','A2'),
                      ('0100',frame('410080000000')),('0101',frame('410100070000')),
                      ('0602',frame('46028400100000'))]
        received, errors = [], []
        def run():
            try:
                with listener, listener.accept()[0] as connection:
                    connection.settimeout(3)
                    for expected,response in responses:
                        command = bytearray()
                        while not command.endswith(b'\r'):
                            part = connection.recv(1)
                            if not part:
                                raise AssertionError('client closed before expected command')
                            command.extend(part)
                        received.append(command[:-1].decode())
                        if received[-1] != expected:
                            raise AssertionError((expected,received[-1]))
                        connection.sendall(response.encode()+b'>')
            except Exception as error:
                errors.append(error)
        thread = threading.Thread(target=run)
        thread.start()
        self.addCleanup(thread.join, 6)
        self.addCleanup(listener.close)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            process = subprocess.run([sys.executable,'-m','diagnostics.elm','--host','127.0.0.1','--port',str(port),
                '--request','0602','--capture-standard-profile','--save-capture','--capture-owner',OWNER,
                '--vehicle-ref','tcp-simulation','--dataset','Chevrolet-Malibu','--year','2006','--root',str(root)],
                capture_output=True,text=True,check=True,timeout=10)
            output = json.loads(process.stdout)
            monitor = output['reading']['messages'][0]['legacy_monitor_response']
            self.assertEqual(monitor['raw_unsigned']['test_value'], 16)
            summary = output['retained_capture']
            self.assertEqual(summary['event_count'], 3)
            self.assertEqual(summary['origin'], 'local_reader_unverified')
            detail = captures.inspect(root,OWNER,summary['capture_id'],2)
            message = detail['event']['capture']['messages'][0]
            self.assertEqual(message['legacy_monitor_response']['wire_tltcid'], '84')
            self.assertFalse(message['checksum_checked_by_this_module'])
            self.assertFalse(message['legacy_monitor_response']['test_completion_established'])
            self.assertEqual(summary['event_previews'][1]['messages'][0]['standard_observation']['kind'], 'monitor_status_since_DTCs_cleared')
            self.assertEqual(process.stderr, '')
        thread.join(3)
        self.assertEqual(received, [c for c,_ in responses])
        self.assertEqual(errors, [])


if __name__ == '__main__':
    unittest.main()
