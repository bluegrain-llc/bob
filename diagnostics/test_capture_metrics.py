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

from diagnostics import capture_metrics as cm, captures, catalog, mcp, year_filters
from diagnostics.test_captures import OWNER, OTHER, document, encode


def formula(root, dataset="SAEJ1979", request=None, fmt=None):
    request = request or {"hdr": "7E0", "rax": "7E8", "cmd": {"01": "0C"}}
    source = {"commands": [{**request, "signals": [{"id": "RPM" if dataset == "SAEJ1979" else "TEMP", "name": "Generated source", "fmt": fmt or {"len": 16, "div": 4, "unit": "rpm"}}]}]}
    folder = root / "sources" / dataset
    payload = encode(source)
    license_data = b"Attribution-ShareAlike 4.0; generated test data"
    meta = {"dataset": dataset, "id": "obdb:" + dataset, "url": "https://example.invalid/generated-source", "commit": "1" * 40,
            "license": "CC-BY-SA-4.0", "license_url": "https://example.invalid/generated-license", "signals": 1, "commands": 1,
            "hashes": {"default.json": hashlib.sha256(payload).hexdigest(), "LICENSE": hashlib.sha256(license_data).hexdigest()}}
    catalog.save(folder / "default.json", payload)
    catalog.save(folder / "LICENSE", license_data)
    catalog.save(folder / "provenance.json", meta)
    catalog.build(root)
    return {"definition_dataset": dataset, "definition_pointer": "/commands/0/signals/0", "source_sha256": meta["hashes"]["default.json"]}


def selection(summary, **overrides):
    return {"capture_id": summary["capture_id"], "event_index": 2, "message_index": 0, **overrides}


