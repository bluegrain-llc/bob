import copy
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from diagnostics import catalog, commands, mcp, readiness


class ReadinessTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        folder = self.root / "sources" / "Honda-Civic"
        source = {"commands": [{"hdr": "7E0", "rax": "7E8", "cmd": {"22": "1234"},
                                "filter": {"years": [2000]},
                                "signals": [{"id": "TEST", "fmt": {"len": 8, "unit": "celsius"}}]}]}
        payload, license_data = json.dumps(source).encode(), b"Generated test fixture, no external definition data"
        self.meta = {"id": "obdb:Honda-Civic", "dataset": "Honda-Civic", "commit": "0" * 40,
                     "url": "https://example.invalid/test", "license": "CC-BY-SA-4.0",
                     "license_url": "https://example.invalid/test-license",
                     "hashes": {"default.json": hashlib.sha256(payload).hexdigest(), "LICENSE": hashlib.sha256(license_data).hexdigest()}}
        for name, content in (("default.json", payload), ("LICENSE", license_data), ("provenance.json", self.meta)):
            catalog.save(folder / name, content)
        self.definition = catalog.definition_record(self.meta, source, 0, 0)
        self.plan = {"dataset": "Honda-Civic", "year": 2000, "signal_id": "TEST",
                     "command_id": commands.identity(source["commands"][0]), "definition": self.definition,
                     "read_request": {"hex": "221234", "transmit_id": "7E0", "receive_id": "7E8"},
                     "adapter": {"current_tcp_driver_transport_gaps": []},
                     "evidence": {"passing_signal_examples": 2, "nonnull_passing_examples": 1,
                                  "support_reports": [{"status": "supported"}], "observed_receive_ids": ["7E8"]}}
        with sqlite3.connect(self.root / "read-plans.sqlite3") as db:
            db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,plan TEXT)")
            db.execute("INSERT INTO plans VALUES(?,?,?,?,?)", ("Honda-Civic", 2000, "TEST", self.plan["command_id"], json.dumps(self.plan)))

    def test_passed_source_gates_do_not_promote_missing_configuration(self):
        result = readiness.gates(self.plan, self.definition)
        for name in ("source_integrity", "decoder_format", "source_year_claim", "nonnull_compiled_example", "support_reports", "explicit_response_route", "implemented_acquisition"):
            self.assertEqual(result[name], "pass", name)
        self.assertEqual(result["configuration_metric_binding"], "unknown")
        self.assertEqual(result["vehicle_bus_adapter_evidence"], "unknown")
        self.plan["configuration_binding"] = {"catalog_ready": True}
        self.assertEqual(readiness.gates(self.plan, self.definition), result)

    def test_data_preparation_does_not_require_physical_validation_or_current_driver(self):
        result = readiness.gates(self.plan, self.definition)
        result.update(configuration_metric_binding="unknown", vehicle_bus_adapter_evidence="unknown",
                      implemented_acquisition="blocked")
        prepared = readiness.data_preparation(result)
        self.assertTrue(prepared["ready_for_live_validation"])
        self.assertFalse(prepared["physical_validation_required"])
        self.assertEqual(prepared["year_basis"], "explicit_source_year_claim")
        result["source_year_claim"] = "unknown"
        self.assertTrue(readiness.data_preparation(result)["ready_for_live_validation"])
        self.assertEqual(readiness.data_preparation(result)["year_basis"], "recorded_year_nonnull_upstream_example")

    def test_debug_filters_only_hold_back_their_own_year_scope(self):
        for request, year, expected in [
                ({}, 2000, "pass"), ({"dbg": False}, 2000, "pass"),
                ({"dbg": True}, 2000, "unknown"), ({"dbg": "false"}, 2000, "unknown"),
                ({"dbgfilter": {"from": 2027}}, 2026, "pass"),
                ({"dbgfilter": {"from": 2027}}, 2027, "unknown"),
                ({"dbgfilter": {"to": 2009, "from": 2027}}, 2010, "pass"),
                ({"dbgfilter": {"to": 2009, "from": 2027}}, 2009, "unknown"),
                ({"dbgfilter": {"to": 2009, "from": 2027, "years": [2010]}}, 2010, "unknown"),
                ({"dbgfilter": {"years": [2000]}}, 2001, "pass"),
                ({"dbgfilter": {"from": 2000, "to": 2005}}, 2003, "unknown"),
                ({"dbgfilter": {"from": 2000, "to": 2005}}, 2006, "pass"),
                ({"dbgfilter": {}}, 2000, "unknown"),
                ({"dbgfilter": None}, 2000, "unknown"),
                ({"dbgfilter": {"years": [True]}}, 2000, "unknown"),
                ({"dbgfilter": {"unexpected": 2000}}, 2000, "unknown"),
                ({"dbg": True, "dbgfilter": {"from": 2027}}, 2000, "unknown")]:
            with self.subTest(request=request, year=year):
                self.assertEqual(readiness.debug_scope(request, year)["status"], expected)
        self.definition["request"]["dbgfilter"] = {"from": 2027}
        self.assertEqual(readiness.gates(self.plan, self.definition)["source_review_flags"], "pass")
        self.definition["request"]["dbgfilter"] = {"to": 2000}
        self.assertEqual(readiness.gates(self.plan, self.definition)["source_review_flags"], "unknown")

    def test_prepared_data_still_rejects_conflicts_missing_units_and_unsupported_reads(self):
        original = readiness.gates(self.plan, self.definition)
        for name, status in [("source_integrity", "unknown"), ("decoder_format", "blocked"),
                ("source_review_flags", "unknown"), ("quantity_metadata", "unknown"),
                ("nonnull_compiled_example", "unknown"), ("source_year_claim", "blocked"),
                ("support_reports", "blocked"), ("explicit_response_route", "blocked"),
                ("read_request_definition", "blocked")]:
            with self.subTest(gate=name):
                checked = dict(original, **{name: status})
                result = readiness.data_preparation(checked)
                self.assertFalse(result["ready_for_live_validation"])
                self.assertIn(name, result["blocking_or_missing_data_gates"])
        self.definition["signal"]["fmt"].pop("unit")
        self.assertEqual(readiness.gates(self.plan, self.definition)["quantity_metadata"], "unknown")
        self.definition["signal"]["fmt"]["map"] = {"0": "off", "1": "on"}
        self.assertEqual(readiness.gates(self.plan, self.definition)["quantity_metadata"], "pass")

    def test_prepared_year_progress_uses_unique_EPA_inventory_and_keeps_full_coverage_unknown(self):
        with sqlite3.connect(self.root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,definition TEXT)")
            for key, year in [("Honda-Civic", 2000), ("Honda-Civic", 2000), ("Honda-Civic", 2001), ("Other-Car", 2000)]:
                row = {"definition": {"priority_dataset": key, "source_fields": {"year": str(year)}}}
                db.execute("INSERT INTO records VALUES(?,?)", ("us_test_vehicle_configuration", json.dumps(row)))
        report = readiness.build(self.root)
        self.assertEqual(report["data_preparation"]["EPA_listed_years_with_prepared_data"],
                         {"numerator": 1, "denominator": 2, "fraction": 0.5})
        self.assertEqual(report["data_preparation"]["EPA_listed_years_with_prepared_enhanced_data"]["fraction"], 0.5)
        self.assertFalse(report["data_preparation"]["physical_validation_required"])
        self.assertIsNone(report["catalog_ready"]["fraction"])
        row = readiness.query(self.root, "Honda-Civic", 2000)
        self.assertTrue(row["data_preparation"]["ready_for_live_validation"])
        self.assertFalse(row["live_validation"]["required_for_catalog_data_readiness"])
        self.assertIn("references.sqlite3", row["build_inputs"])

    def test_conflicts_null_examples_and_transport_gaps_remain_separate(self):
        self.plan["evidence"]["support_reports"].append({"status": "unsupported"})
        self.plan["evidence"]["nonnull_passing_examples"] = 0
        self.plan["evidence"]["observed_receive_ids"] = ["7E9"]
        self.plan["adapter"]["current_tcp_driver_transport_gaps"] = ["source_specific_adapter_timeout"]
        result = readiness.gates(self.plan, self.definition)
        self.assertEqual(result["support_reports"], "blocked")
        self.assertEqual(result["nonnull_compiled_example"], "unknown")
        self.assertEqual(result["explicit_response_route"], "blocked")
        self.assertEqual(result["implemented_acquisition"], "blocked")
        self.assertEqual(result["decoder_format"], "pass")

    def test_unknown_filters_and_standard_routes_are_not_fitment(self):
        self.definition["request"].pop("filter")
        self.plan["command_id"] = commands.identity(self.definition["request"])
        result = readiness.gates(self.plan, self.definition)
        self.assertEqual(result["source_year_claim"], "unknown")
        self.definition["request"]["filter"] = {"from": 2001}
        self.plan["command_id"] = commands.identity(self.definition["request"])
        self.assertEqual(readiness.gates(self.plan, self.definition)["source_year_claim"], "blocked")
        self.definition["request"]["filter"] = {"from": 2001, "to": 1999}
        self.plan["command_id"] = commands.identity(self.definition["request"])
        self.assertEqual(readiness.gates(self.plan, self.definition)["source_year_claim"], "blocked")
        self.definition["dataset"] = "SAEJ1979"
        self.definition["request"]["cmd"] = {"01": "0C"}
        self.plan["command_id"] = "7DF.010C"
        self.plan["read_request"] = {"hex": "010C", "transmit_id": "7DF", "receive_id": None}
        self.assertEqual(readiness.gates(self.plan, self.definition)["explicit_response_route"], "unknown")

    def test_extra_session_and_extension_requirements_are_not_lost(self):
        for qualification in ({"din": "03"}, {"eax": "01"}):
            with self.subTest(qualification=qualification):
                plan, definition = copy.deepcopy(self.plan), copy.deepcopy(self.definition)
                definition["request"].update(qualification)
                plan["command_id"] = commands.identity(definition["request"])
                if "din" in qualification:
                    with self.assertRaises(ValueError):
                        readiness.gates(plan, definition)
                    continue
                address = commands.capture_addressing(plan["command_id"])
                for field in ("transmit_extension", "receive_extension"):
                    if field in address:
                        plan["read_request"][field] = address[field]
                self.assertEqual(readiness.gates(plan, definition)["implemented_acquisition"], "blocked")

    def test_build_and_stdio_query_keep_unseen_years_unknown(self):
        coverage = {"catalog_ready": {"numerator": 0}}
        catalog.save(self.root / "coverage.json", coverage)
        result = readiness.build(self.root)
        self.assertEqual(result["counts"]["all_read_plan_candidates_checked"], 1)
        self.assertEqual(result["priority_nameplate_years_audited"], 3402)
        self.assertIsNone(result["catalog_ready"]["numerator"])
        self.assertEqual(readiness.query(self.root, "Honda-Civic", 2000)["gate_counts"]["source_year_claim"], {"pass": 1})
        empty = readiness.query(self.root, "Honda-Civic", 2001)
        self.assertEqual(empty["candidate_count"], 0)
        self.assertIsNone(empty["catalog_ready"])
        self.assertIn("no compiled", empty["remaining"][0])
        self.assertIsNone(json.loads((self.root / "coverage.json").read_text())["catalog_ready"]["fraction"])
        current_scope = json.loads((self.root / "coverage.json").read_text())["scope"]
        self.assertNotIn("target_fraction", current_scope)
        self.assertIsNone(current_scope["coverage_strategy"]["percentage_target"])
        self.assertEqual(empty["coverage_strategy"]["mode"], "named_cohorts_and_explicit_deliverables")
        message = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "diagnostic_readiness", "arguments": {"dataset": "Honda-Civic", "year": 2000}}}
        before = readiness.sha(self.root / "readiness.sqlite3")
        messages = [{"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                    {"jsonrpc": "2.0", "method": "notifications/initialized"}, message]
        proc = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(self.root)], input="".join(json.dumps(v)+"\n" for v in messages), text=True, capture_output=True, timeout=10, check=True)
        output = json.loads(proc.stdout.splitlines()[-1])
        value = json.loads(output["result"]["content"][0]["text"])
        self.assertIsNone(value["catalog_ready"])
        self.assertEqual(value["candidate_count"], 1)
        self.assertEqual(before, readiness.sha(self.root / "readiness.sqlite3"))

    def test_changed_source_or_plan_aborts_without_overwriting_prior_audit(self):
        readiness.build(self.root)
        original = readiness.sha(self.root / "readiness.sqlite3")
        path = self.root / "sources/Honda-Civic/default.json"
        path.write_bytes(path.read_bytes()+b" ")
        with self.assertRaisesRegex(ValueError, "integrity"):
            readiness.build(self.root)
        self.assertEqual(original, readiness.sha(self.root / "readiness.sqlite3"))

    def test_compiled_formula_and_route_corruption_fail_closed(self):
        corrupt = copy.deepcopy(self.definition)
        corrupt["signal"]["fmt"]["add"] = 10
        with self.assertRaisesRegex(ValueError, "disagrees"):
            readiness.Sources(self.root).expected(corrupt)
        self.plan["read_request"]["receive_id"] = "7E9"
        with self.assertRaisesRegex(ValueError, "address contract"):
            readiness.gates(self.plan, self.definition)

    def test_query_scope_and_boolean_year_rejected(self):
        for dataset, year in (("Honda-Civic", True), ("Honda-Civic", 1999), ("../x", 2000), ("Honda-Civic", "2000")):
            with self.subTest(dataset=dataset, year=year), self.assertRaises(ValueError):
                mcp.call("diagnostic_readiness", {"dataset": dataset, "year": year}, self.root)


if __name__ == "__main__":
    unittest.main()
