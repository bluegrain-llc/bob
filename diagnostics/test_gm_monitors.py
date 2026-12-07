import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, catalog, gm_monitors as gm, mcp


def generated_evidence(root):
    """Use reviewed fact data with an explicitly generated PDF placeholder in CI."""
    review = json.loads((catalog.PACKAGE / "gm-class2-monitor-reviews.json").read_bytes())
    payload = b"Generated GM monitor evidence placeholder; not a manufacturer PDF or vehicle capture."
    review["document"]["sha256"] = hashlib.sha256(payload).hexdigest()
    catalog.save(root / gm.FOLDER / review["document"]["file"], payload)
    path = root / "generated-gm-review.json"
    catalog.save(path, review)
    return path


class GMMonitorTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.patcher = patch.object(gm, "REVIEWS", generated_evidence(self.root))
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def inspect(self, cid="0A", **params):
        defaults = {"year": 2005, "tid": "0A", "cid": cid, "layout": gm.LAYOUT,
                    "model_label": "Chevrolet Colorado", "engine_liters": 2.8, "vin_engine_code": "8"}
        return gm.inspect(self.root, **dict(defaults, **params))["results"][0]

    def interpretation(self, cid="0A", **params):
        return self.inspect(cid, **params)["interpretation"]

    def test_all_group_thresholds_and_both_DTC_states_at_each_boundary(self):
        cases = [("Chevrolet Colorado", 2.8, "8", None, 161, 115),
                 ("GMC Canyon", 3.5, "6", None, 161, 115),
                 ("Hummer H3", 3.5, "6", None, 140, 89),
                 ("Chevrolet Trailblazer", 4.2, "S", None, 166, 89),
                 ("GMC Envoy", 4.2, "S", None, 166, 89),
                 ("Buick Rainier", 4.2, "S", None, 166, 89),
                 ("Saab 9.7", 4.2, "S", None, 166, 89),
                 ("Isuzu Ascender", 4.2, "S", None, 166, 89),
                 ("Chevrolet Malibu", 2.2, "F", None, 102, 89),
                 ("Chevrolet Cobalt", 2.0, "P", "SS", 128, 84),
                 ("Saturn ION", 2.0, "P", "Redline", 128, 84)]
        for model, liters, vin, variant, inactive, active in cases:
            for year in (2005, 2006):
                for state, threshold in ((False, inactive), (True, active)):
                    for value in (threshold - 1, threshold, threshold + 1):
                        with self.subTest(model=model, year=year, state=state, value=value):
                            item = self.interpretation(year=year, model_label=model, engine_liters=liters,
                                vin_engine_code=vin, variant=variant, raw_limit=0, raw_value=value,
                                p0450_currently_active=state)
                            self.assertEqual(item["replacement_threshold"]["raw"], threshold)
                            self.assertEqual(item["candidate_comparison"], "within_source_upper_bound" if value <= threshold else "exceeds_source_upper_bound")
        # Printed source decimal and raw are separate facts, not rounded scaling.
        threshold = self.interpretation(model_label="Chevrolet Cobalt", engine_liters=2.0,
            vin_engine_code="P", variant="SS", raw_limit=0, p0450_currently_active=True)["replacement_threshold"]
        self.assertEqual(threshold["printed"], "0.3302")
        self.assertNotIn("scale", threshold)

    def test_missing_DTC_status_and_nonzero_limit_never_select_replacements(self):
        for cid in ("0A", "0B"):
            self.assertEqual(self.interpretation(cid, raw_limit=0)["status"], "missing_P0450_current_active_status")
            self.assertEqual(self.interpretation(cid, p0450_currently_active=False)["status"], "missing_raw_limit")
            item = self.interpretation(cid, raw_limit=1, raw_value=65535, p0450_currently_active=False)
            self.assertEqual(item["status"], "source_trigger_not_met")
            self.assertIsNone(item["candidate_comparison"])
        for state, raw, printed in ((False, 186, "0.7299"), (True, 102, "0.4000")):
            for value in (raw - 1, raw, raw + 1):
                item = self.interpretation("0B", raw_limit=0, raw_value=value, p0450_currently_active=state)
                self.assertEqual(item["replacement_threshold"]["printed"], printed)
                self.assertEqual(item["candidate_comparison"], "within_source_upper_bound" if value <= raw else "exceeds_source_upper_bound")

    def test_engine_pairs_variant_and_year_do_not_expand_to_model_coverage(self):
        for params, expected in [({"engine_liters": None}, "qualifiers_missing"),
            ({"vin_engine_code": None}, "qualifiers_missing"), ({"model_label": None}, "qualifiers_missing"),
            ({"engine_liters": 2.8, "vin_engine_code": "6"}, "source_scope_contradicted"),
            ({"year": 2007}, "source_scope_contradicted"),
            ({"model_label": "Chevrolet Cobalt", "engine_liters": 2.0, "vin_engine_code": "P"}, "qualifiers_missing"),
            ({"model_label": "Chevrolet Cobalt", "engine_liters": 2.0, "vin_engine_code": "P", "variant": "LS"}, "source_scope_contradicted"),
            ({"model_label": "Hummer H3", "engine_liters": 2.8, "vin_engine_code": "8"}, "source_scope_contradicted"),
            ({"model_label": "Saab 9-7X", "engine_liters": 4.2, "vin_engine_code": "S"}, "source_scope_contradicted")]:
            with self.subTest(params=params):
                item = self.inspect(raw_limit=0, raw_value=0, p0450_currently_active=False, **params)
                self.assertEqual(item["scope_assessment"]["status"], expected)
                self.assertIsNone(item["interpretation"]["candidate_comparison"])

    def test_one_count_replacement_inclusive_for_both_rationality_tests(self):
        for cid in ("0C", "0D"):
            for value, expected in [(0, "within_source_upper_bound"), (1, "within_source_upper_bound"), (2, "exceeds_source_upper_bound")]:
                item = self.interpretation(cid, raw_limit=0, raw_value=value)
                self.assertEqual(item["candidate_comparison"], expected)
                self.assertEqual(item["replacement_threshold"]["unit"], "count")

    def test_truck_invalid_values_require_equipment_without_guessing_from_model(self):
        params = {"tid": "0E", "year": 2004}
        self.assertEqual(self.inspect("12", **params)["scope_assessment"]["status"], "qualifiers_missing")
        self.assertEqual(self.interpretation("12", truck=True, **params)["source_value_validity"], "invalid_by_source")
        self.assertEqual(self.interpretation("12", truck=False, **params)["status"], "scope_unresolved")
        self.assertEqual(self.interpretation("0A", tid="05", year=2005, truck=True)["source_value_validity"], "invalid_by_source")

    def test_parallel_hybrid_direction_correction_keeps_equality_unknown(self):
        for cid in ("61", "71"):
            params = {"tid": "04", "year": 2007, "engine_liters": 5.3, "vin_engine_code": "T", "truck": True}
            self.assertEqual(self.interpretation(cid, **params)["status"], "scope_unresolved")
            for value, expected in [(9, "below_source_lower_bound"), (10, "equality_not_specified_by_source"), (11, "above_source_lower_bound")]:
                result = self.interpretation(cid, parallel_hybrid=True, raw_value=value, raw_limit=10, **params)
                self.assertEqual(result["source_limit_direction_override"], "minimum")
                self.assertEqual(result["candidate_comparison"], expected)

    def test_P0446_validity_branches_preserve_may_and_never_claim_valid(self):
        params = {"year": 2007, "model_label": "Buick Rendezvous", "engine_liters": 3.5, "vin_engine_code": "8"}
        for value, is_set, expected in [(89, False, "invalid_by_source"), (87, True, "may_be_invalid_by_source"),
                (88, False, "not_established"), (88, True, "not_established"), (87, False, "not_established"), (89, True, "not_established")]:
            result = self.interpretation("01", raw_limit=88, raw_value=value, p0446_set=is_set, **params)
            self.assertEqual(result["source_value_validity"], expected)
        self.assertEqual(self.interpretation("01", raw_limit=88, raw_value=89, **params)["status"], "missing_P0446_set_status_or_raw_value")
        self.assertEqual(self.interpretation("01", raw_limit=89, raw_value=90, p0446_set=False, **params)["status"], "source_trigger_not_met")
        # Keep the source's LaCross spelling; a brand-wide model alias is not evidence.
        self.assertEqual(self.inspect("01", year=2007, model_label="Buick LaCrosse", engine_liters=3.8,
            vin_engine_code="2")["scope_assessment"]["status"], "source_scope_contradicted")

    def test_signed_row_collision_and_uncertain_encoding_are_guidance_only(self):
        item = self.inspect("0D", tid="07", table_limit_type="1-Low", raw_value=65535)
        self.assertEqual(item["scope_assessment"]["status"], "source_scope_contradicted")
        item = self.inspect("0D", tid="07", table_limit_type="0-High", raw_value=65535)
        self.assertEqual(item["scope_assessment"]["status"], "source_format_only")
        self.assertIsNone(item["interpretation"]["candidate_comparison"])
        item = self.inspect("8D", tid="05", year=2004, model_label="Chevrolet Cavalier", engine_liters=2.2, vin_engine_code="F", raw_value=65535)
        self.assertEqual(item["source"]["definition"]["footnote"], 2)
        self.assertEqual(item["interpretation"]["status"], "guidance_only")
        self.assertIn("uncertain", item["source"]["definition"]["effect"])
        self.assertEqual(self.interpretation("43", tid="05", year=2004, engine_liters=4.6, vin_engine_code="Y")["status"], "guidance_only")

    def test_exact_context_and_source_integrity_without_manufacturer_claim_inflation(self):
        rows = list(gm.records(self.root))
        self.assertEqual(len(rows), 17)
        with sqlite3.connect(self.root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT, scope TEXT, key TEXT, definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?,?)", [(r["kind"],r["scope"],r["key"],json.dumps(r)) for r in rows])
        item = applicability.context(self.root, "Chevrolet-Cobalt", 2005)
        ref = item["manufacturer_monitor_references"][0]
        self.assertEqual(len(ref["definition"]["source_scope_clauses"]), 3)
        self.assertTrue(all(c["clause"]["variant"] == "SS" for c in ref["definition"]["source_scope_clauses"]))
        self.assertFalse(item["catalog_ready"])
        self.assertEqual(applicability.context(self.root, "Chevrolet-Cobalt", 2007)["manufacturer_monitor_references"], [])
        self.assertEqual(applicability.context(self.root, "Chevrolet-Silverado", 2005)["manufacturer_monitor_references"], [])
        (self.root / gm.FOLDER / "class2-mode06.pdf").write_bytes(b"corrupt")
        with self.assertRaisesRegex(ValueError, "integrity"):
            list(gm.records(self.root))
        with self.assertRaisesRegex(ValueError, "integrity"):
            self.inspect()

    def test_direct_and_MCP_invalid_inputs_no_namespace_or_boolean_coercion(self):
        params = dict(year=2005, tid="0A", cid="0C", layout=gm.LAYOUT, model_label="Chevrolet Colorado",
                      engine_liters=2.8, vin_engine_code="8", raw_limit=0, raw_value=1)
        for overrides in ({"layout":"can_mid_tid"}, {"year":True}, {"tid":"0A00"}, {"raw_value":True},
                {"raw_value":65536}, {"engine_liters":float('nan')}, {"engine_liters":True},
                {"p0450_currently_active":0}, {"p0446_set":1}, {"truck":"yes"}, {"vin_engine_code":"ss"}):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                gm.inspect(self.root, **dict(params, **overrides))
        result = mcp.call("diagnostic_gm_class2_monitor", params, self.root)
        self.assertEqual(result["results"][0]["interpretation"]["candidate_comparison"], "within_source_upper_bound")
        self.assertIsNone(result["healthy_assessment"])
        self.assertFalse(result["test_completion_established"])
        self.assertFalse(result["vehicle_engine_ECU_binding_verified"])
        self.assertFalse(result["wire_format_parsed"])
        with self.assertRaises(ValueError):
            mcp.call("diagnostic_gm_class2_monitor", dict(params, raw_value=True), self.root)
        self.assertEqual(gm.inspect(self.root, **dict(params, cid="8C"))["results"], [])

    def test_stdio_uses_real_review_and_honors_missing_DTC_status(self):
        # This is generated evidence with real reviewed fact rules, not an ECU log.
        script = """
import sys
from pathlib import Path
from diagnostics import gm_monitors, mcp
gm_monitors.REVIEWS=Path(sys.argv[2])
mcp.serve(Path(sys.argv[1]), capture_owner="local")
"""
        params = dict(year=2006, tid="0A", cid="0A", layout=gm.LAYOUT, model_label="Chevrolet Malibu",
                      engine_liters=2.2, vin_engine_code="F", raw_limit=0, raw_value=100)
        requests = [{"jsonrpc":"2.0", "id":1, "method":"initialize", "params":{"protocolVersion":"2025-11-25"}},
                    {"jsonrpc":"2.0", "method":"notifications/initialized"},
                    {"jsonrpc":"2.0", "id":2, "method":"tools/list"},
                    {"jsonrpc":"2.0", "id":3, "method":"tools/call", "params":{"name":"diagnostic_gm_class2_monitor","arguments":params}}]
        output = subprocess.run([sys.executable, "-c", script, str(self.root), str(gm.REVIEWS)],
            input="".join(json.dumps(r)+'\n' for r in requests), capture_output=True, text=True, check=True)
        replies = [json.loads(line) for line in output.stdout.splitlines()]
        names = [t["name"] for t in replies[1]["result"]["tools"]]
        self.assertIn("diagnostic_gm_class2_monitor", names)
        self.assertEqual(len(names), len(set(names)))
        self.assertFalse(replies[2]["result"]["isError"])
        result = json.loads(replies[2]["result"]["content"][0]["text"])
        self.assertEqual(result["results"][0]["interpretation"]["status"], "missing_P0450_current_active_status")


if __name__ == "__main__":
    unittest.main()
