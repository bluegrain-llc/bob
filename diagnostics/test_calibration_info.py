from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import applicability, calibration_info as ci, catalog, mcp, toyota_calibrations as tc


# Generated observations, not captures from a car.
CAMRY = "49040133303637373030300000000000000000"
VENZA = "49040133305430353030300000000000000000"
CAMRY_CAPTURE = "7E8 10 13 49 04 01 33 30 36\n7E8 21 37 37 30 30 30 00 00\n7E8 22 00 00 00 00 00 00 00"


class CalibrationInformationTests(unittest.TestCase):
    def test_CALID_preserves_identifier_bytes_case_spaces_and_duplicates(self):
        result = ci.decode_payload(CAMRY, 6, 4)
        self.assertEqual(result["records"][0]["calibration_id"], "30677000")
        self.assertEqual(result["records"][0]["trailing_NUL_padding_bytes"], 8)
        raw = b"00aBc  ".ljust(16, b"\0")
        result = ci.decode_payload((b"\x49\x04\x02" + raw * 2).hex(), 7)
        self.assertEqual([r["calibration_id"] for r in result["records"]], ["00aBc  ", "00aBc  "])
        self.assertEqual(result["duplicate_raw_record_indices"], [[0, 1]])
        self.assertEqual(result["records"][0]["raw_hex"], raw.hex().upper())
        self.assertFalse(result["software_authenticity_established"])

    def test_nontext_and_empty_identifiers_are_retained_without_invented_text(self):
        for raw in (b"\0" * 16, b"\0ABC".ljust(16, b"\0"), b"A\0B".ljust(16, b"\0"), b"\xFF" * 16):
            result = ci.decode_payload((b"\x49\x04\x01" + raw).hex(), 6)
            record = result["records"][0]
            self.assertIsNone(record["calibration_id"])
            self.assertEqual(record["raw_hex"], raw.hex().upper())
            self.assertIsNotNone(record["text_issue"])

    def test_CVN_is_opaque_four_bytes_in_source_order_including_zero(self):
        result = ci.decode_payload("4906030000000089ABCDEF89ABCDEF", 9, 6)
        self.assertEqual([r["calibration_verification_number_hex"] for r in result["records"]], ["00000000", "89ABCDEF", "89ABCDEF"])
        self.assertEqual(result["duplicate_raw_record_indices"], [[1, 2]])
        self.assertFalse(result["software_authenticity_established"])
        self.assertEqual(ci.decode_payload("490600", 6)["records"], [])

    def test_record_count_truncation_extra_bytes_and_request_mismatch_rejected(self):
        for payload in (CAMRY[:-2], CAMRY + "00", CAMRY.replace("490401", "490402"),
                        "490601000000", "49040000", "490201", "4904", "7F097800", "7F2278", "49 04 00"):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                ci.decode_payload(payload, 6)
        with self.assertRaises(ValueError):
            ci.decode_payload(CAMRY, 6, 6)
        negative = ci.decode_payload("7F0978", 6, 4)
        self.assertEqual(negative["status"], "negative_response")
        self.assertEqual(negative["records"], [])
        for args in ({"protocol": 2, "payload": CAMRY}, {"protocol": True, "payload": CAMRY},
                     {"protocol": 6, "payload": CAMRY, "requested_pid": True},
                     {"protocol": 6, "payload": CAMRY, "text": "NO DATA"}, {"protocol": 6},
                     {"protocol": 6, "payload": CAMRY, "receive_extension": 241},
                     {"protocol": 6, "payload": "00" * 4096}):
            with self.subTest(args=str(args)[:80]), self.assertRaises(ValueError):
                ci.decode_input(**args)

    def test_interleaved_ECUs_negative_incomplete_and_mismatch_remain_separate(self):
        a = CAMRY_CAPTURE.splitlines()
        b = [s.replace("7E8", "7E9") for s in a]
        b[0] = "7E9 10 13 49 04 01 33 30 54"
        b[1] = "7E9 21 30 35 30 30 30 00 00"
        capture = "\n".join([a[0], b[0], a[1], b[1], a[2], b[2], "7EA 03 7F 09 11"])
        result = ci.decode_input(6, text=capture, requested_pid=4)["capture"]
        self.assertTrue(result["capture_complete"])
        messages = result["messages"]
        self.assertEqual([m["ecu"] for m in messages], ["7E8", "7E9", "7EA"])
        self.assertEqual([m["calibration_information"]["records"][0]["calibration_id"] for m in messages[:2]], ["30677000", "30T05000"])
        self.assertEqual(messages[2]["calibration_information"]["status"], "negative_response")
        incomplete = ci.decode_input(6, text=a[0], requested_pid=4)["capture"]
        self.assertFalse(incomplete["capture_complete"])
        self.assertEqual(incomplete["messages"], [])
        wrong = ci.decode_input(6, text=CAMRY_CAPTURE, requested_pid=6)["capture"]["messages"][0]
        self.assertEqual(wrong["status"], "does_not_match_request")
        self.assertIsNone(wrong["calibration_information"])
        self.assertEqual(ci.decode_input(6, text="NO DATA", requested_pid=4)["capture"]["messages"], [])

    def test_extended_CAN_CVN_and_29_bit_ID_are_not_part_of_application_data(self):
        result = ci.decode_input(6, text="7E8 F1 10 07 49 06 01 89 AB\n7E8 F1 21 CD EF 00 00 00 00", requested_pid=6, receive_extension=241)
        self.assertEqual(result["capture"]["messages"][0]["calibration_information"]["records"][0]["calibration_verification_number_hex"], "89ABCDEF")
        result = ci.decode_input(7, text="18 DA F1 10 07 49 06 01 00 00 00 00", requested_pid=6)
        self.assertEqual(result["capture"]["messages"][0]["ecu"], "18DAF110")
        with self.assertRaises(ValueError):
            ci.decode_input(6, text="7E8 F2 07 49 06 01 89 AB CD EF", receive_extension=241)


