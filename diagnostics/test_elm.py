import json
import socket
import subprocess
import sys
import threading
import time
import unittest
from pathlib import Path
import hashlib
import sqlite3
import tempfile
from unittest.mock import patch

from diagnostics.elm import ELMClient, MAX_REPLY, parse_response, protocol_number, request_bytes
from diagnostics.gm_identity import j1850_crc
from diagnostics import gm


class ELMFramingTests(unittest.TestCase):
    def test_single_frame_and_positive_prefix(self):
        result = parse_response("010C\rSEARCHING...\r7E8 04 41 0C 1A F8 00 00 00\r>", 6, "010C")
        self.assertTrue(result["capture_complete"])
        self.assertEqual(result["messages"][0]["signal_bytes"], "1AF8")
        self.assertEqual(result["messages"][0]["ecu"], "7E8")
        self.assertEqual(parse_response("7E8 03 41 0D 22", 6, "010C")["messages"][0]["status"], "does_not_match_request")

    def test_interleaved_multiframe_keeps_ecus_separate(self):
        capture = "7E8 10 0A 62 12 34 01 02 03\n7E9 10 0A 62 12 34 AA BB CC\n7E8 21 04 05 06 07 00 00 00\n7E9 21 DD EE FF 11 00 00 00"
        result = parse_response(capture, 6, "221234")
        self.assertTrue(result["capture_complete"])
        a, b = result["messages"]
        self.assertEqual(a["signal_bytes"], "01020304050607")
        self.assertEqual(b["signal_bytes"], "AABBCCDDEEFF11")
        self.assertNotEqual(a["ecu"], b["ecu"])

    def test_29_bit_and_legacy_headers(self):
        result = parse_response("18 DA F1 10 04 41 0C 1A F8 00 00 00", 7, "010C")
        self.assertEqual(result["messages"][0]["ecu"], "18DAF110")
        result = parse_response("48 6B 10 41 00 BE 3E B8 11 FA", 2, "0100")
        self.assertEqual(result["messages"][0]["signal_bytes"], "BE3EB811")
        self.assertEqual(result["messages"][0]["ecu"], "486B10")
        self.assertFalse(result["messages"][0]["checksum_checked_by_this_module"])

    def test_extended_addressing_preserves_separate_ecus_and_prefix(self):
        capture = "612 F1 10 0B 62 12 34 00 01\n682 F1 10 0B 62 12 34 AA BB\n612 F1 21 02 03 04 05 06 07\n682 F1 21 CC DD EE FF 11 22"
        a, b = parse_response(capture, 6, "221234", receive_extension=0xF1)["messages"]
        self.assertEqual(a["signal_bytes"], "0001020304050607")
        self.assertEqual(b["signal_bytes"], "AABBCCDDEEFF1122")
        self.assertEqual(a["address_extension"], "F1")
        capture = "7582A10076116000000\n7582A21003900000000"
        result = parse_response(capture, 6, "2116", receive_extension=0x2A)
        self.assertEqual(result["messages"][0]["signal_bytes"], "0000000039")
        self.assertTrue(result["capture_complete"])
        for invalid in ("7582B10076116000000", "7582A10066116000000", "7582A07611600000000"):
            with self.assertRaises(ValueError):
                parse_response(invalid, 6, "2116", receive_extension=0x2A)
        with self.assertRaises(ValueError):
            parse_response("", 2, "0100", receive_extension=0x2A)

    def test_negative_no_data_and_incomplete_are_not_success(self):
        result = parse_response("7E8 03 7F 22 78", 6, "221234")
        self.assertEqual(result["messages"][0]["status"], "negative_response")
        self.assertEqual(result["messages"][0]["negative_response_code"], "78")
        result = parse_response("NO DATA", 6, "010C")
        self.assertEqual(result["messages"], [])
        result = parse_response("7E8 10 0A 62 12 34 01 02 03", 6, "221234")
        self.assertFalse(result["capture_complete"])
        self.assertEqual(result["messages"], [])

    def test_corrupt_or_ambiguous_input_is_rejected(self):
        for capture in ("7E8 21 01 02", "7E8 10 0A 62 12 34 01 02 03\n7E8 22 04 05 06 07", "7E8 07 41 0C 01", "41 0C 1A F8", "7E8 00", "7E8 04 41 0C 1A F8 FF FF FF FF", "BUFFER FULL", "garbage"):
            with self.subTest(capture=capture), self.assertRaises(ValueError):
                parse_response(capture, 6, "010C")

    def test_read_services_and_protocol_detection(self):
        self.assertEqual(request_bytes("22 12 34"), b"\x22\x12\x34")
        for request in ("2E123401", "3101FF00", "2701", "ATZ", "010C\r04", "010C00", "04", "", "09"):
            with self.subTest(request=request), self.assertRaises(ValueError):
                request_bytes(request)
        self.assertEqual(protocol_number("A6"), 6)
        self.assertEqual(protocol_number("2"), 2)
        with self.assertRaises(ValueError):
            protocol_number("A0")


