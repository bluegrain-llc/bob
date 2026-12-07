from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from diagnostics import applicability, ford, mcp


class FordMonitorTests(unittest.TestCase):
    def database(self, root):
        with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?,?)", [(r["kind"], r["scope"], r["key"], json.dumps(r)) for r in ford.compile_records()])

    def test_old_and_replacement_EGR_encodings_diverge_at_signed_boundaries(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            values = [0, 32767, 32768, 65535]
            old = ford.inspect(root, 2000, "j1850_tid_cid", "4a", "30", values)
            new = ford.inspect(root, 2000, "j1850_tid_cid", "49", "30", values)
            self.assertEqual([v["raw"] for v in old["decoded_values"]], [0, 32767, -32768, -1])
            self.assertAlmostEqual(old["decoded_values"][-1]["value"], -0.0078)
            self.assertEqual(new["decoded_values"][2]["value"], 0)
            self.assertAlmostEqual(new["decoded_values"][-1]["value"], 255.5826)
            self.assertFalse(old["test_completion_established"])
            self.assertFalse(old["limit_comparison_performed"])
            self.assertFalse(old["vehicle_engine_ECU_binding_verified"])
            self.assertIn("2007", old["source"]["provenance"]["revision_note"])
            self.assertEqual(old["source"]["definition"]["year"], 2000)

    def test_numeric_voltage_current_time_keep_caller_order_and_no_fault_verdict(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            volts = ford.inspect(root, 2004, "j1850_tid_cid", "03", "02", [512, 1024])
            self.assertAlmostEqual(volts["decoded_values"][0]["value"], 0.50176)
            self.assertEqual([r["supplied_raw_unsigned"] for r in volts["decoded_values"]], [512, 1024])
            current = ford.inspect(root, 2004, "j1850_tid_cid", "04", "11", [256])
            self.assertAlmostEqual(current["decoded_values"][0]["value"], 0.999936)
            self.assertEqual(current["source"]["definition"]["source_limit_roles"], ["maximum", "minimum"])
            seconds = ford.inspect(root, 2004, "j1850_tid_cid", "31", "00", [8])
            self.assertEqual(seconds["decoded_values"][0]["value"], 1)
            self.assertIsNone(seconds["decoded_values"][0]["healthy_assessment"])
            self.assertIsNone(seconds["source"]["definition"]["read_request"])

    def test_CAN_namespace_and_source_contradictions_do_not_inherit_J1850_factors(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            for layout, a, b, reason in [("can_mid_tid", "02", "01", "CAN"),
                                          ("j1850_tid_cid", "43", "11", "TID 45"),
                                          ("j1850_tid_cid", "4B", "30", "fractional")]:
                item = ford.inspect(root, 2004, layout, a, b)
                self.assertIn(reason, item["source"]["definition"]["decoder_issue"])
                self.assertIsNone(item["decoded_values"])
                with self.assertRaisesRegex(ValueError, "unresolved"):
                    ford.inspect(root, 2004, layout, a, b, [512])
            with self.assertRaisesRegex(ValueError, "No unique"):
                ford.inspect(root, 2004, "j1850_tid_cid", "02", "01", [512])

    def test_raw_types_bounds_and_unreviewed_years_are_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            for raw in ([True], [1.0], [-1], [65536], [], [0] * 33, "512"):
                with self.subTest(raw=raw), self.assertRaises(ValueError):
                    ford.inspect(root, 2004, "j1850_tid_cid", "03", "02", raw)
            for args in [(2005, "j1850_tid_cid", "03", "02"), (True, "j1850_tid_cid", "03", "02"),
                         (2004, "unknown", "03", "02"), (2004, "j1850_tid_cid", "03;04", "02")]:
                with self.assertRaises(ValueError):
                    ford.inspect(root, *args, raw_values=[512])

    def test_context_keeps_exact_year_engine_and_PZEV_qualifiers(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            focus = applicability.context(root, "Ford-Focus", 2004)
            facts = focus["manufacturer_monitor_references"]
            self.assertEqual(len(facts), 1)
            self.assertEqual(facts[0]["definition"]["engine_displacement_l"], 2.3)
            self.assertIn("PZEV", facts[0]["definition"]["engine_qualifier"])
            self.assertFalse(focus["catalog_ready"])
            self.assertEqual(focus["metric_configuration_binding"], "not_established")
            ranger = applicability.context(root, "Ford-Ranger", 2004)
            self.assertEqual(len(ranger["manufacturer_monitor_references"]), 2)
            self.assertEqual(applicability.context(root, "Ford-Focus", 2005)["manufacturer_monitor_references"], [])
            self.assertEqual(applicability.context(root, "Ford-F-150", 2004)["manufacturer_monitor_references"], [])

    def test_stdio_AI_tool_converts_reviewed_values_without_connecting(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            params = {"year": 2000, "layout": "j1850_tid_cid", "id_a": "4A", "id_b": "30", "raw_values": [65535]}
            messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "diagnostic_ford_monitor_values", "arguments": params}}]
            process = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)],
                                     input="".join(json.dumps(r) + "\n" for r in messages), text=True, capture_output=True, timeout=5, check=True)
            replies = [json.loads(line) for line in process.stdout.splitlines()]
            self.assertFalse(replies[1]["result"]["isError"])
            decoded = json.loads(replies[1]["result"]["content"][0]["text"])
            self.assertAlmostEqual(decoded["decoded_values"][0]["value"], -0.0078)
            self.assertFalse(decoded["wire_format_parsed"])
            self.assertFalse(decoded["live_vehicle_connection"])
            self.assertEqual(process.stderr, "")
            with self.assertRaises(ValueError):
                mcp.call("diagnostic_ford_monitor_values", dict(params, raw_values=[True]), root)


if __name__ == "__main__":
    unittest.main()
