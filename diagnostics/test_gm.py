import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import gm, mcp
from diagnostics.gm_identity import j1850_crc

XML = b'''<Parameters>
<Parameter id="EngineSpeed" pid="000C" storageType="uint16" bitMapped="False">
 <Conversion units="RPM" expression="x/4"/><OS id="all"/>
</Parameter>
<Parameter id="ECTSensor" pid="0005" storageType="uint8" bitMapped="False">
 <Conversion units="C" expression="x-40"/><Conversion units="F" expression="(x-40)*1.8+32"/><OS id="12593358"/>
</Parameter>
<Parameter id="VehicleSpeedSensor" pid="000D" storageType="uint8" bitMapped="False">
 <Conversion units="kph" expression="x"/><Conversion units="mph" expression="x*0.60934"/><OS id="all"/>
</Parameter>
<Parameter id="ACRelayCommand" pid="1100" storageType="uint8" bitMapped="True" bitIndex="3">
 <Conversion units="Boolean" expression="On,Off"/><OS id="all"/>
</Parameter>
<Parameter id="O2LeftUpstream" pid="0014" storageType="uint16" bitMapped="False">
 <Conversion units="Volts" expression="((x - (x % 256)) / 256) * 0.005"/><OS id="all"/>
</Parameter>
<Parameter id="Reciprocal" pid="001F" storageType="uint16" bitMapped="False">
 <Conversion units="test" expression="1/x"/><OS id="all"/>
</Parameter>
</Parameters>'''


