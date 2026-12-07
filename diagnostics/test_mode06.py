from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, mode06


class CANMonitorTests(unittest.TestCase):
    def database(self, root):
        definitions = {"0A": {"factor": .122, "unit": "millivolt"}, "0B": {"factor": .001, "unit": "volt"},
                       "10": {"factor": 1, "unit": "millisecond"}, "24": {"factor": 1, "unit": "count"},
                       "16": {"factor": .1, "offset": -40, "unit": "celsius"},
                       "8B": {"factor": .001, "signed": True, "unit": "volt"},
                       "39": {"factor": .01, "offset": -327.68, "unit": "percent"},
                       "20": {"factor": .00390625, "decoder_issue": "Pinned sources disagree"},
                       "2E": {"kind": "boolean_0_or_1", "unit": "boolean"}}
        with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
            db.execute("CREATE TABLE records(kind TEXT,key TEXT,definition TEXT)")
            for key, value in definitions.items():
                definition = {"kind": "numeric", "factor": 1, "offset": 0, "signed": False, "decoder_issue": None, **value}
                row = {"kind": "obd_monitor_unit_reference", "key": key, "definition": definition, "provenance": {"license": "test-generated"}}
                db.execute("INSERT INTO records VALUES(?,?,?)", (row["kind"], key, json.dumps(row)))

    def test_upstream_three_record_bytes_use_46_and_preserve_coefficient_precision(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            # Published upstream software vector's body, with the actual Mode 06
            # response service. Its rounded 365 mV expectation is not exact.
            body = "01010A0BB00BB00BB00105100048000000640185240096004BFFFF"
            result = mode06.decode_payload(root, "46" + body, 6, 1)
            a, b, c = result["records"]
            self.assertAlmostEqual(a["decoded"]["test_value"], 365.024)
            self.assertEqual(b["decoded"], {"test_value": 72, "minimum": 0, "maximum": 100})
            self.assertEqual(c["decoded"], {"test_value": 150, "minimum": 75, "maximum": 65535})
            self.assertTrue(a["numeric_within_reported_limits"])
            self.assertFalse(result["test_completion_established"])
            self.assertIsNone(result["healthy_assessment"])
            for payload in ("41" + body, "46" + body + "ABCDEF", "46" + body[:-2]):
                with self.assertRaises(ValueError):
                    mode06.decode_payload(root, payload, 6)

    def test_signed_and_offset_values_use_per_record_unit_ID(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = mode06.decode_payload(root, "4601018BFFFF80007FFF010216000000000FFF01033980000000FFFF", 6)
            signed, temperature, percent = result["records"]
            self.assertAlmostEqual(signed["decoded"]["test_value"], -.001)
            self.assertAlmostEqual(signed["decoded"]["minimum"], -32.768)
            self.assertEqual(temperature["decoded"]["test_value"], -40)
            self.assertEqual(percent["decoded"]["test_value"], 0)
            self.assertEqual(percent["unit"], "percent")
            self.assertAlmostEqual(percent["decoded"]["maximum"], 327.67)

    def test_unknown_conflicting_units_and_duplicate_keys_are_preserved(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = mode06.decode_payload(root, "4601802400030000000A01802400040000000A0181F000030000000A01822000010000000A", 7)
            a, b, unknown, conflict = result["records"]
            self.assertTrue(result["duplicate_record_keys_present"])
            self.assertTrue(a["duplicate_record_key"])
            self.assertTrue(b["duplicate_record_key"])
            self.assertEqual([a["decoded"]["test_value"], b["decoded"]["test_value"]], [3, 4])
            self.assertEqual(unknown["status"], "unknown_unit")
            self.assertEqual(unknown["raw_unsigned"]["test_value"], 3)
            self.assertIsNone(unknown["decoded"])
            self.assertEqual(conflict["status"], "unresolved_source_conversion")
            self.assertIsNone(conflict["numeric_within_reported_limits"])

    def test_boolean_invalid_ranges_and_zero_values_do_not_establish_completion(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = mode06.decode_payload(root, "4601012E00010000000101022E0003000000010103240007000A0005010424000000000000", 6)
            boolean, unresolved, inverted, zero = result["records"]
            self.assertTrue(boolean["decoded"]["test_value"])
            self.assertIsNone(boolean["numeric_within_reported_limits"])
            self.assertEqual(unresolved["status"], "unresolved_boolean_encoding")
            self.assertEqual(inverted["status"], "inverted_reported_limits")
            self.assertIsNone(inverted["numeric_within_reported_limits"])
            self.assertTrue(zero["numeric_within_reported_limits"])
            self.assertFalse(result["test_completion_established"])

    def test_availability_namespace_reserved_high_bit_and_negative_reply(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)  # Bitmap/negative replies need no unit database.
            result = mode06.decode_payload(root, "4600800000012000000001", 6)
            self.assertEqual(result["records"][0]["supported_mids"], ["01", "20"])
            self.assertEqual(result["records"][1]["supported_mids"], ["40"])
            high = mode06.decode_payload(root, "46E000000003", 9, 0xE0)["records"][0]
            self.assertEqual(high["supported_mids"], ["FF"])
            self.assertEqual(high["reserved_out_of_byte_bits"], ["100"])
            negative = mode06.decode_payload(root, "7F0678", 6)
            self.assertEqual(negative["negative_response_code"], "78")
            self.assertEqual(negative["status"], "negative_response")
            self.assertEqual(negative["records"], [])
            for payload in ("46", "46008000", "7F067800", "460080000001"):
                with self.assertRaises(ValueError):
                    mode06.decode_payload(root, payload, 6, 0x20)
            self.database(root)
            with self.assertRaisesRegex(ValueError, "separate"):
                mode06.decode_payload(root, "460080000001010124000100000002", 6)

    def test_ELM_interleaved_ECUs_keep_results_incomplete_and_mismatch_separate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            capture = "7E8 10 0A 46 01 01 0B 01 F4\n7E9 10 0A 46 01 01 0B 03 E8\n7E8 21 00 00 03 E8 00 00 00\n7E9 21 00 00 07 D0 00 00 00"
            result = mode06.decode_input(root, 6, text=capture, requested_mid=1)
            self.assertEqual([r["ecu"] for r in result["ecu_responses"]], ["7E8", "7E9"])
            self.assertEqual([r["monitor_response"]["records"][0]["decoded"]["test_value"] for r in result["ecu_responses"]], [.5, 1])
            missing = mode06.decode_input(root, 6, text=capture.splitlines()[0], requested_mid=1)
            self.assertFalse(missing["capture_complete"])
            self.assertEqual(missing["ecu_responses"], [])
            wrong = mode06.decode_input(root, 6, text=capture, requested_mid=2)
            self.assertTrue(all(r["status"] == "does_not_match_request" and r["monitor_response"] is None for r in wrong["ecu_responses"]))
            no_data = mode06.decode_input(root, 6, text="NO DATA", requested_mid=1)
            self.assertEqual(no_data["ecu_responses"], [])

    def test_extended_CAN_addressing_is_removed_before_monitor_record_parsing(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            capture = "7E8 F1 10 0A 46 01 01 0B 01\n7E8 F1 21 F4 00 00 03 E8 00"
            result = mode06.decode_input(root, 6, text=capture, requested_mid=1, receive_extension=0xF1)
            self.assertEqual(result["ecu_responses"][0]["monitor_response"]["records"][0]["decoded"]["test_value"], .5)
            with self.assertRaises(ValueError):
                mode06.decode_input(root, 6, text=capture, requested_mid=1, receive_extension=0xF0)

    def test_contract_rejects_legacy_framing_ambiguous_inputs_and_unbounded_data(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for args in ({"protocol": 2, "payload": "460000000000"}, {"protocol": 6},
                         {"protocol": 6, "payload": "46", "text": "NO DATA"},
                         {"protocol": 6, "payload": "460000000000", "receive_extension": 0xF1},
                         {"protocol": True, "payload": "46"},
                         {"protocol": 6, "payload": "46" + "00" * 4095},
                         {"protocol": 6, "payload": "4600", "requested_mid": True}):
                with self.subTest(args=str(args)[:100]), self.assertRaises(ValueError):
                    mode06.decode_input(root, **args)

    def test_literal_unit_parser_does_not_execute_source_code(self):
        units = mode06.parse_units(b'raise RuntimeError("must not execute")\nUAS_IDS={0x16:UAS(False,0.1,Unit.celsius,offset=-40),0x2E:lambda _bytes:any([bool(x) for x in _bytes])}')
        self.assertEqual(units[0x16]["offset"], -40)
        self.assertEqual(units[0x2E]["kind"], "boolean_0_or_1")
        with self.assertRaises(ValueError):
            mode06.parse_units(b'UAS_IDS={1:UAS(False,__import__("os").getpid(),Unit.volt)}')
        with self.assertRaises(ValueError):
            mode06.parse_units(b'UAS_IDS={1:UAS(False,1,Unit.volt),1:UAS(False,1,Unit.volt)}')

    def test_source_compilation_keeps_scale_conflict_and_checks_reviewed_hashes(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            py = b'UAS_IDS={0x20:UAS(False,0.00390625,Unit.ratio)}'
            sc = b'''def _unit_and_scaling_fields(name):
 return [(ScalingField(name,0,scaling=0.0039062,fmt="H"),lambda pkt:pkt.unit_and_scaling_id==0x20)]
class OBD_MIDXX:
 standardized_test_ids={1:"test"}
class OBD_S06_PR_Record:
 on_board_monitoring_ids={1:"monitor"}
'''
            hashes = {}
            for repo, path, payload in [(mode06.PY_REPO, mode06.UNIT_PATH, py), (mode06.SCAPY_REPO, mode06.SCAPY_PATH, sc)]:
                folder = root / "references" / repo.replace("/", "--")
                hashes[path] = hashlib.sha256(payload).hexdigest()
                catalog.save(folder / path, payload)
                catalog.save(folder / "metadata.json", {"repository": repo, "commit": "a" * 40, "hashes": {path: hashes[path]}})
            with patch.object(mode06, "REVIEWED", hashes):
                rows = mode06.compile_records(root)
                self.assertIn("disagree", rows[0]["definition"]["decoder_issue"])
                (root / "references" / mode06.PY_REPO.replace("/", "--") / mode06.UNIT_PATH).write_bytes(py + b"\n")
                with self.assertRaisesRegex(ValueError, "integrity"):
                    mode06.compile_records(root)

    def test_stdio_AI_decoder_reads_unit_catalog_and_rejects_legacy_protocol(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "diagnostic_decode_can_monitor", "arguments": {"protocol": 6, "payload": "4601010B01F4000003E8"}}},
                        {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "diagnostic_decode_can_monitor", "arguments": {"protocol": 2, "payload": "4601010B01F4000003E8"}}}]
            process = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)], input="".join(json.dumps(v) + "\n" for v in messages),
                                     text=True, capture_output=True, check=True, timeout=5)
            out = [json.loads(line) for line in process.stdout.splitlines()]
            self.assertFalse(out[1]["result"]["isError"])
            self.assertEqual(json.loads(out[1]["result"]["content"][0]["text"])["records"][0]["decoded"]["test_value"], .5)
            self.assertTrue(out[2]["result"]["isError"])
            self.assertEqual(process.stderr, "")


if __name__ == "__main__":
    unittest.main()
