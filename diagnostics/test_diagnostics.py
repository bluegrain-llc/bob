import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import analysis, catalog, decode, fleet, mcp, references, vehicle_info


class DecoderTests(unittest.TestCase):
    def test_known_payloads_and_header_boundary(self):
        rpm = {"id": "RPM", "fmt": {"len": 16, "div": 4, "unit": "rpm"}}
        self.assertEqual(decode.decode_signal(rpm, "1AF8")["value"], 1726)
        coolant = {"fmt": {"len": 8, "add": -40}}
        self.assertEqual(decode.decode_signal(coolant, "7B")["value"], 83)
        camry = {"id": "CAMRY_ATF_T_PAN", "fmt": {"len": 16, "div": 256, "add": -40, "min": -40, "max": 215, "unit": "celsius"}}
        self.assertEqual(decode.decode_signal(camry, "6400")["value"], 60)
        self.assertIsNone(decode.decode_signal(camry, "6400")["healthy_assessment"])

    def test_bits_signed_little_endian_and_null(self):
        self.assertEqual(decode.decode_signal({"fmt": {"len": 4, "bix": 4}}, "A5")["raw"], 5)
        self.assertEqual(decode.decode_signal({"fmt": {"len": 16, "sign": True}}, "FFFE")["value"], -2)
        self.assertEqual(decode.decode_signal({"fmt": {"len": 16, "blsb": True}}, "3412")["raw"], 0x1234)
        result = decode.decode_signal({"fmt": {"len": 8, "nullmax": 255}}, "FF")
        self.assertIsNone(result["value"])
        self.assertEqual(result["status"], "source_null")

    def test_bad_formats_fail_instead_of_guessing(self):
        for fmt in ({"len": 16}, {"len": 0}, {"len": 1, "div": 0}, {"len": 8, "unknown": 1}, {"len": 4, "blsb": True}, {"len": 8, "add": float("nan")}):
            with self.subTest(fmt=fmt), self.assertRaises(ValueError):
                decode.decode_signal({"fmt": fmt}, "00")

    def test_dtc_and_supported_bitmap(self):
        self.assertEqual(decode.decode_dtc_bytes("0133 C123 0000")["codes"], ["P0133", "U0123"])
        self.assertEqual(decode.supported_pids(0, "80000001"), ["01", "20"])
        with self.assertRaises(ValueError):
            decode.decode_dtc_bytes("01")
        with self.assertRaises(ValueError):
            decode.supported_pids(1, "80000000")