class GMTests(unittest.TestCase):
    def catalog(self, root):
        rows = list(gm.compile_records(XML, {"license": "test-generated"}))
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for row in rows:
                raw = json.dumps(row)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], raw, raw))

    def test_vpw_request_and_known_formula_do_not_claim_vehicle_compatibility(self):
        self.assertEqual(gm.request(0x000C)["message_without_crc"], "6C10F022000C01")
        for bad in (-1, 65536, True, "000C"):
            with self.assertRaises(ValueError):
                gm.request(bad)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            result = mcp.call("diagnostic_gm_pid", {"parameter": "EngineSpeed", "os_id": "12593358", "response_without_crc": "6CF01062000C1F40"}, root)
            self.assertEqual(result["decoded"]["value"], 2000)
            self.assertTrue(result["source_os_filter_match"])
            self.assertFalse(result["vehicle_controller_compatibility_established"])
            self.assertFalse(result["crc_checked_by_this_module"])
            self.assertIsNone(result["decoded"]["healthy_assessment"])
            self.assertIsNone(gm.inspect(root, "EngineSpeed")["decoded"])

    def test_pid_header_length_os_and_conversion_must_agree(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            for capture in ("6CF01862000C1F40", "6CF01062000B1F40", "6CF01062000C1F", "6CF01062000C1F4000", "6CF0107F2231"):
                with self.subTest(capture=capture), self.assertRaises(ValueError):
                    gm.inspect(root, "EngineSpeed", response_without_crc=capture)
            with self.assertRaisesRegex(ValueError, "Operating-system"):
                gm.inspect(root, "ECTSensor", os_id="12587603")
            with self.assertRaisesRegex(ValueError, "conversion unit"):
                gm.inspect(root, "ECTSensor", response_without_crc="6CF0106200057D")
            self.assertEqual(gm.inspect(root, "ECTSensor", unit="C", os_id="12593358", response_without_crc="6CF0106200057D")["decoded"]["value"], 85)
            with self.assertRaisesRegex(ValueError, "unit relationship"):
                gm.inspect(root, "VehicleSpeedSensor", unit="mph", response_without_crc="6CF01062000D64")
            self.assertEqual(gm.inspect(root, "VehicleSpeedSensor", unit="kph", response_without_crc="6CF01062000D64")["decoded"]["value"], 100)
            with self.assertRaises(ValueError):
                gm.inspect(root, "missing")

    def test_source_bit_labels_are_data_with_explicit_bit_selection(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            active = gm.inspect(root, "ACRelayCommand", response_without_crc="6CF01062110008")["decoded"]
            inactive = gm.inspect(root, "ACRelayCommand", response_without_crc="6CF01062110004")["decoded"]
            self.assertIs(active["value"], True)
            self.assertEqual(active["source_label"], "On")
            self.assertEqual(active["source_numeric_value"], 8)
            self.assertIs(inactive["value"], False)
            self.assertEqual(inactive["source_label"], "Off")
            self.assertIsNone(active["healthy_assessment"])

    def test_o2_voltage_uses_first_byte_and_requires_both_reply_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            result = gm.inspect(root, "O2LeftUpstream", response_without_crc="6CF0106200146480")
            self.assertEqual(result["decoded"]["value"], 0.5)
            with self.assertRaisesRegex(ValueError, "length"):
                gm.inspect(root, "O2LeftUpstream", response_without_crc="6CF01062001464")

    def test_crc_capture_preserves_reply_status_and_does_not_select_duplicates(self):
        def frame(raw):
            return raw + f"{j1850_crc(bytes.fromhex(raw)):02X}"
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            reply = frame("6CF01062000C1F40")
            result = mcp.call("diagnostic_decode_gm_pid_elm", {"text": "22000C01\r" + reply + ">", "parameter": "EngineSpeed", "os_id": "12593358"}, root)
            self.assertEqual(result["decoded"]["value"], 2000)
            self.assertTrue(result["crc_checked_by_this_module"])
            self.assertFalse(result["vehicle_verified"])
            duplicate = gm.decode_elm_capture(root, reply + "\n" + reply, "EngineSpeed")
            self.assertEqual(duplicate["status"], "ambiguous_response")
            self.assertIsNone(duplicate["decoded"])
            negative = gm.decode_elm_capture(root, frame("6CF0107F2231"), "EngineSpeed")
            self.assertEqual(negative["status"], "negative_response")
            self.assertEqual(negative["capture"]["messages"][0]["negative_response_code"], "31")
            self.assertEqual(gm.decode_elm_capture(root, frame("6CF01062000D64"), "EngineSpeed")["status"], "does_not_match_request")
            self.assertEqual(gm.decode_elm_capture(root, "NO DATA", "EngineSpeed")["status"], "no_data")
            self.assertFalse(gm.decode_elm_capture(root, "", "EngineSpeed")["crc_checked_by_this_module"])
            singular = gm.decode_elm_capture(root, frame("6CF01062001F0000"), "Reciprocal")
            self.assertEqual(singular["status"], "positive_response")
            self.assertIsNone(singular["decoded"])
            self.assertEqual(singular["capture"]["messages"][0]["raw_value"], 0)
            self.assertEqual(singular["conversion_issue"], "Conversion arithmetic failed")
            for raw in ("6CF01162000C1F40", "6CF01062000C1F", "6CF01062000C1F4000", "6CF0107F22", "6CF0107F223100"):
                with self.subTest(raw=raw), self.assertRaises(ValueError):
                    gm.decode_elm_capture(root, frame(raw), "EngineSpeed")
            for text in (reply[:-2] + "00", "22000C01\n" * 20000):
                with self.assertRaises(ValueError):
                    gm.decode_elm_capture(root, text, "EngineSpeed")
            with self.assertRaisesRegex(ValueError, "conversion unit"):
                gm.decode_elm_capture(root, "NO DATA", "ECTSensor")
            with self.assertRaisesRegex(ValueError, "unit relationship"):
                gm.decode_elm_capture(root, "NO DATA", "VehicleSpeedSensor", "mph")

    def test_pid_capture_stdio_tool_roundtrip(self):
        import subprocess
        import sys
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            raw = "6CF01062000C1F40"
            messages = [{"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "diagnostic_decode_gm_pid_elm", "arguments": {"text": raw + f"{j1850_crc(bytes.fromhex(raw)):02X}", "parameter": "EngineSpeed"}}}]
            process = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)], input="".join(json.dumps(m) + "\n" for m in messages), capture_output=True, text=True, timeout=5, check=True)
            results = [json.loads(line) for line in process.stdout.splitlines()]
            self.assertTrue(any(t["name"] == "diagnostic_decode_gm_pid_elm" for t in results[1]["result"]["tools"]))
            decoded = json.loads(results[2]["result"]["content"][0]["text"])
            self.assertEqual(decoded["decoded"]["value"], 2000)


if __name__ == "__main__":
    unittest.main()