class ToyotaCalibrationTests(unittest.TestCase):
    def database(self, root):
        review = json.loads(tc.REVIEWS.read_text())
        review["document"]["sha256"] = hashlib.sha256(b"generated test PDF").hexdigest()
        review_file = root / "test-review.json"
        review_file.write_text(json.dumps(review))
        catalog.save(root / tc.FOLDER / review["document"]["file"], b"generated test PDF")
        with patch.object(tc, "REVIEWS", review_file):
            records = list(tc.records(root))
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for row in records:
                raw = json.dumps(row)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], raw, raw))
        return review, records, review_file

    def test_review_compiles_configuration_scope_and_hash_gate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            review, rows, file = self.database(root)
            self.assertEqual(len(rows), 8)
            ids = {v for r in rows for field in ("previous_calibration_ids", "new_calibration_ids") for v in r["definition"][field]}
            self.assertEqual(len(ids), 17)
            self.assertTrue(all(r["definition"]["priority_dataset"] is None for r in rows if r["scope"] == "Toyota-Venza"))
            self.assertTrue(all(r["provenance"]["table_page_one_based"] == 3 for r in rows))
            self.assertEqual(rows[1]["definition"]["previous_calibration_ids"], ["30677000", "30677100"])
            catalog.save(root / tc.FOLDER / review["document"]["file"], b"altered evidence")
            with patch.object(tc, "REVIEWS", file), self.assertRaisesRegex(ValueError, "integrity"):
                list(tc.records(root))

    def test_exact_filters_keep_roles_unknowns_and_duplicates_without_ECU_identity(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = tc.match(root, "Toyota-Camry", 2012, ["30677000", "UNKNOWN", "30677200", "30677000"], engine="2GR-FE", drivetrain="2WD")
            candidate = result["candidates"][0]
            self.assertEqual(candidate["unmatched_ID_observation_indices"], [1])
            self.assertEqual([r["index"] for r in candidate["matching_ID_observations"]], [0, 2, 3])
            self.assertEqual([r["source_role"] for r in candidate["matching_ID_observations"]], ["previous", "new_in_this_bulletin_revision", "previous"])
            self.assertFalse(result["installed_ECU_identity_verified"])
            self.assertFalse(result["update_eligibility_established"])
            self.assertEqual(tc.match(root, "Toyota-Camry", 2011, ["30677000"])["candidate_count"], 0)
            for kwargs in ({"engine": "2AR-FE"}, {"drivetrain": "AWD"}):
                self.assertEqual(tc.match(root, "Toyota-Camry", 2012, ["30677000"], **kwargs)["candidate_count"], 0)
            for value in ("30t05000", "30T05000 ", "030T05000"):
                self.assertEqual(tc.match(root, "Toyota-Venza", 2012, [value])["candidate_count"], 0)

    def test_DTC_rule_distinguishes_missing_target_other_codes_and_not_supplied(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            for dtcs, expected in ((None, "not_evaluated"), ([], "not_met_no_target_DTC"),
                                   (["P219A"], "observed_DTC_rule_met"), (["P219A", "P219B"], "observed_DTC_rule_met"),
                                   (["P219B", "P0300"], "not_met_other_DTCs_present")):
                with self.subTest(dtcs=dtcs):
                    result = tc.match(root, "Toyota-Sienna", 2013, ["30826000"], dtcs=dtcs)
                    self.assertEqual(result["candidates"][0]["DTC_rule_status"], expected)
                    self.assertFalse(result["programming_supported"])
            for args in ({"year": True}, {"calibration_ids": [30677000]}, {"calibration_ids": ["A\0B"]},
                         {"calibration_ids": []}, {"dtcs": ["p219a"]}, {"drivetrain": ""}):
                with self.subTest(args=args), self.assertRaises(ValueError):
                    tc.match(root, **{"dataset": "Toyota-Camry", "year": 2012, "calibration_ids": ["30677000"], **args})

    def test_context_and_materialized_context_keep_typed_references_and_no_metric_binding(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            with sqlite3.connect(root / "read-plans.sqlite3") as db:
                db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)")
            result = applicability.context(root, "Toyota-Sienna", 2013, limit=100)
            self.assertEqual(len(result["manufacturer_calibration_references"]), 2)
            self.assertEqual(result["metric_configuration_binding"], "not_established")
            self.assertFalse(result["catalog_ready"])
            self.assertEqual(applicability.context(root, "Toyota-Camry", 2014)["manufacturer_calibration_references"], [])
            with patch.object(catalog, "scope", return_value={"nameplates": ["Toyota-Sienna", "Toyota-Camry", "Toyota-Avalon"]}):
                summary = applicability.build(root)
            self.assertEqual(summary["counts"]["contexts_with_manufacturer_calibration_reference"], 4)
            with closing(sqlite3.connect(root / "vehicle-context.sqlite3")) as db:
                built = json.loads(db.execute("SELECT context FROM contexts WHERE dataset='Toyota-Sienna' AND year=2013").fetchone()[0])
            built.pop("build_input_sha256")
            self.assertEqual(result, built)

    def test_offline_stdio_decodes_then_matches_source_with_DTC_disqualifier(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            requests = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"}]
            for i, name, args in ((2, "diagnostic_decode_can_calibration", {"protocol": 6, "text": CAMRY_CAPTURE, "requested_pid": 4}),
                                  (3, "diagnostic_match_toyota_calibration", {"dataset": "Toyota-Camry", "year": 2012, "calibration_ids": ["30677000"], "dtcs": ["P219A", "P0300"]})):
                requests.append({"jsonrpc": "2.0", "id": i, "method": "tools/call", "params": {"name": name, "arguments": args}})
            proc = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)], input="".join(json.dumps(r) + "\n" for r in requests), capture_output=True, text=True, timeout=5, check=True)
            replies = [json.loads(s) for s in proc.stdout.splitlines()]
            self.assertTrue(all(not r["result"]["isError"] for r in replies[1:]))
            decoded, matched = [json.loads(r["result"]["content"][0]["text"]) for r in replies[1:]]
            self.assertEqual(decoded["capture"]["messages"][0]["calibration_information"]["records"][0]["calibration_id"], "30677000")
            self.assertEqual(matched["candidates"][0]["DTC_rule_status"], "not_met_other_DTCs_present")
            self.assertFalse(matched["update_eligibility_established"])


if __name__ == "__main__":
    unittest.main()