class AnalysisTests(unittest.TestCase):
    def test_battery_context_and_no_health_claim(self):
        result = analysis.battery_summary([3.9, 3.91, 3.88], [25, 27], 400, -50)
        self.assertAlmostEqual(result["cell_spread_mv"], 30)
        self.assertEqual(result["signed_pack_power_kw"], -20)
        self.assertEqual(result["temperatures_c"]["spread"], 2)
        self.assertEqual(result["min_cell_indices"], [2])
        self.assertIsNone(result["health_verdict"])
        for cells in ([], [float("nan")], [True], [-1]):
            with self.assertRaises(ValueError):
                analysis.battery_summary(cells)

    def test_energy_signed_trapezoid_excludes_gaps(self):
        result = analysis.energy_summary([{"seconds": 0, "power_kw": 10}, {"seconds": 60, "power_kw": 20}, {"seconds": 120, "power_kw": -20}, {"seconds": 300, "power_kw": 100}])
        self.assertAlmostEqual(result["signed_net_energy_kwh"], 0.25)
        self.assertEqual(result["covered_seconds"], 120)
        self.assertEqual(len(result["gaps"]), 1)
        self.assertIsNone(result["capacity_or_soh_estimate"])
        with self.assertRaises(ValueError):
            analysis.energy_summary([{"seconds": 0, "power_kw": 1}, {"seconds": 0, "power_kw": 1}])

    def test_dtc_change_is_not_repair_verification(self):
        result = analysis.compare_dtcs(["P0300", "P0420"], ["P0300", "P0100"])
        self.assertEqual(result["new"], ["P0100"])
        self.assertEqual(result["no_longer_reported"], ["P0420"])
        self.assertFalse(result["repair_verified"])

    def test_firmware_file_identity_does_not_claim_flash_support(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "test.bin"
            path.write_bytes(b"test firmware")
            result = analysis.inspect_firmware(path)
        self.assertEqual(result["sha256"], hashlib.sha256(b"test firmware").hexdigest())
        self.assertFalse(result["programming_supported"])


class CatalogTests(unittest.TestCase):
    def test_epa_inventory_retains_older_variants_without_claiming_obd_support(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / "references" / "fueleconomy.gov"
            payload = b"id,year,make,model,baseModel,cylinders,displ,trany\n1,2000,Buick,LeSabre,LeSabre,6,3.8,Automatic 4-spd\n2,1999,Buick,LeSabre,LeSabre,6,3.8,Automatic 4-spd\n3,2000,Unselected,Example,Example,4,2.0,Manual\n"
            catalog.save(folder / "vehicles.csv", payload)
            catalog.save(folder / "snapshot.json", {"id": "doe-epa-fuel-economy", "url": fleet.URL, "retrieved_at": "test", "reuse": "test-generated", "hashes": {"vehicles.csv": hashlib.sha256(payload).hexdigest()}})
            rows = list(fleet.records(root))
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["definition"]["priority_dataset"], "Buick-LeSabre")
            self.assertEqual(rows[0]["definition"]["source_fields"]["year"], "2000")
            self.assertFalse(rows[0]["vehicle_verified"])
            self.assertNotIn("request", rows[0]["definition"])
            self.assertEqual(fleet.inventory(root)["listed_nameplate_years"], 1)
            report = json.loads((root / "fleet-inventory.json").read_text())
            self.assertEqual(report["datasets"]["Buick-LeSabre"]["years_without_replayed_metric_candidates"], [2000])
            (folder / "vehicles.csv").write_bytes(payload + b"changed")
            with self.assertRaisesRegex(ValueError, "integrity"):
                list(fleet.records(root))

    def make_snapshot(self, root):
        folder = root / "sources" / "Honda-Civic"
        folder.mkdir(parents=True)
        source = {"commands": [{"hdr": "7E0", "rax": "7E8", "cmd": {"22": "1234"}, "dbg": True, "filter": {"from": 2018}, "signals": [{"id": "TEST_TEMP", "name": "Test temperature", "fmt": {"len": 8, "add": -40, "unit": "celsius"}}]}], "synthetics": [{"id": "TEST_DERIVED", "equation": "NOT_EXECUTED"}]}
        content = json.dumps(source).encode()
        license_data = b"Test fixture generated by this test, no external source data"
        (folder / "default.json").write_bytes(content)
        (folder / "LICENSE").write_bytes(license_data)
        meta = {"id": "fixture", "dataset": "Honda-Civic", "provider": "fixture", "commit": "0" * 40, "url": "https://example.invalid/fixture", "license": "test-fixture", "license_url": "https://example.invalid/license", "signals": 1, "hashes": {"default.json": hashlib.sha256(content).hexdigest(), "LICENSE": hashlib.sha256(license_data).hexdigest()}}
        catalog.save(folder / "provenance.json", meta)
        return folder

    def test_build_query_and_coverage_do_not_infer_year_support(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_snapshot(root)
            result = catalog.build(root)
            self.assertEqual(result["definition_records"], 1)
            self.assertIsNone(result["catalog_ready"]["numerator"])
            self.assertEqual(result["catalog_ready"]["status"], "not_audited")
            item = catalog.search(root, "temperature", "Honda-Civic")[0]
            self.assertTrue(item["request"]["dbg"])
            self.assertEqual(item["request"]["filter"], {"from": 2018})
            self.assertIsNone(item["healthy_reference"])
            self.assertEqual(catalog.search(root, "%"), [])
            with self.assertRaises(ValueError):
                catalog.search(root, "temperature", limit=True)

    def test_corrupt_snapshot_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = self.make_snapshot(root)
            (folder / "default.json").write_text("{}")
            with self.assertRaisesRegex(ValueError, "integrity"):
                catalog.build(root)

    def test_dbc_index_preserves_mux_and_bit_order(self):
        text = 'BO_ 123 MSG: 8 ECU\n SG_ Speed : 0|16@1+ (0.01,0) [0|655] "km/h" APP\n SG_ Mode M : 23|2@0+ (1,0) [0|3] "" APP\n SG_ Invalid : something unknown\n'
        messages, rejected = references.parse_dbc(text)
        self.assertEqual(messages[0]["can_id"], 123)
        self.assertEqual(messages[0]["signals"][0]["byte_order"], "little")
        self.assertEqual(messages[0]["signals"][1]["multiplexer"], "M")
        self.assertEqual(rejected, [4])


class IntegrationTests(unittest.TestCase):
    def test_nhtsa_url_and_raw_errors_are_retained(self):
        with patch.object(vehicle_info, "download", return_value=b'{"Results":[{"ErrorCode":"6","Make":"BMW"}]}') as get:
            result = vehicle_info.lookup("vin", vin="5UXWX7C5*BA", year=2011)
        self.assertIn("%2A", get.call_args.args[0])
        self.assertIn("modelyear=2011", result["source_url"])
        self.assertEqual(result["data"]["Results"][0]["ErrorCode"], "6")
        with self.assertRaises(ValueError):
            vehicle_info.lookup("vin", vin="INVALID", year=1999)

    def test_mcp_stdio_roundtrip_and_offline_boundary(self):
        messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                    {"jsonrpc": "2.0", "method": "notifications/initialized"},
                    {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
                    {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "diagnostic_battery_summary", "arguments": {"cell_voltages": [3.8, 3.9]}}},
                    {"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "vehicle_reference_lookup", "arguments": {"kind": "recalls", "year": 2000}}},
                    {"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "diagnostic_supported_pids", "arguments": {"base": True, "payload": "00000000"}}},
                    {"jsonrpc": "2.0", "id": 6, "method": "tools/call", "params": {"name": "diagnostic_decode_gm_elm", "arguments": {"text": "6CF0107C0A00C028CE8F"}}},
                    {"jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": {"name": "diagnostic_decode_gm_elm", "arguments": {"text": "6CF0107C0A00C028CE8E"}}}]
        process = subprocess.run([sys.executable, "-m", "diagnostics.mcp"], input="".join(json.dumps(x) + "\n" for x in messages), capture_output=True, text=True, timeout=10, check=True)
        result = [json.loads(line) for line in process.stdout.splitlines()]
        self.assertEqual(len(result), 7)
        self.assertFalse(any(t["name"] == "vehicle_reference_lookup" for t in result[1]["result"]["tools"]))
        self.assertFalse(result[2]["result"]["isError"])
        self.assertTrue(result[3]["result"]["isError"])
        self.assertTrue(result[4]["result"]["isError"])
        self.assertTrue(any(t["name"] == "diagnostic_decode_gm_elm" for t in result[1]["result"]["tools"]))
        decoded = json.loads(result[5]["result"]["content"][0]["text"])
        self.assertEqual(decoded["decoded"]["value"], 12593358)
        self.assertTrue(decoded["decoded"]["crc_checked_here"])
        self.assertFalse(decoded["physical_adapter_verified"])
        self.assertTrue(result[6]["result"]["isError"])
        self.assertEqual(process.stderr, "")

    def test_registry_and_scope_are_explicit(self):
        entries = json.loads((catalog.PACKAGE / "sources.json").read_text())["sources"]
        self.assertEqual(len({e["id"] for e in entries}), len(entries))
        for entry in entries:
            for key in ("url", "scope", "information_types", "extraction_method", "reuse", "status", "limitations"):
                self.assertTrue(entry[key], (entry["id"], key))
        self.assertEqual(catalog.scope()["region"], "US")
        self.assertEqual(catalog.scope()["model_year_from"], 2000)


if __name__ == "__main__":
    unittest.main()
