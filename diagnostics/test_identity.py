import json
from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import applicability, identity, mcp


class IdentityTests(unittest.TestCase):
    source = b'''raise RuntimeError("Source must not execute")
FW_VERSIONS: dict = {
 CAR.A: {(Ecu.engine, 0x700, None): [b"same\\0"], (Ecu.abs, 0x750, 15): [b"brake-A"]},
 CAR.B: {(Ecu.engine, 0x700, None): [b"same\\0"], (Ecu.abs, 0x750, 15): [b"brake-B"]},
 CAR.C: {(Ecu.engine, 0x701, None): [b"same\\0"]},
}
'''

    def database(self, root):
        records = []
        for platform, entries in identity.parse_fingerprints(self.source).items():
            records.append({"kind": "ecu_fingerprint_platform", "scope": "toyota", "key": platform,
                            "definition": {"platform": platform, "firmware_entries": len(entries), "explicit_car_docs": [{"name": "Toyota Camry 2018-20", "exact_priority_label": "Toyota-Camry", "source_year_claims": [2018, 2019, 2020]}]}})
            for entry in entries:
                records.append({"kind": "ecu_firmware_fingerprint", "scope": "toyota", "key": platform + str(entry["source_line"]),
                                "definition": {"platform": platform, **entry}, "provenance": {"license": "fixture"}})
        with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?,?)", [(r["kind"], r["scope"], r["key"], json.dumps(r)) for r in records])

    def observation(self, ecu="engine", address=0x700, version=b"same\0", subaddress=None):
        result = {"ecu": ecu, "address": address, "version_hex": version.hex()}
        if subaddress is not None:
            result["subaddress"] = subaddress
        return result

    def test_parser_is_literal_and_keeps_zero_bytes(self):
        entries = identity.parse_fingerprints(self.source)
        self.assertEqual(entries["A"][0]["version_hex"], b"same\0".hex().upper())
        for bad in [b'FW_VERSIONS = dict()', b'FW_VERSIONS = {CAR.A:{(Ecu.engine,0x700,None):[bytes([1])]}}',
                    b'FW_VERSIONS = {CAR.A:{(Ecu.engine,True,None):[b"x"]}}',
                    b'FW_VERSIONS = {CAR.A:{(Ecu.engine,0x700,None):[b"x"]},CAR.A:{}}']:
            with self.assertRaises(ValueError):
                identity.parse_fingerprints(bad)

    def test_explicit_docs_keep_market_and_initializer_uncertainty(self):
        source = b'''class CAR(Platforms):
 declared_only: list[CarDocs]
 A = PlatformConfig([ToyotaCarDocs("Toyota Camry 2018-20", footnotes=[Footnote.REGION])], dangerous())
 B = Config([ToyotaCarDocs("Toyota Camry Hybrid 2021-24")])
 C = Config([ToyotaCarDocs("Toyota Camry 2018, 2020")])
'''
        profiles = identity.parse_platforms(source)
        doc = profiles["A"]["explicit_car_docs"][0]
        self.assertEqual(doc["source_year_claims"], [2018, 2019, 2020])
        self.assertEqual(doc["exact_priority_label"], "Toyota-Camry")
        self.assertEqual(doc["market"], "not_established")
        self.assertIn("Footnote.REGION", doc["literal_source_call"])
        self.assertFalse(profiles["A"]["runtime_initializers_evaluated"])
        self.assertIsNone(profiles["B"]["explicit_car_docs"][0]["exact_priority_label"])
        self.assertEqual(profiles["C"]["explicit_car_docs"][0]["source_year_claims"], [])
        self.assertNotIn("declared_only", profiles)

    def test_shared_version_remains_ambiguous_and_address_qualified(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = mcp.call("diagnostic_ecu_identity", {"brand": "toyota", "observations": [self.observation()]}, root)
            self.assertEqual({c["platform"] for c in result["candidates"]}, {"A", "B"})
            self.assertFalse(result["vehicle_identity_verified"])
            self.assertFalse(result["catalog_ready"])
            self.assertEqual(result["metric_configuration_binding"], "not_established")
            self.assertEqual(identity.match(root, "toyota", [self.observation(version=b"same")])["candidate_count"], 0)
            self.assertEqual(identity.match(root, "toyota", [self.observation(version=b"\x62\xF1\x89same\0")])["candidate_count"], 0)
            self.assertEqual(identity.match(root, "toyota", [self.observation(ecu="eps")])["candidate_count"], 0)
            self.assertEqual(identity.match(root, "honda", [self.observation()])["candidate_count"], 0)

    def test_multiple_ecus_separate_contradiction_unknown_and_missing(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            brake = self.observation("abs", 0x750, b"brake-A", 15)
            result = identity.match(root, "toyota", [self.observation(), brake])
            self.assertEqual([c["platform"] for c in result["candidates"]], ["A"])
            self.assertTrue(result["candidates"][0]["all_supplied_observations_matched"])
            self.assertEqual([c["platform"] for c in result["contradicted_candidates"]], ["B"])
            self.assertEqual(result["contradicted_candidates"][0]["contradicting_observations"], [{"ecu": "abs", "address": 0x750, "subaddress": 15}])
            # C matches no supplied address; equal bytes cannot make it survive.
            self.assertNotIn("C", [c["platform"] for c in result["candidates"]])
            wrong_subaddress = self.observation("abs", 0x750, b"brake-A")
            result = identity.match(root, "toyota", [self.observation(), wrong_subaddress])
            self.assertEqual(result["candidate_count"], 2)
            self.assertFalse(any(c["all_supplied_observations_matched"] for c in result["candidates"]))

    def test_unknown_and_conflicting_input_does_not_establish_identity(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            unknown = self.observation("unknown", 0x799, b"new")
            result = identity.match(root, "toyota", [self.observation(), unknown], limit=1)
            self.assertEqual(result["candidate_count"], 2)
            self.assertTrue(result["candidates_truncated"])
            self.assertFalse(result["candidates"][0]["all_supplied_observations_matched"])
            self.assertEqual(len(result["observations_without_any_exact_source_match"]), 1)
            with self.assertRaisesRegex(ValueError, "Conflicting"):
                identity.match(root, "toyota", [self.observation(), self.observation(version=b"different")])
            self.assertEqual(identity.match(root, "gm", [self.observation()])["candidate_count"], 0)

    def test_context_platform_references_use_exact_label_and_year(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = applicability.context(root, "Toyota-Camry", 2018)
            self.assertEqual(len(result["ecu_fingerprint_platform_references"]), 3)
            self.assertEqual(applicability.context(root, "Toyota-Camry", 2025)["ecu_fingerprint_platform_references"], [])
            self.assertEqual(applicability.context(root, "Honda-Civic", 2018)["ecu_fingerprint_platform_references"], [])


if __name__ == "__main__":
    unittest.main()