class ELMClientTests(unittest.TestCase):
    def serve(self, responses):
        client, server = socket.socketpair()
        received, errors = [], []
        def run():
            try:
                server.settimeout(2)
                for expected, response in responses:
                    command = bytearray()
                    while not command.endswith(b"\r"):
                        part = server.recv(1)
                        if not part:
                            return
                        command.extend(part)
                    received.append(command[:-1].decode())
                    if received[-1] != expected:
                        raise AssertionError((received[-1], expected))
                    if response is None:
                        time.sleep(0.1)
                    else:
                        # Split the prompt to exercise stream framing.
                        server.sendall(response.encode())
                        server.sendall(b">")
            except Exception as error:
                errors.append(error)
            finally:
                server.close()
        thread = threading.Thread(target=run)
        thread.start()
        self.addCleanup(thread.join, 3)
        self.addCleanup(client.close)
        return ELMClient(client, timeout=1), received, errors

    def test_actual_stream_handshake_and_read(self):
        responses = [(c, "OK\r") for c in ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", "ATSP0")]
        responses += [("0100", "7E8 06 41 00 BE 3E B8 11\r"), ("ATDPN", "A6\r"), ("ATSH7E0", "OK\r"), ("ATCRA7E8", "OK\r"), ("221234", "7E8 05 62 12 34 64 00\r")]
        client, received, errors = self.serve(responses)
        discovery = client.initialize()
        self.assertEqual(discovery["messages"][0]["signal_bytes"], "BE3EB811")
        result = client.read("221234", "7E0", "7E8")
        self.assertEqual(result["messages"][0]["signal_bytes"], "6400")
        client.close()
        self.assertEqual(received[-1], "221234")
        self.assertEqual(errors, [])

    def test_CAN_monitor_read_uses_functional_address_and_reassembles_complete_response(self):
        responses = [("ATSH7DF", "OK"), ("ATCRA", "OK"),
                     ("0601", "7E8 10 0A 46 01 01 0B 01 F4\n7E8 21 00 00 03 E8 00 00 00")]
        client, received, errors = self.serve(responses)
        client.protocol = 6
        capture = client.read("0601")
        self.assertTrue(capture["capture_complete"])
        self.assertEqual(capture["messages"][0]["payload"], "4601010B01F4000003E8")
        self.assertEqual(capture["messages"][0]["status"], "positive_response")
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])
        wrong = parse_response("7E8 10 0A 46 02 01 0B 01 F4\n7E8 21 00 00 03 E8 00 00 00", 6, "0601")
        self.assertEqual(wrong["messages"][0]["status"], "does_not_match_request")

    def test_monitor_request_rejects_wrong_lengths_and_control_services_before_io(self):
        client, received, _ = self.serve([])
        for request in ("06", "060102", "08", "0801"):
            with self.assertRaises(ValueError):
                request_bytes(request)
        self.assertEqual(received, [])
        client.close()

    def test_CAN_calibration_ID_and_CVN_acquisition_preserve_raw_responses(self):
        from diagnostics import calibration_info
        from diagnostics.test_calibration_info import CAMRY_CAPTURE
        responses = [("ATSH7DF", "OK"), ("ATCRA", "OK"), ("0904", CAMRY_CAPTURE),
                     ("ATSH7DF", "OK"), ("ATCRA", "OK"), ("0906", "7E8 07 49 06 01 89 AB CD EF")]
        client, received, errors = self.serve(responses)
        client.protocol = 6
        capture = client.read("0904")
        decoded = calibration_info.decode_payload(capture["messages"][0]["payload"], 6, 4)
        self.assertEqual(decoded["records"][0]["calibration_id"], "30677000")
        capture = client.read("0906")
        decoded = calibration_info.decode_payload(capture["messages"][0]["payload"], 6, 6)
        self.assertEqual(decoded["records"][0]["calibration_verification_number_hex"], "89ABCDEF")
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_gm_vpw_handshake_property_and_restore_standard_obd(self):
        defaults = ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1")
        responses = [(c, "OK") for c in defaults + ("ATSP0",)]
        responses += [("0100", "486B104100BE3EB811FA"), ("ATDPN", "A2")]
        responses += [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
        # Synthetic P01 OS response; CRC implementation is checked separately
        # against the published codewords in test_gm_identity.
        raw = bytes.fromhex("6CF0107C0A00C028CE")
        responses += [("3C0A", raw.hex() + f"{j1850_crc(raw):02X}")]
        responses += [(c, "OK") for c in defaults + ("ATTP2",)]
        responses += [("0100", "486B104100BE3EB811FA"), ("0100", "486B104100BE3EB811FA")]
        client, received, errors = self.serve(responses)
        client.initialize()
        value = client.read_gm_property()
        self.assertEqual(value["decoded"]["value"], 12593358)
        self.assertTrue(value["decoded"]["crc_checked_here"])
        self.assertFalse(value["physical_adapter_verified"])
        self.assertEqual(client.read("0100")["messages"][0]["signal_bytes"], "BE3EB811")
        self.assertFalse(client._custom_legacy_state)
        self.assertEqual(client.read("0100")["messages"][0]["status"], "positive_response")
        self.assertEqual(client.protocol, 2)
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_gm_repeated_properties_keep_negative_missing_and_duplicate_results(self):
        responses = []
        for property, reply in [("os_id", "NO DATA"), ("hardware_id", "6CF0107F3C12"),
                                ("calibration_id", "6CF0107C0800010203")]:
            responses += [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
            if reply != "NO DATA":
                reply += f"{j1850_crc(bytes.fromhex(reply)):02X}"
            if property == "calibration_id":
                reply += "\n" + reply
            command = {"os_id": "3C0A", "hardware_id": "3C04", "calibration_id": "3C08"}[property]
            responses.append((command, reply))
        client, received, errors = self.serve(responses)
        client.protocol = 2
        self.assertEqual(client.read_gm_property()["status"], "no_data")
        negative = client.read_gm_property("hardware_id")
        self.assertEqual(negative["status"], "negative_response")
        self.assertEqual(negative["capture"]["messages"][0]["negative_response_code"], "12")
        ambiguous = client.read_gm_property("calibration_id")
        self.assertEqual(ambiguous["status"], "ambiguous_response")
        self.assertIsNone(ambiguous["decoded"])
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_gm_invalid_crc_or_unexpected_sender_retires_connection(self):
        wrong_header = "6CF0117C0A00C02BCE"
        wrong_header += f"{j1850_crc(bytes.fromhex(wrong_header)):02X}"
        for reply in ("6CF0107C0A00C02BCE00", wrong_header):
            responses = [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
            client, _, errors = self.serve(responses + [("3C0A", reply)])
            client.protocol = 2
            with self.assertRaises(ValueError):
                client.read_gm_property()
            self.assertTrue(client.closed)
            self.assertEqual(errors, [])

    def test_gm_configuration_and_restore_failures_retire_connection(self):
        for responses, restore in [([("ATSH6C10F0", "OK"), ("ATSRF0", "NO DATA")], False),
                                   ([("ATD", "OK"), ("ATE0", "?")], True)]:
            client, received, errors = self.serve(responses)
            client.protocol = 2
            client._custom_legacy_state = restore
            with self.assertRaises(ValueError):
                client.read("0100") if restore else client.read_gm_property()
            self.assertTrue(client.closed)
            self.assertEqual(received, [c for c, _ in responses])
            self.assertEqual(errors, [])

    def test_gm_unknown_property_wrong_protocol_and_raw_service_reject_before_io(self):
        client, received, _ = self.serve([])
        for protocol in (None, 1, 3, 4, 5, 6, 7, 8, 9):
            client.protocol = protocol
            with self.assertRaisesRegex(ValueError, "requires detected"):
                client.read_gm_property()
        client.protocol = 2
        for property in ("vin", "os_id\r04", "3C0A"):
            with self.assertRaisesRegex(ValueError, "Unknown GM property"):
                client.read_gm_property(property)
        with self.assertRaises(ValueError):
            client.read("3C0A")
        self.assertEqual(received, [])

    def test_timeout_retires_connection(self):
        client, _, _ = self.serve([("010C", None)])
        client.protocol, client.timeout = 6, 0.02
        with self.assertRaises(TimeoutError):
            client._exchange("010C")
        self.assertTrue(client.closed)
        with self.assertRaisesRegex(ValueError, "closed"):
            client._exchange("010D")

    def test_extended_flow_control_and_reset_between_reads(self):
        commands = ("ATPC", "ATTP6", "ATTA2A", "ATSH750", "ATCRA758", "ATCEA2A", "ATFCSH750", "ATFCSD2A300000", "ATFCSM1", "ATBI")
        responses = [(c, "OK") for c in commands]
        responses += [("2116", "7582A10076116000000\n7582A21003900000000")]
        responses += [(c, "OK") for c in ("ATPC", "ATTP6", "ATTAF1", "ATSH7DF", "ATCRA", "ATCEA", "ATFCSM0", "ATBI")]
        responses += [("010C", "7E8 04 41 0C 1A F8")]
        client, received, errors = self.serve(responses)
        client.protocol = 6
        result = client.read("2116", "750", "758", 0x2A, 0x2A, True)
        self.assertEqual(result["messages"][0]["signal_bytes"], "0000000039")
        self.assertEqual(client.read("010C")["messages"][0]["signal_bytes"], "1AF8")
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_fixed_29bit_forced_flow_control(self):
        commands = ("ATSH18DA10F1", "ATCRA18DAF110", "ATFCSH18DA10F1", "ATFCSD300000", "ATFCSM1")
        responses = [(c, "OK") for c in commands]
        responses += [("221234", "18DAF110 05 62 12 34 64 00")]
        client, received, errors = self.serve(responses)
        client.protocol = 7
        self.assertEqual(client.read("221234", "18DA10F1", "18DAF110", force_flow_control=True)["messages"][0]["signal_bytes"], "6400")
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_bad_extended_response_retires_connection(self):
        commands = ("ATPC", "ATTP6", "ATTA2A", "ATSH750", "ATCRA758", "ATCEA2A", "ATFCSH750", "ATFCSD2A300000", "ATFCSM1", "ATBI")
        client, _, errors = self.serve([(c, "OK") for c in commands] + [("2116", "7582B03611600")])
        client.protocol = 6
        with self.assertRaisesRegex(ValueError, "address extension"):
            client.read("2116", "750", "758", 0x2A, 0x2A)
        self.assertTrue(client.closed)
        self.assertEqual(errors, [])

    def test_unexpected_ecu_rejected(self):
        client, _, _ = self.serve([("ATSH7E0", "OK"), ("ATCRA7E8", "OK"), ("221234", "7E9 05 62 12 34 64 00")])
        client.protocol = 6
        with self.assertRaisesRegex(ValueError, "unexpected ECU"):
            client.read("221234", "7E0", "7E8")
        self.assertTrue(client.closed)

    def test_enhanced_addressing_and_writes_rejected_before_io(self):
        client, received, _ = self.serve([])
        client.protocol = 6
        with self.assertRaises(ValueError):
            client.read("221234")
        with self.assertRaises(ValueError):
            client.read("2E123400", "7E0", "7E8")
        with self.assertRaises(ValueError):
            client.read("010C", "FFF", "7E8")
        for options in ({"transmit_extension": 1}, {"transmit_extension": 1, "receive_extension": 256}, {"transmit_extension": True, "receive_extension": 1}, {"force_flow_control": "yes"}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                client.read("221234", "7E0", "7E8", **options)
        with self.assertRaises(ValueError):
            client.read("010C", force_flow_control=True)
        client.protocol = 7
        with self.assertRaises(ValueError):
            client.read("221234", "18DA10F1", "18DAF110", 1, 1)
        self.assertEqual(received, [])


class GMPidAcquisitionTests(unittest.TestCase):
    serve = ELMClientTests.serve

    def setUp(self):
        from diagnostics.test_gm import XML
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        folder = self.root / "references" / "PcmHammer--PcmHammer"
        files = {"Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml": XML,
                 "Apps/PcmLibrary/Messages/Protocol.Logging.cs": b"test-generated protocol reference"}
        hashes = {}
        for path, payload in files.items():
            target = folder / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(payload)
            hashes[path] = hashlib.sha256(payload).hexdigest()
        (folder / "metadata.json").write_text(json.dumps({"repository": "PcmHammer/PcmHammer", "commit": gm.REVIEWED_COMMIT, "hashes": hashes}))
        self.addCleanup(patch.stopall)
        patch.object(gm, "REVIEWED_SOURCES", hashes).start()
        provenance = {"repository": "PcmHammer/PcmHammer", "commit": gm.REVIEWED_COMMIT,
                      "path": "Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml",
                      "sha256": hashes["Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml"],
                      "protocol_reference": {"sha256": hashes["Apps/PcmLibrary/Messages/Protocol.Logging.cs"]}}
        with sqlite3.connect(self.root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for row in gm.compile_records(XML, provenance):
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], "", json.dumps(row)))
            for os_id, family in (("12593358", "P01"), ("12587603", "P59"), ("1234", "Undefined")):
                row = {"definition": {"controller_family": family, "issues": []}, "key": os_id}
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", ("gm_os_controller_reference", "GM", os_id, "", json.dumps(row)))

    @staticmethod
    def frame(raw):
        return raw + f"{j1850_crc(bytes.fromhex(raw)):02X}"

    def identity_commands(self, raw="6CF0107C0A00C028CE"):
        return [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")] + [("3C0A", self.frame(raw) if raw.startswith("6C") and "\n" not in raw else raw)]

    def test_acquires_os_and_pid_then_restores_standard_protocol(self):
        defaults = ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", "ATTP2")
        responses = self.identity_commands() + [("22000C01", self.frame("6CF01062000C1F40"))]
        responses += [(c, "OK") for c in defaults] + [("0100", "486B104100BE3EB811FA")]
        client, received, errors = self.serve(responses)
        client.protocol = 2
        result = client.read_gm_pid(self.root, "EngineSpeed")
        self.assertEqual(result["status"], "metric_requested")
        self.assertEqual(result["identity_reference"]["os_id"], "12593358")
        self.assertEqual(result["reading"]["decoded"]["value"], 2000)
        self.assertFalse(result["vehicle_verified"])
        self.assertTrue(result["reading"]["crc_checked_by_this_module"])
        self.assertEqual(client.read("0100")["messages"][0]["signal_bytes"], "BE3EB811")
        client.close()
        self.assertEqual(received, [c for c, _ in responses])
        self.assertEqual(errors, [])

    def test_unusable_or_unknown_identity_prevents_metric_request(self):
        good = self.frame("6CF0107C0A00C028CE")
        for reply in ("NO DATA", "6CF0107F3C12", "6CF0107C0AFFFFFFFF", "6CF0107C0A00000000", "6CF0107C0A000004D2", "6CF0107C0A000004D3", good + "\n" + good):
            responses = self.identity_commands(reply)
            client, received, errors = self.serve(responses)
            client.protocol = 2
            result = client.read_gm_pid(self.root, "EngineSpeed")
            self.assertEqual(result["status"], "metric_not_requested")
            self.assertIsNone(result["reading"])
            client.close()
            self.assertEqual(received, [c for c, _ in responses])
            self.assertEqual(errors, [])

    def test_fallback_is_explicit_and_source_filter_must_match(self):
        for fallback, parameter, unit, requested in ((False, "EngineSpeed", None, False), (True, "EngineSpeed", None, True), (True, "ECTSensor", "C", False)):
            responses = self.identity_commands("6CF0107C0AFFFFFFFF")
            if fallback:
                responses += [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
                responses += [("3C0B", self.frame("6CF0107C0B00C01253"))]
            if requested:
                responses += [("22000C01", self.frame("6CF01062000C1F40"))]
            client, received, errors = self.serve(responses)
            client.protocol = 2
            result = client.read_gm_pid(self.root, parameter, unit, fallback)
            self.assertEqual(result["status"], "metric_requested" if requested else "metric_not_requested")
            if fallback:
                self.assertEqual(result["identity_reference"]["os_id_origin"], "source_3C0B_fallback_after_3C0A_FFFFFFFF")
            client.close()
            self.assertEqual(received, [c for c, _ in responses])
            self.assertEqual(errors, [])

    def test_pid_negatives_duplicates_and_missing_are_retained(self):
        good = self.frame("6CF01062000C1F40")
        for reply, status in (("NO DATA", "no_data"), (self.frame("6CF0107F2231"), "negative_response"), (good + "\n" + good, "ambiguous_response"), (self.frame("6CF01062000D64"), "does_not_match_request")):
            responses = self.identity_commands() + [("22000C01", reply)]
            client, received, errors = self.serve(responses)
            client.protocol = 2
            result = client.read_gm_pid(self.root, "EngineSpeed")
            self.assertEqual(result["reading"]["status"], status)
            self.assertIsNone(result["reading"]["decoded"])
            client.close()
            self.assertEqual(errors, [])

    def test_invalid_pid_reply_closes_connection(self):
        for reply in ("6CF01062000C1F4000", self.frame("6CF01162000C1F40"), self.frame("6CF01062000C1F")):
            client, _, errors = self.serve(self.identity_commands() + [("22000C01", reply)])
            client.protocol = 2
            with self.assertRaises(ValueError):
                client.read_gm_pid(self.root, "EngineSpeed")
            self.assertTrue(client.closed)
            self.assertEqual(errors, [])

    def test_preflight_rejects_invalid_sources_and_arguments_without_io(self):
        client, received, _ = self.serve([])
        for protocol in (None, 1, 3, 4, 5, 6, 7, 8, 9):
            client.protocol = protocol
            with self.assertRaisesRegex(ValueError, "requires detected"):
                client.read_gm_pid(self.root, "EngineSpeed")
        client.protocol = 2
        for parameter, unit in (("missing", None), ("ECTSensor", None), ("VehicleSpeedSensor", "mph"), ("EngineSpeed\r04", None)):
            with self.assertRaises(ValueError):
                client.read_gm_pid(self.root, parameter, unit)
        path = self.root / "references/PcmHammer--PcmHammer/Apps/PcmLibrary/Messages/Protocol.Logging.cs"
        path.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "hash requires review"):
            client.read_gm_pid(self.root, "EngineSpeed")
        self.assertEqual(received, [])


class ELMCLITests(unittest.TestCase):
    def run_gm_cli(self, primary, fallback_requested):
        listener = socket.socket()
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(3)
        port = listener.getsockname()[1]
        commands, errors = [], []
        def frame(raw):
            return raw + f"{j1850_crc(bytes.fromhex(raw)):02X}"
        primary_reply = frame(primary) if primary.startswith("6C") else primary
        should_fallback = fallback_requested and primary == "6CF0107C0AFFFFFFFF"
        responses = [(c, "OK") for c in ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", "ATSP0")]
        responses += [("0100", "486B104100BE3EB811FA"), ("ATDPN", "A2")]
        responses += [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
        responses += [("3C0A", primary_reply)]
        if should_fallback:
            responses += [(c, "OK") for c in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH")]
            responses += [("3C0B", frame("6CF0107C0B00C01253"))]
        def run():
            try:
                with listener, listener.accept()[0] as connection:
                    connection.settimeout(3)
                    for expected, reply in responses:
                        command = bytearray()
                        while not command.endswith(b"\r"):
                            part = connection.recv(1)
                            if not part:
                                raise AssertionError("Client stopped before " + expected)
                            command.extend(part)
                        commands.append(command[:-1].decode())
                        if commands[-1] != expected:
                            raise AssertionError((commands[-1], expected))
                        connection.sendall(reply.encode() + b"\r>")
                    if connection.recv(1):
                        raise AssertionError("Unexpected command after final response")
            except Exception as error:
                errors.append(error)
        thread = threading.Thread(target=run)
        thread.start()
        args = [sys.executable, "-m", "diagnostics.elm", "--host", "127.0.0.1", "--port", str(port), "--gm-property", "os_id", "--timeout", "1"]
        if fallback_requested:
            args.append("--gm-os-fallback")
        try:
            result = subprocess.run(args, capture_output=True, text=True, timeout=5)
        finally:
            thread.join(4)
            listener.close()
        self.assertFalse(thread.is_alive())
        self.assertEqual(errors, [])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(commands, [c for c, _ in responses])
        return json.loads(result.stdout)

    def test_actual_tcp_cli_fallback_requires_opt_in_and_primary_sentinel(self):
        for primary, enabled, expected_fallback in [("6CF0107C0AFFFFFFFF", True, True),
                                                     ("6CF0107C0AFFFFFFFF", False, False),
                                                     ("6CF0107C0A00C028CE", True, False),
                                                     ("6CF0107F3C12", True, False),
                                                     ("NO DATA", True, False)]:
            with self.subTest(primary=primary, enabled=enabled):
                result = self.run_gm_cli(primary, enabled)
                if expected_fallback:
                    self.assertEqual(result["fallback_reading"]["decoded"]["value"], 12587603)
                    self.assertEqual(result["fallback_reading"]["decoded"]["property"], "engine_calibration_id")
                else:
                    self.assertIsNone(result["fallback_reading"])

    def test_cli_rejects_gm_can_options_and_misplaced_fallback_before_connecting(self):
        for options in (["--gm-property", "hardware_id", "--gm-os-fallback"],
                        ["--gm-property", "os_id", "--transmit-id", "7E0"],
                        ["--gm-os-fallback"], ["--gm-property", "os_id", "--request", "0100"]):
            result = subprocess.run([sys.executable, "-m", "diagnostics.elm", "--host", "127.0.0.1", "--port", "1"] + options,
                                    capture_output=True, text=True, timeout=5)
            self.assertEqual(result.returncode, 2, result.stderr)
            self.assertIn("error:", result.stderr)
            self.assertNotIn("ConnectionRefusedError", result.stderr)


if __name__ == "__main__":
    unittest.main()
