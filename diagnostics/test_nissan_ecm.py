import copy
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, catalog, mcp, nissan_ecm as ne


class NissanECMTests(unittest.TestCase):
    def database(self, root):
        review = json.loads(ne.REVIEWS.read_text())
        for field in ("document", "later_policy_update"):
            payload = ("Generated test evidence: " + field).encode()
            review[field]["sha256"] = hashlib.sha256(payload).hexdigest()
            catalog.save(root / ne.FOLDER / review[field]["file"], payload)
        path = root / "generated-review.json"
        catalog.save(path, review)
        with patch.object(ne, "REVIEWS", path):
            rows = list(ne.records(root))
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for row in rows:
                raw = json.dumps(row)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], raw, raw))
        return review, rows, path

    def test_merged_chart_scope_identifiers_and_source_roles(self):
        with tempfile.TemporaryDirectory() as temp:
            review, rows, _ = self.database(Path(temp))
            self.assertEqual(len(rows), 10)
            ids = {p for row in rows for p in row["definition"]["reported_ecm_part_numbers"]}
            self.assertEqual(len(ids), 54)
            self.assertEqual([len(r["definition"]["reported_ecm_part_numbers"]) for r in rows], [6] * 4 + [5] * 6)
            self.assertEqual(rows[0]["definition"]["reported_ecm_part_numbers"][-1], "23710-9J00A")
            self.assertEqual(rows[1]["definition"]["reported_ecm_part_numbers"][-1], "23710-9J03A")
            self.assertEqual(rows[3]["definition"]["reported_ecm_part_numbers"][-1], "23710-9J04A")
            self.assertEqual(rows[8]["definition"]["reported_ecm_part_numbers"][0], "23710-8U560")
            self.assertTrue(all(r["definition"]["model_years"] == [2003] and r["definition"]["engine"] == "QR25DE" for r in rows))
            self.assertTrue(all(r["provenance"]["table_page_one_based"] == 6 for r in rows))
            self.assertTrue(all(r["definition"]["source_number_role"] == "current_in_historical_table" for r in rows))
            self.assertTrue(all(r["definition"]["updated_target_part_numbers"] == [] for r in rows))
            self.assertEqual(review["later_policy_update"]["date"], "2007-05-31")

    def test_both_primary_evidence_hashes_and_partial_snapshot_rejected(self):
        for field in ("document", "later_policy_update"):
            with tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                review, _, path = self.database(root)
                evidence = root / ne.FOLDER / review[field]["file"]
                evidence.write_bytes(b"changed evidence")
                with patch.object(ne, "REVIEWS", path), self.assertRaisesRegex(ValueError, "integrity"):
                    list(ne.records(root))
                evidence.unlink()
                with patch.object(ne, "REVIEWS", path), self.assertRaisesRegex(ValueError, "regular file"):
                    list(ne.records(root))
        with tempfile.TemporaryDirectory() as temp:
            self.assertEqual(list(ne.records(Path(temp))), [])

    def test_repeated_source_part_and_changed_configuration_fail_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            review, _, path = self.database(root)
            for mutation in ("duplicate", "year", "engine", "count"):
                changed = copy.deepcopy(review)
                if mutation == "duplicate":
                    changed["configurations"][1]["reported_ecm_part_numbers"][0] = "23710-9J000"
                elif mutation == "year":
                    changed["configurations"][0]["model_years"] = [2004]
                elif mutation == "engine":
                    changed["configurations"][0]["engine"] = "VQ35DE"
                else:
                    changed["configurations"].pop()
                catalog.save(path, changed)
                with self.subTest(mutation=mutation), patch.object(ne, "REVIEWS", path), self.assertRaises(ValueError):
                    list(ne.records(root))

    def test_exact_comparison_preserves_duplicate_unknown_and_case_space_inputs(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            ids = ["23710-9J000", "23710-9J000", "9J000", "23710-9j000", "23710-9J000 ", "237109J000", "23710-UNKNOWN"]
            result = ne.match(root, "Nissan-Altima", 2003, ids)
            self.assertEqual(result["candidate_count"], 1)
            self.assertEqual([v["index"] for v in result["candidates"][0]["matching_part_observations"]], [0, 1])
            self.assertEqual([o["status"] for o in result["observations"][:2]], ["matched_historical_reference"] * 2)
            self.assertTrue(all(o["status"] == "not_found_in_reviewed_vehicle_scope" for o in result["observations"][2:]))
            self.assertEqual(result["supplied_part_numbers"], ids)
            self.assertFalse(result["update_eligibility_established"])
            self.assertFalse(result["installed_ECU_identity_verified"])
            self.assertFalse(result["compiled_reference_source_files_rechecked"])
            self.assertFalse(result["programming_supported"])

    def test_every_reviewed_part_maps_only_to_its_exact_configuration(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            _, rows, _ = self.database(root)
            for row in rows:
                for part in row["definition"]["reported_ecm_part_numbers"]:
                    result = ne.match(root, row["scope"], 2003, [part])
                    self.assertEqual(result["candidate_count"], 1)
                    self.assertEqual(result["candidates"][0]["source"]["key"], row["key"])

    def test_known_configuration_conflicts_and_unspecified_equipment_stay_distinct(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = ne.match(root, "Nissan-Sentra", 2003, ["23710-8U560"], engine="QR25DE", transmission="M/T", gears=5, immobilizer=True)
            self.assertEqual(result["candidate_count"], 1)
            self.assertTrue(all(v == "matches_source" for v in result["candidates"][0]["configuration_checks"].values()))
            for fields in ({"transmission": "A/T"}, {"gears": 6}, {"immobilizer": False}, {"engine": "VQ35DE"}):
                conflict = ne.match(root, "Nissan-Sentra", 2003, ["23710-8U560"], **fields)
                self.assertEqual(conflict["candidate_count"], 0)
                self.assertEqual(len(conflict["conflicting_configuration_candidates"]), 1)
                self.assertEqual(conflict["observations"][0]["status"], "historical_part_match_with_configuration_conflict")
            unknown = ne.match(root, "Nissan-Sentra", 2003, ["23710-8U510"], immobilizer=False)
            self.assertEqual(unknown["candidate_count"], 1)
            self.assertEqual(unknown["candidates"][0]["configuration_checks"]["immobilizer"], "unspecified_in_source")
            self.assertIn("immobilizer", unknown["candidates"][0]["supplied_source_unknown_qualifiers"])
            unknown_gears = ne.match(root, "Nissan-Altima", 2003, ["23710-9J015"], transmission="M/T", gears=5)
            self.assertEqual(unknown_gears["candidates"][0]["configuration_checks"]["gears"], "unspecified_in_source")

    def test_out_of_scope_year_and_model_do_not_reclassify_unknown_as_updated(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            for dataset, year in (("Nissan-Altima", 2004), ("Nissan-Altima", 2000), ("Nissan-Sentra", 2003)):
                result = ne.match(root, dataset, year, ["23710-9J000"])
                self.assertEqual(result["candidate_count"], 0)
                self.assertEqual(result["observations"][0]["status"], "not_found_in_reviewed_vehicle_scope")
                self.assertFalse(result["update_eligibility_established"])

    def test_later_campaign_policy_is_retained_without_turning_it_into_a_DTC_gate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = ne.match(root, "Nissan-Altima", 2003, ["23710-9J000"])
            update = result["candidates"][0]["source"]["definition"]["later_policy_update"]
            self.assertEqual(update["date"], "2007-05-31")
            self.assertIn("Corrects the original", update["effect"])
            self.assertFalse(result["update_eligibility_established"])
            self.assertNotIn("DTC_rule_status", result["candidates"][0])

    def test_context_and_materialization_keep_primary_ECM_and_vendor_scope_separate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            claim = {"kind": "reader_app_vehicle_scope_reference", "scope": "Nissan DataScan I", "key": "test-claim",
                     "definition": {"vehicle_scope": {"dataset": "Nissan-Altima", "model_years": [2000], "engine": None, "market": "US explicitly stated by vendor"}}, "vehicle_verified": False}
            with sqlite3.connect(root / "references.sqlite3") as db:
                raw = json.dumps(claim)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (claim["kind"], claim["scope"], claim["key"], raw, raw))
            with sqlite3.connect(root / "read-plans.sqlite3") as db:
                db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)")
            old = applicability.context(root, "Nissan-Altima", 2000, 100)
            modern = applicability.context(root, "Nissan-Altima", 2003, 100)
            self.assertEqual(len(old["reader_app_vehicle_scope_references"]), 1)
            self.assertEqual(old["manufacturer_calibration_references"], [])
            self.assertEqual(len(modern["manufacturer_calibration_references"]), 4)
            self.assertEqual(modern["reader_app_vehicle_scope_references"], [])
            self.assertFalse(old["catalog_ready"])
            self.assertFalse(modern["catalog_ready"])
            built = applicability.build(root)
            self.assertEqual(built["counts"]["contexts_with_manufacturer_calibration_reference"], 2)
            self.assertEqual(built["counts"]["contexts_with_reader_app_vehicle_scope_reference"], 1)
            for year, expected in ((2000, old), (2003, modern)):
                with sqlite3.connect(root / "vehicle-context.sqlite3") as db:
                    materialized = json.loads(db.execute("SELECT context FROM contexts WHERE dataset=? AND year=?", ("Nissan-Altima", year)).fetchone()[0])
                materialized.pop("build_input_sha256")
                self.assertEqual(materialized, expected)

    def test_MCP_strict_equipment_and_numeric_inputs_and_stdio_roundtrip(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            args = {"dataset": "Nissan-Sentra", "year": 2003, "part_numbers": ["23710-8U560"], "immobilizer": True}
            for overrides in ({"immobilizer": 1}, {"immobilizer": "true"}, {"gears": True}, {"year": True}, {"part_numbers": []}, {"part_numbers": ["A\0B"]}, {"part_numbers": ["é"]}, {"engine": "x" * 33}, {"dataset": "Nissan-Titan"}):
                with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                    mcp.call("diagnostic_match_nissan_ecm_part", {**args, **overrides}, root)
            messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "diagnostic_match_nissan_ecm_part", "arguments": args}}]
            proc = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)], input="".join(json.dumps(m) + "\n" for m in messages), text=True, capture_output=True, timeout=5)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            result = json.loads(proc.stdout.splitlines()[-1])["result"]
            self.assertFalse(result["isError"])
            value = json.loads(result["content"][0]["text"])
            self.assertEqual(value["candidate_count"], 1)
            self.assertEqual(value["candidates"][0]["source"]["definition"]["gears"], 5)


if __name__ == "__main__":
    unittest.main()
