import hashlib
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

from diagnostics import applicability, catalog, mcp


class ApplicabilityTests(unittest.TestCase):
    payload = b'''references: [https://example.invalid/source]
generations:
- {name: Old, start_year: 1997, end_year: 2004}
- {name: New, start_year: 2004, end_year: null}
- {name: Invalid, start_year: 2010, end_year: 2009}
- {name: Unknown, start_year: 2015}
'''

    def metadata(self, root):
        folder = root / "sources/Ford-F-150"
        catalog.save(folder / "LICENSE", b"fixture-license")
        meta = {"dataset": "Ford-F-150", "commit": "a" * 40, "license": "CC-BY-SA-4.0", "license_url": "test-license",
                "hashes": {"LICENSE": hashlib.sha256(b"fixture-license").hexdigest()}}
        catalog.save(folder / "provenance.json", meta)
        return meta

    def database(self, root, records):
        with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?,?)", [(r["kind"], r["scope"], r["key"], json.dumps(r)) for r in records])

    def test_ranges_keep_overlap_invalid_and_unknown_distinct(self):
        records = applicability.compile_claims(self.payload, {"dataset": "Ford-F-150"})
        old, new, invalid, unknown = [r["definition"] for r in records]
        self.assertEqual(old["overlapping_source_claims"], [{"source_pointer": "/generations/1", "years": [2004]}])
        self.assertIn("open_end_is_not_current_generation_confirmation", new["issues"])
        self.assertIn("invalid_or_missing_year_range", invalid["issues"])
        self.assertIn("invalid_or_missing_year_range", unknown["issues"])
        self.assertFalse(unknown["open_ended"])
        self.assertEqual(new["ecu_fitment"], "unknown")

    def test_pinned_fetch_integrity_and_absence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            meta = self.metadata(root)
            with patch.object(catalog, "download", return_value=self.payload) as download:
                result = applicability.fetch_one(root, "Ford-F-150")
                self.assertIn(meta["commit"], download.call_args.args[0])
                applicability.fetch_one(root, "Ford-F-150")
                self.assertEqual(download.call_count, 1)
            self.assertEqual(len(list(applicability.records(root))), 4)
            (root / "generations/Ford-F-150/generations.yaml").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "integrity"):
                applicability.fetch_one(root, "Ford-F-150")
            catalog.save(root / "generations/Ford-F-150/generations.yaml", self.payload)
            meta["commit"] = "b" * 40
            catalog.save(root / "sources/Ford-F-150/provenance.json", meta)
            with self.assertRaisesRegex(ValueError, "snapshots disagree"):
                list(applicability.records(root))
            with patch.object(catalog, "download", side_effect=HTTPError("test", 404, "not found", {}, None)):
                self.assertEqual(applicability.fetch_one(root, "Ford-F-150")["status"], "source_file_absent")
            self.assertEqual(list(applicability.records(root)), [])
            with patch.object(catalog, "download", side_effect=AssertionError("No refetch of immutable absent path")):
                self.assertEqual(applicability.fetch_one(root, "Ford-F-150")["status"], "source_file_absent")
            (root / "sources/Ford-F-150/LICENSE").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "license integrity"):
                applicability.fetch_one(root, "Ford-F-150")

    def test_context_keeps_configuration_metric_binding_unknown(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            records = applicability.compile_claims(self.payload, {"dataset": "Ford-F-150"})
            for dataset, year, engine in [("Ford-F-150", "2004", "4.6"), ("Ford-F-150", "2004", "5.4"), ("Ford-F-150", "2005", "5.4"), ("Ford-Ranger", "2004", "4.0")]:
                records.append({"kind": "us_test_vehicle_configuration", "scope": "fixture", "key": dataset + year + engine,
                                "definition": {"priority_dataset": dataset, "source_fields": {"year": year, "displ": engine}}})
            records.extend(applicability.review_records())
            self.database(root, records)
            with closing(sqlite3.connect(root / "read-plans.sqlite3")) as db, db:
                db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)")
                db.executemany("INSERT INTO plans VALUES(?,?,?)", [("Ford-F-150", 2004, "CMD"), ("Ford-F-150", 2004, "CMD"), ("Ford-F-150", 2005, "OTHER")])
            result = mcp.call("diagnostic_vehicle_context", {"dataset": "Ford-F-150", "year": 2004, "limit": 1}, root)
            self.assertEqual(len(result["generation_date_candidates"]), 2)
            self.assertEqual(result["configuration_count"], 2)
            self.assertEqual(len(result["us_test_configurations"]), 1)
            self.assertTrue(result["configurations_truncated"])
            self.assertEqual(result["replay"]["metric_candidates"], 2)
            self.assertEqual(result["replay"]["command_candidates"], 1)
            self.assertEqual(result["metric_configuration_binding"], "not_established")
            self.assertIn("parallel_variants_require_identification", result["warnings"])
            self.assertFalse(result["catalog_ready"])
            with patch.object(catalog, "scope", return_value={"nameplates": ["Ford-F-150"]}):
                summary = applicability.build(root)
            self.assertEqual(summary["counts"]["priority_nameplate_year_contexts"], 27)
            self.assertEqual(summary["counts"]["EPA_listed_nameplate_years"], 2)
            self.assertEqual(summary["counts"]["EPA_listed_years_with_replayed_candidates"], 2)
            self.assertEqual(summary["counts"]["EPA_listed_years_with_multiple_generation_date_candidates"], 1)
            with closing(sqlite3.connect(root / "vehicle-context.sqlite3")) as db, db:
                stored = json.loads(db.execute("SELECT context FROM contexts WHERE dataset=? AND year=?", ("Ford-F-150", 2004)).fetchone()[0])
            self.assertEqual(stored.pop("build_input_sha256"), summary["build_input_sha256"])
            self.assertEqual(stored, applicability.context(root, "Ford-F-150", 2004, limit=100))
            missing = applicability.context(root, "Ford-Ranger", 2000)
            self.assertEqual(missing["configuration_count"], 0)
            self.assertEqual(missing["generation_date_candidates"], [])
            with self.assertRaises(ValueError):
                applicability.context(root, "../Ford-F-150", 2004)

    def test_primary_review_is_exact_year_and_hash_bound(self):
        reviews = list(applicability.review_records())
        review = next(r for r in reviews if r["scope"] == "Toyota-Camry")
        binding = review["definition"]["contradicted_claim"]
        payload = b'generations:\n- {name: Eighth, start_year: 2017, end_year: null}\n'
        generation = applicability.compile_claims(payload, {"dataset": "Toyota-Camry", "sha256": binding["sha256"]})[0]
        generation["definition"]["source_pointer"] = binding["source_pointer"]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root, [generation, review])
            result = applicability.context(root, "Toyota-Camry", 2025)
            self.assertEqual(result["generation_date_candidates"][0]["context_status"], "contradicted_by_primary_US_model_year_source")
            self.assertIn("generation_claim_contradicted_by_primary_source", result["warnings"])
            self.assertEqual(applicability.context(root, "Toyota-Camry", 2024)["primary_source_reviews"], [])
            self.assertEqual(applicability.context(root, "Toyota-Camry", 2026)["primary_source_reviews"], [])
            generation["provenance"]["sha256"] = "updated-source"
            with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
                db.execute("UPDATE records SET definition=? WHERE kind=?", (json.dumps(generation), "vehicle_generation_claim"))
            result = applicability.context(root, "Toyota-Camry", 2025)
            self.assertEqual(result["generation_date_candidates"][0]["context_status"], "unverified_date_candidate")
            self.assertEqual(result["primary_source_reviews"][0]["definition"]["facts"]["generation_ordinal"], 9)


if __name__ == "__main__":
    unittest.main()