class CaptureMetricTests(unittest.TestCase):
    def test_shared_formulas_and_private_captures_use_separate_roots(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            shared, private = root / 'catalog', root / 'private'
            shared.mkdir()
            src = formula(shared)
            doc = document()
            doc['vehicle']['year'] = 2027
            doc['vehicle']['reference'] = 'vehicle:33333333-3333-4333-8333-333333333333'
            summary = captures.retain(private, encode(doc))
            args = {**selection(summary), **src}
            decoded = mcp.call('diagnostic_capture_decode_metric', args, shared,
                               capture_owner=OWNER, capture_root=private)
            self.assertEqual(decoded['decoded']['value'], 1726)
            saved = cm.save(private, OWNER, catalog_root=shared, **args)
            self.assertEqual(cm.search(private, OWNER, catalog_root=shared, year=2027)[0]['derivation_id'], saved['derivation_id'])
            self.assertFalse((shared / 'captures').exists())
            self.assertFalse((shared / 'capture-metrics.sqlite3').exists())
            self.assertFalse((private / 'catalog.sqlite3').exists())
            with self.assertRaises(ValueError):
                mcp.call('diagnostic_capture_decode_metric', args, shared,
                         capture_owner=OTHER, capture_root=private)

    def test_reviewed_year_union_decodes_selected_reply_without_fitment_verdict(self):
        for rule in ({"from": 2015, "to": 2009, "years": [2012]}, {"from": 2010, "years": [2001]},
                     {"to": 2009, "years": [2012]}):
            with self.subTest(rule=rule), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                src = formula(root, "Toyota-Camry", {"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "filter": rule})
                doc = document()
                doc["events"][2].update(request="2182", text="7E8 04 61 82 1A F8", transmit_id="7E0")
                summary = captures.retain(root, encode(doc))
                result = mcp.call("diagnostic_capture_decode_metric", {**selection(summary), **src}, root, capture_owner=OWNER)
                self.assertEqual(result["status"], "decoded_source_candidate")
                self.assertEqual(result["decoded"]["value"], 1726)
                self.assertEqual(result["source_year_assessment"]["policy"], year_filters.POLICY)
                self.assertEqual(result["source_year_assessment"]["source_filter"], rule)
                self.assertEqual(result["year_filter_implementation_sha256"], hashlib.sha256(Path(year_filters.__file__).read_bytes()).hexdigest())
                self.assertEqual(result["metric_configuration_binding"], "not_established")
                self.assertFalse(result["programming_supported"])

    def test_new_filter_policy_does_not_reinterpret_saved_historical_result(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            rule = {"from": 2015, "to": 2009, "years": [2012]}
            src = formula(root, "Toyota-Camry", {"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "filter": rule})
            doc = document()
            doc["events"][2].update(request="2182", text="7E8 04 61 82 1A F8", transmit_id="7E0")
            summary = captures.retain(root, encode(doc))
            # Simulate a previously saved conservative result in generated data.
            old = {**year_filters.evaluate(rule, 2012), "policy": "generated_prior_policy",
                   "status": "source_year_filter_requires_review", "blocked": True, "predicate_allows_year": None}
            with patch.object(year_filters, "evaluate", return_value=old):
                historical = cm.save(root, OWNER, **selection(summary), **src)
            path = root / "capture-metrics" / (historical["derivation_id"] + ".json")
            before = path.read_bytes()
            current = cm.derive(root, OWNER, **selection(summary), **src)
            self.assertEqual(current["status"], "decoded_source_candidate")
            self.assertEqual(cm.search(root, OWNER)[0], historical)
            self.assertEqual(historical["status"], "blocked")
            self.assertEqual(before, path.read_bytes())

    def test_pinned_standard_RPM_formula_uses_selected_ECU_and_retains_identity_references(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root)
            doc = document()
            doc["events"][2]["text"] += "\n7E9 04 41 0C 0F A0"
            summary = captures.retain(root, encode(doc))
            first = cm.derive(root, OWNER, **selection(summary), **src)
            second = cm.derive(root, OWNER, **selection(summary, message_index=1), **src)
            self.assertEqual(first["decoded"]["value"], 1726)
            self.assertEqual(second["decoded"]["value"], 1000)
            self.assertEqual(second["ecu"], "7E9")
            self.assertEqual(first["source_year_status"], "source_year_unspecified")
            self.assertEqual(first["same_address_calibration_event_references"][0]["complete_reply_indices_from_same_address"], [0])
            self.assertEqual(first["same_address_calibration_event_references"][1]["complete_reply_indices_from_same_address"], [])
            self.assertFalse(first["trusted_measurement_validation"])
            self.assertEqual(first["metric_configuration_binding"], "not_established")
            self.assertIsNone(first["healthy_assessment"])
            self.assertFalse((root / "capture-metrics.sqlite3").exists())

    def test_standard_formula_does_not_adopt_template_CAN_addresses_for_legacy_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root)
            doc = document()
            doc["events"][2].update(protocol=2, text="48 6B 10 41 0C 1A F8 00")
            summary = captures.retain(root, encode(doc))
            result = cm.derive(root, OWNER, **selection(summary), **src)
            self.assertEqual(result["decoded"]["value"], 1726)
            self.assertFalse(result["legacy_checksum_verified"])
            self.assertIn("template_addresses_not_vehicle_binding", result["address_status"])
            self.assertEqual(result["same_address_calibration_event_references"], [])

    def test_vendor_formula_checks_dataset_year_CAN_addresses_and_debug_flags(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            req = {"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "filter": {"from": 2010, "to": 2014}, "dbg": True, "dbgfilter": {"to": 2011, "from": 2016}}
            src = formula(root, "Toyota-Camry", req, {"len": 16, "div": 256, "add": -40, "unit": "celsius"})
            doc = document()
            doc["events"][2].update(request="2182", text="7E8 04 61 82 52 00", transmit_id="7E0")
            summary = captures.retain(root, encode(doc))
            result = cm.derive(root, OWNER, **selection(summary), **src)
            self.assertEqual(result["decoded"]["value"], 42)
            self.assertEqual(result["source_year_status"], "within_source_year_claim")
            self.assertIn("source_debug_definition", result["warnings"])
            self.assertIn("source_debug_filter_present", result["warnings"])
            self.assertEqual(result["source_debug_year_assessment"]["status"], "outside_source_year_claim")
            for change, reason in (({"transmit_id": "7DF"}, "source_CAN_addressing_disagrees_or_is_missing"),
                                   ({"text": "7E9 04 61 82 52 00"}, "source_CAN_addressing_disagrees_or_is_missing")):
                changed = copy.deepcopy(doc)
                changed["events"][2].update(change)
                summary = captures.retain(root, encode(changed))
                blocked = cm.derive(root, OWNER, **selection(summary), **src)
                self.assertIn(reason, blocked["blocked_reasons"])
                self.assertIsNone(blocked["decoded"])
            for change, reason in (({"year": 2000}, "outside_source_year_claim"), ({"dataset": "Ford-F-150"}, "definition_dataset_differs_from_claimed_vehicle")):
                changed = copy.deepcopy(doc)
                changed["vehicle"].update(change)
                summary = captures.retain(root, encode(changed))
                self.assertIn(reason, cm.derive(root, OWNER, **selection(summary), **src)["blocked_reasons"])

    def test_29bit_source_address_expansion_keeps_protocol_layout_explicit(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root, "Toyota-Camry", {"hdr": "DA10", "rax": "10", "cmd": {"22": "1234"}}, {"len": 16, "unit": "scalar"})
            doc = document()
            doc["events"][2].update(protocol=7, request="221234", text="18DAF110 05 62 12 34 00 2A", transmit_id="18DA10F1")
            summary = captures.retain(root, encode(doc))
            self.assertEqual(cm.derive(root, OWNER, **selection(summary), **src)["decoded"]["value"], 42)

    def test_source_null_and_encoding_range_status_are_not_health_verdicts(self):
        for raw, fmt, status, value in (("FF FF", {"len": 16, "div": 4, "nullmax": 16383.5, "unit": "rpm"}, "source_null", None),
                                        ("1A F8", {"len": 16, "div": 4, "max": 1000, "unit": "rpm"}, "outside_source_encoding_range", 1726)):
            with self.subTest(status=status), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                src = formula(root, fmt=fmt)
                doc = document()
                doc["events"][2]["text"] = "7E8 04 41 0C " + raw
                summary = captures.retain(root, encode(doc))
                result = cm.derive(root, OWNER, **selection(summary), **src)
                self.assertEqual(result["decoded"]["status"], status)
                self.assertEqual(result["decoded"]["value"], value)
                self.assertIsNone(result["healthy_assessment"])
                self.assertFalse(result["vehicle_verified"])

    def test_missing_session_extension_and_excluded_years_stay_blocked(self):
        for req, reason in (({"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "din": "03"}, "source_diagnostic_session_evidence_missing"),
                            ({"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "filter": {"from": 2015, "to": 2009}}, "outside_source_year_claim"),
                            ({"hdr": "7E0", "rax": "7E8", "cmd": {"21": "82"}, "filter": {"from": 2015, "years": [2009]}}, "outside_source_year_claim")):
            with self.subTest(reason=reason), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                src = formula(root, "Toyota-Camry", req)
                doc = document()
                doc["events"][2].update(request="2182", text="7E8 04 61 82 1A F8", transmit_id="7E0")
                summary = captures.retain(root, encode(doc))
                self.assertIn(reason, cm.derive(root, OWNER, **selection(summary), **src)["blocked_reasons"])
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root, "Toyota-Camry", {"hdr": "750", "rax": "758", "eax": "2A", "cmd": {"21": "16"}})
            doc = document()
            doc["events"][2].update(request="2116", text="758 F1 04 61 16 1A F8", transmit_id="750", receive_extension=241)
            summary = captures.retain(root, encode(doc))
            self.assertIn("outgoing_extension_evidence_not_retained", cm.derive(root, OWNER, **selection(summary), **src)["blocked_reasons"])

    def test_duplicate_positive_negative_wrong_and_truncated_replies_are_not_silently_selected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root)
            doc = document()
            doc["events"][2]["text"] = "7E8 04 41 0C 1A F8\n7E8 04 41 0C 0F A0\n7E9 03 7F 01 11\n7EA 03 41 0D 10\n7EB 03 41 0C 10\n7EC 10 0A 41 0C 00 00 00 00"
            summary = captures.retain(root, encode(doc))
            first = cm.derive(root, OWNER, **selection(summary), **src)
            self.assertEqual(first["matching_reply_count_in_event"], 2)
            self.assertFalse(first["event_capture_complete"])
            self.assertEqual(first["incomplete_stream_count"], 1)
            self.assertEqual(cm.derive(root, OWNER, **selection(summary, message_index=1), **src)["decoded"]["value"], 1000)
            for index in (2, 3, 4):
                result = cm.derive(root, OWNER, **selection(summary, message_index=index), **src)
                self.assertEqual(result["status"], "blocked")
                self.assertIsNone(result["decoded"])
            for index in (-1, 5, True):
                with self.assertRaises(ValueError):
                    cm.derive(root, OWNER, **selection(summary, message_index=index), **src)

    def test_snapshot_license_and_cached_formula_tampering_fail_without_network(self):
        for file in ("default.json", "LICENSE", "compiled"):
            with self.subTest(file=file), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                src = formula(root)
                summary = captures.retain(root, encode(document()))
                if file == "compiled":
                    with sqlite3.connect(root / "catalog.sqlite3") as db:
                        raw = json.loads(db.execute("SELECT definition FROM definitions").fetchone()[0])
                        raw["signal"]["fmt"]["div"] = 8
                        db.execute("UPDATE definitions SET definition=?", (json.dumps(raw),))
                else:
                    path = root / "sources/SAEJ1979" / file
                    path.write_bytes(path.read_bytes() + b" ")
                with self.assertRaisesRegex(ValueError, "integrity|disagrees"):
                    cm.derive(root, OWNER, **selection(summary), **src)
                self.assertFalse((root / "capture-metrics.sqlite3").exists())

    def test_saved_derived_evidence_is_idempotent_private_and_detects_index_and_raw_corruption(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root)
            summary = captures.retain(root, encode(document()))
            selectors = {**selection(summary), **src}
            result = cm.save(root, OWNER, **selectors)
            self.assertEqual(result, cm.save(root, OWNER, **selectors))
            self.assertEqual(cm.search(root, OWNER), [result])
            self.assertEqual(cm.search(root, OTHER), [])
            self.assertEqual(cm.search(root, OWNER, query="RPM", dataset="Toyota-Camry", year=2012), [result])
            self.assertEqual(cm.search(root, OWNER, query="% OR 1=1"), [])
            self.assertEqual((root / "capture-metrics.sqlite3").stat().st_mode & 0o777, 0o600)
            with self.assertRaises(ValueError):
                cm.derive(root, OTHER, **selectors)
            with sqlite3.connect(root / "capture-metrics.sqlite3") as db:
                db.execute("UPDATE measurements SET result='{}'")
            with self.assertRaisesRegex(ValueError, "integrity"):
                cm.search(root, OWNER)
            cm.save(root, OWNER, **selectors)
            raw_path = root / "captures" / (summary["capture_id"] + ".json")
            raw_path.write_bytes(raw_path.read_bytes() + b" ")
            with self.assertRaisesRegex(ValueError, "integrity"):
                cm.search(root, OWNER)

    def test_owner_scoped_MCP_decode_is_read_only_and_operator_CLI_can_save(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src = formula(root)
            summary = captures.retain(root, encode(document()))
            args = {**selection(summary), **src}
            result = mcp.call("diagnostic_capture_decode_metric", args, root, capture_owner=OWNER)
            self.assertEqual(result["decoded"]["value"], 1726)
            self.assertFalse((root / "capture-metrics.sqlite3").exists())
            for owner in (None, OTHER):
                with self.assertRaises(ValueError):
                    mcp.call("diagnostic_capture_decode_metric", args, root, capture_owner=owner)
            command = [sys.executable, "-m", "diagnostics.capture_metrics", "--root", str(root), "derive", summary["capture_id"], "--owner", OWNER, "--event-index", "2", "--message-index", "0", "--definition-dataset", src["definition_dataset"], "--definition-pointer", src["definition_pointer"], "--source-sha256", src["source_sha256"], "--save"]
            proc = subprocess.run(command, capture_output=True, text=True, check=True, timeout=5)
            saved = json.loads(proc.stdout)
            self.assertEqual(mcp.call("diagnostic_capture_measurements", {}, root, capture_owner=OWNER), [saved])


if __name__ == "__main__":
    unittest.main()
