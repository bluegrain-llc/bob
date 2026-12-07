import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import commands, year_filters as yf


class YearFilterTests(unittest.TestCase):
    def test_inverted_ranges_and_explicit_years_form_a_union(self):
        rule = {"from": 2015, "to": 2009, "years": [2012]}
        for year, allowed in [(2008, True), (2009, True), (2010, False), (2012, True), (2014, False), (2015, True), (2026, True)]:
            with self.subTest(year=year):
                result = yf.evaluate(rule, year)
                self.assertEqual(result["predicate_allows_year"], allowed)
                self.assertEqual(result["blocked"], not allowed)
                self.assertEqual(result["range_mode"], "outside_gap_union")
                self.assertFalse(result["vehicle_fitment_verified"])
        self.assertEqual(yf.evaluate(rule, 2012)["matching_components"], ["explicit_year"])

    def test_ordered_range_and_one_sided_bounds_union_with_list(self):
        for rule, allowed in [({"from": 2010, "to": 2012, "years": [2018]}, {2010, 2011, 2012, 2018}),
                              ({"from": 2025, "years": [2000]}, {2000, 2025, 2026}),
                              ({"to": 2001, "years": [2020]}, {2000, 2001, 2020})]:
            for year in range(2000, 2027):
                self.assertEqual(yf.evaluate(rule, year)["predicate_allows_year"], year in allowed, (rule, year))

    def test_equal_bounds_do_not_inherit_command_ID_serialization_ambiguity(self):
        rule = {"from": 2012, "to": 2012}
        self.assertEqual(commands.filter_id(rule), "2012-;-2012")
        for year in [2011, 2012, 2013]:
            result = yf.evaluate(rule, year)
            self.assertEqual(result["predicate_allows_year"], year == 2012)
            self.assertEqual(result["range_mode"], "closed_range")

    def test_missing_or_empty_restrictions_are_unspecified_not_fitment(self):
        for value in [None, {}, {"years": []}]:
            result = yf.evaluate(value, 2000)
            self.assertEqual(result["status"], "source_year_unspecified")
            self.assertTrue(result["predicate_allows_year"])
            self.assertFalse(result["blocked"])
            self.assertFalse(result["vehicle_fitment_verified"])
        self.assertEqual(yf.evaluate({"from": 2010, "years": []}, 2012)["status"], "within_source_year_claim")

    def test_malformed_and_unbounded_filters_remain_unreviewed(self):
        for value in [[], True, "2012", {"from": True}, {"from": 2012.0}, {"from": None},
                      {"to": "2012"}, {"years": [True]}, {"years": [2012, 2012]}, {"years": None},
                      {"years": [2000, {}]}, {"years": list(range(4097))}, {"from": -1},
                      {"to": 10000}, {"other": 2012}]:
            with self.subTest(value=str(value)[:70]):
                result = yf.evaluate(value, 2012)
                self.assertEqual(result["status"], "source_year_filter_requires_review")
                self.assertIsNone(result["predicate_allows_year"])
                self.assertTrue(result["blocked"])
        for year in [True, "2012", 2012.0, None, -1, 10000]:
            with self.subTest(year=year), self.assertRaises(ValueError):
                yf.evaluate({}, year)

    def test_generated_predicates_match_independent_integer_sets(self):
        universe = set(range(2000, 2027))
        for start in [None, 2000, 2001, 2012, 2026]:
            for end in [None, 2000, 2001, 2012, 2026]:
                for years in [[], [2005, 2011]]:
                    rule = {k: v for k, v in (("from", start), ("to", end), ("years", years)) if v is not None}
                    if start is None and end is None:
                        allowed = set(years) if years else universe
                    elif start is None:
                        allowed = set(range(0, end + 1)) | set(years)
                    elif end is None:
                        allowed = set(range(start, 10000)) | set(years)
                    elif start <= end:
                        allowed = set(range(start, end + 1)) | set(years)
                    else:
                        allowed = set(range(0, end + 1)) | set(range(start, 10000)) | set(years)
                    for year in universe:
                        self.assertEqual(yf.evaluate(rule, year)["predicate_allows_year"], year in allowed, (rule, year))

    def test_reference_requires_all_hash_pinned_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.assertEqual(list(yf.records(root)), [])
            basis = copy.deepcopy(yf.BASIS)
            paths = []
            for spec in basis:
                folder = root / "references" / spec["repository"].replace("/", "--")
                for name in spec["files"]:
                    path = folder / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    payload = ("Generated test evidence: " + name).encode()
                    path.write_bytes(payload)
                    spec["files"][name] = hashlib.sha256(payload).hexdigest()
                    paths.append(path)
            with patch.object(yf, "BASIS", basis):
                row = list(yf.records(root))[0]
                self.assertEqual(row["kind"], "obdb_year_filter_semantics_reference")
                self.assertEqual(row["definition"]["metric_rows_added"], 0)
                paths[-1].write_bytes(b"modified source")
                with self.assertRaisesRegex(ValueError, "integrity"):
                    list(yf.records(root))

    def test_partial_snapshot_is_not_absent_optional_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "references" / yf.BASIS[0]["repository"].replace("/", "--")).mkdir(parents=True)
            with self.assertRaisesRegex(ValueError, "evidence"):
                list(yf.records(root))

    def test_out_of_domain_source_year_is_retained_without_guessing_a_repair(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / "sources/Lexus-RX"
            folder.mkdir(parents=True)
            payload = json.dumps({"commands": [{"filter": {"from": 20232}, "signals": [{"id": "TEST"}]}]}).encode()
            license_data = b"Generated test evidence only"
            (folder / "default.json").write_bytes(payload)
            (folder / "LICENSE").write_bytes(license_data)
            meta = {"dataset": "Lexus-RX", "id": "generated", "url": "https://example.invalid/test", "commit": "0" * 40,
                    "license": "generated-test", "license_url": "https://example.invalid/license",
                    "hashes": {"default.json": hashlib.sha256(payload).hexdigest(), "LICENSE": hashlib.sha256(license_data).hexdigest()}}
            (folder / "provenance.json").write_text(json.dumps(meta))
            issue = list(yf.validation_records(root))[0]
            self.assertEqual(issue["definition"]["source_value"], {"from": 20232})
            self.assertIsNone(issue["definition"]["proposed_correction"])
            self.assertFalse(issue["definition"]["automatically_modified"])
            self.assertEqual(issue["definition"]["source_pointer"], "/commands/0/filter")
            self.assertEqual((folder / "default.json").read_bytes(), payload)


if __name__ == "__main__":
    unittest.main()
