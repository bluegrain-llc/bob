import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, catalog, logger_profiles as lp, mcp, references


def generated_snapshot(root):
    """Small generated evidence for importer/transport tests, not real captures."""
    folder = root / "references" / lp.REPOSITORY.replace("/", "--")
    specs = dict(lp.FILES)
    for name in specs:
        if name.endswith(".json"):
            lexus = "lexus" in name
            profile_id = "lexus-rx450hl-2020" if lexus else "kia-niro-hybrid-2023plus"
            pids = ([{"id": "mg2_torque", "mode": "21", "pid": "62", "formula": "((D*256+E)-32768)/8", "unit": "Nm", "min": -400, "max": 400},
                     {"id": "hv_voltage", "mode": "21", "pid": "98", "formula": "(A*256+B)/100", "unit": "V"}]
                    if lexus else
                    [{"id": "rpm", "mode": "22", "pid": "F40C", "formula": "(A*256+B)/4", "unit": "rpm"},
                     {"id": "hv_pack_current", "mode": "22", "pid": "0101", "formula": "signed16(byte(55)*256+byte(56))/100", "unit": "A"},
                     {"id": "inverter_coolant_temp", "mode": "22", "pid": "0107", "formula": "nullIfGte(T,254)", "unit": "°C"},
                     {"id": "bms_did_0102", "mode": "22", "pid": "0102", "formula": "A", "unit": ""}])
            for signal in pids:
                signal.update(ecu="controller", display_name=signal["id"], category="other")
            profile = {"profile_id": profile_id, "profile_version": "generated-test",
                       "vehicle_match": {"make": "Lexus" if lexus else "Kia", "year_min": 2020 if lexus else 2023, "year_max": 2022 if lexus else 2026},
                       "ecus": {"controller": {"request_header": "7E2" if lexus else "7E0", "response_header": "7EA" if lexus else "7E8"}},
                       "pids": pids, "validated_against": []}
            payload = json.dumps(profile).encode()
        else:
            payload = ("Generated test evidence: " + name).encode()
        catalog.save(folder / name, payload)
        specs[name] = hashlib.sha256(payload).hexdigest()
    return specs


class LoggerProfileTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.specs = generated_snapshot(self.root)
        self.patcher = patch.object(lp, "FILES", self.specs)
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def decode(self, profile="lexus-rx450hl-2020", signal="mg2_torque", ecu="7EA", response="6162 00 44 00 80 00"):
        return lp.decode_reply(self.root, profile, signal, ecu, response)

    def test_byte_boundaries_signed_offset_and_source_example(self):
        self.assertEqual(self.decode()["value"], 0)
        self.assertEqual(self.decode(response="6162 FF 44 FF 7F F8")["value"], -1)
        self.assertEqual(self.decode(response="6162 00 44 00 80 08")["value"], 1)
        result = self.decode(profile="kia-niro-hybrid-2023plus", signal="rpm", ecu="7E8", response="62F40C2A6C")
        self.assertEqual(result["value"], 2715)
        self.assertEqual(result["status"], "source_formula_candidate")
        self.assertEqual(result["record"]["definition"]["profile_note_issues"][0]["id"], "standard_pid_5C_mislabeled_as_HV_voltage")
        self.assertFalse(result["vehicle_fitment_verified"])
        self.assertIsNone(result["healthy_assessment"])

    def test_range_is_not_a_health_limit_or_clamp(self):
        result = self.decode(response="6162 00 44 00 FF FF")
        self.assertGreater(result["value"], 400)
        self.assertEqual(result["record"]["definition"]["source_display_range"], {"min": -400, "max": 400})
        self.assertIsNone(result["healthy_assessment"])

    def test_source_tested_vehicle_and_wider_claim_are_separate(self):
        d = self.decode()["record"]["definition"]
        self.assertEqual(d["source_tested_year"], 2020)
        self.assertEqual(d["vehicle_match_claim"]["year_max"], 2022)
        self.assertFalse(d["auto_execute"])
        self.assertIn("Raw empirical captures", d["limits"])

    def test_source_conflicts_hypotheses_and_raw_placeholders_are_blocked(self):
        cases = [("lexus-rx450hl-2020", "hv_voltage", "7EA", "6198FFFF"),
                 ("kia-niro-hybrid-2023plus", "hv_pack_current", "7E8", "62010100"),
                 ("kia-niro-hybrid-2023plus", "inverter_coolant_temp", "7E8", "62010700"),
                 ("kia-niro-hybrid-2023plus", "bms_did_0102", "7E8", "62010200")]
        for profile, signal, ecu, response in cases:
            with self.subTest(signal=signal):
                result = self.decode(profile, signal, ecu, response)
                self.assertEqual(result["status"], "blocked_source_review")
                self.assertIsNone(result["value"])
                self.assertTrue(result["blocked_reason"])

    def test_ecu_echo_framing_truncation_and_unknown_ids_rejected(self):
        for args in [{"ecu": "7E8"}, {"ecu": "000007EA"}, {"signal": "unknown"}, {"profile": "../bad"},
                     {"response": "61630044008000"}, {"response": "21620044008000"},
                     {"response": "0761620044008000"}, {"response": "616200440080"},
                     {"response": "6162"}, {"response": "6162GG"}, {"response": "A"}]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.decode(**args)
        result = self.decode(response="7F2111")
        self.assertEqual(result["status"], "negative_response")
        self.assertEqual(result["negative_response_code"], 0x11)
        self.assertIsNone(result["value"])

    def test_expression_language_rejects_code_functions_and_unknown_byte_names(self):
        for expression in ["__import__('os')", "A.real", "A[0]", "2**100", "byte(55)", "signed16(A)", "AA", "[A]", "1/0"]:
            with self.subTest(expression=expression), self.assertRaises(ValueError):
                lp.arithmetic(expression, b"\x80")
        self.assertEqual(lp.arithmetic("A*256+B", b"\x01\x02"), 258)
        self.assertEqual(lp.arithmetic("Z", bytes(range(26))), 25)

    def test_absent_partial_tampered_license_and_formula_evidence(self):
        folder = self.root / "references" / lp.REPOSITORY.replace("/", "--")
        for name in self.specs:
            path = folder / name
            saved = path.read_bytes()
            path.write_bytes(saved + b" ")
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "integrity"):
                self.decode()
            path.write_bytes(saved)
        (folder / "LICENSE").unlink()
        with self.assertRaisesRegex(ValueError, "evidence"):
            list(lp.records(self.root))
        with tempfile.TemporaryDirectory() as absent:
            self.assertEqual(list(lp.records(Path(absent))), [])

    def test_production_index_and_mcp_expose_candidates_and_blocks(self):
        # Uses the same production index and decoder dispatch as the server.
        references.index(self.root)
        rows = references.search(self.root, "lexus-rx450hl-2020 hv_voltage", "reader_profile_metric")
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["definition"]["status"], "blocked_source_review")
        result = mcp.call("diagnostic_reader_profile_decode", {"profile_id": "lexus-rx450hl-2020", "signal_id": "mg2_torque", "response_ecu": "7EA", "application_response": "61620044008000"}, self.root)
        self.assertEqual(result["value"], 0)
        with sqlite3.connect(self.root / "references.sqlite3") as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM records WHERE kind='reader_profile_metric'").fetchone()[0], 6)

    def test_vehicle_context_attaches_only_source_tested_year_and_preserves_unknown_fitment(self):
        references.index(self.root)
        with sqlite3.connect(self.root / "read-plans.sqlite3") as db:
            db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)")
        with patch.object(catalog, "scope", return_value={"nameplates": ["Lexus-RX"]}):
            summary = applicability.build(self.root)
        self.assertEqual(summary["counts"]["contexts_with_reader_profile_source_tested_vehicle_reference"], 1)
        for year, expected in [(2019, 0), (2020, 1), (2021, 0), (2022, 0)]:
            dynamic = applicability.context(self.root, "Lexus-RX", year)
            with sqlite3.connect(self.root / "vehicle-context.sqlite3") as db:
                compiled = json.loads(db.execute("SELECT context FROM contexts WHERE year=?", (year,)).fetchone()[0])
            self.assertEqual(dynamic, {k: v for k, v in compiled.items() if k != "build_input_sha256"})
            self.assertEqual(len(dynamic["reader_profile_references"]), expected)
            self.assertFalse(dynamic["catalog_ready"])
            self.assertEqual(dynamic["metric_configuration_binding"], "not_established")


if __name__ == "__main__":
    unittest.main()
