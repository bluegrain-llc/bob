import hashlib
import json
import sqlite3
from pathlib import Path
import tempfile
import unittest

from diagnostics import catalog, commands, fixtures, mcp, plans
from diagnostics import test_diagnostics as test_support


class FixtureTests(unittest.TestCase):
    def test_rebuilt_formula_cannot_inherit_an_older_passing_replay(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.filtered_plan(root, {"from": 2018})
            with sqlite3.connect(root / 'catalog.sqlite3') as db:
                rowid, raw = db.execute('SELECT rowid,definition FROM definitions LIMIT 1').fetchone()
                definition = json.loads(raw)
                definition['signal']['fmt']['add'] = 999
                db.execute('UPDATE definitions SET definition=? WHERE rowid=?', (json.dumps(definition), rowid))
            with self.assertRaisesRegex(ValueError, 'formula snapshot'):
                plans.build(root)
            self.assertEqual(len(plans.search(root, 'Honda-Civic', 2018)), 1)
    def test_metadata_inventory_retains_identity_leads_without_binding_other_cases(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / "fixtures/Honda-Civic"
            name = "tests/test_cases/2018/commands/7E0.0904.yaml"
            payload = b'command_id: 7E0.0904\nengine: source-claim\ntest_cases:\n- response: 7E8 03 49 04 01\n  expected_values: {}\n  capture_session: example\n'
            catalog.save(folder / name, payload)
            manifest = {"dataset": "Honda-Civic", "commit": "0" * 40, "status": "fixtures_imported", "hashes": {name: hashlib.sha256(payload).hexdigest()}}
            catalog.save(folder / "manifest.json", manifest)
            result = fixtures.metadata_audit(root)
            self.assertEqual(result["counts"], {"files": 1, "response_cases": 1})
            self.assertEqual(result["mode09_files"], 1)
            self.assertEqual(result["unreviewed_metadata_field_locations"], 2)
            self.assertEqual(result["engine_ECU_metric_bindings_established"], 0)
            report = json.loads((root / "fixture-metadata-audit.json").read_text())
            self.assertEqual(report["unreviewed_metadata_fields"][1]["pointer"], "/test_cases/0")
            catalog.save(folder / name, payload + b"\n")
            with self.assertRaisesRegex(ValueError, "integrity failure"):
                fixtures.metadata_audit(root)
            manifest["hashes"] = {"../outside.yaml": "0" * 64}
            catalog.save(folder / "manifest.json", manifest)
            with self.assertRaisesRegex(ValueError, "Invalid fixture metadata path"):
                fixtures.metadata_audit(root)

    def test_yaml_retains_hex_and_never_constructs_tagged_objects(self):
        data = fixtures.load_yaml(b'command_id: "7E0.7E8.221234"\ntest_cases:\n- response: 001234\n  expected_values: {X: 0}\n')
        self.assertEqual(data["test_cases"][0]["response"], "001234")
        self.assertEqual(data["test_cases"][0]["expected_values"]["X"], "0")
        self.assertEqual(fixtures.load_yaml(b'!!python/object/apply:os.system ["echo should_not_run"]'), ["echo should_not_run"])
        with self.assertRaises(ValueError):
            fixtures.load_yaml(b'x: &x [*x]')

    def test_audit_exact_source_example_and_mismatch(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            test_support.CatalogTests().make_snapshot(root)
            catalog.build(root)
            path = "tests/test_cases/2018/commands/7E0.7E8.221234|f=2018-.yaml"
            payload = b'command_id: 7E0.7E8.221234|f=2018-\ntest_cases:\n- expected_values: {TEST_TEMP: 60}\n  response: 7E8 04 62 12 34 64\n- expected_values: {TEST_TEMP: 61}\n  response: 7E8 04 62 12 34 64\n'
            folder = root / "fixtures" / "Honda-Civic"
            catalog.save(folder / path, payload)
            manifest = {"dataset": "Honda-Civic", "commit": "0" * 40, "license": "test-fixture", "hashes": {path: hashlib.sha256(payload).hexdigest()}}
            catalog.save(folder / "manifest.json", manifest)
            result = fixtures.audit(root)
            self.assertEqual(result["counts"], {"matched": 1, "unmatched": 1})
            evidence = fixtures.query(root, "Honda-Civic", 2018)
            self.assertEqual(evidence[0]["results"][0]["matching_definition_pointers"], ["/commands/0/signals/0"])
            self.assertEqual(evidence[1]["results"][0]["status"], "mismatch_or_unsupported")
            self.assertEqual(evidence[0]["evidence_type"], "upstream_fixture_replayed_not_vehicle_test_here")
            self.assertFalse(json.loads((root / "fixture-audit.json").read_text())["catalog_goal_completed"])
            summary = plans.build(root)
            self.assertEqual(summary["counts"]["enhanced_metric_year_candidates"], 1)
            plan = mcp.call("diagnostic_read_plans", {"dataset": "Honda-Civic", "year": 2018, "query": "temperature"}, root)[0]
            self.assertEqual(plan["read_request"], {"hex": "221234", "transmit_id": "7E0", "receive_id": "7E8"})
            self.assertEqual(plan["evidence"]["nonnull_passing_examples"], 1)
            self.assertEqual(plan["evidence"]["observed_receive_ids"], ["7E8"])
            self.assertIn("source_debug_command", plan["warnings"])
            self.assertIn("some_command_examples_did_not_replay_cleanly", plan["warnings"])
            self.assertFalse(plan["auto_execute"])
            self.assertIsNone(plan["adapter"]["bitrate"])
            self.assertEqual(plans.search(root, "Honda-Civic", 2000), [])
            self.assertEqual(plans.search(root, "Honda-Civic", 2018, "%"), [])
            (folder / path).write_bytes(payload + b"# changed")
            with self.assertRaisesRegex(ValueError, "integrity"):
                fixtures.audit(root)
            # A failed rebuild must leave the previous complete evidence usable.
            self.assertEqual(len(fixtures.query(root, "Honda-Civic", 2018)), 2)

    def test_invalid_capture_does_not_discard_later_cases(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            test_support.CatalogTests().make_snapshot(root)
            catalog.build(root)
            path = "tests/test_cases/2018/commands/7E0.7E8.221234|f=2018-.yaml"
            payload = b'command_id: 7E0.7E8.221234|f=2018-\ntest_cases:\n- expected_values: {TEST_TEMP: 60}\n  response: invalid\n- expected_values: {TEST_TEMP: 60}\n  response: 7E8 04 62 12 34 64\n'
            folder = root / "fixtures" / "Honda-Civic"
            catalog.save(folder / path, payload)
            catalog.save(folder / "manifest.json", {"dataset": "Honda-Civic", "commit": "0" * 40, "license": "test-fixture", "hashes": {path: hashlib.sha256(payload).hexdigest()}})
            result = fixtures.audit(root)
            self.assertEqual(result["counts"], {"capture_parse_error": 1, "matched": 1})
            self.assertEqual(len(fixtures.query(root, "Honda-Civic", 2018)), 2)

    def test_qualifiers_are_exact_and_honda_addresses_expand(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = test_support.CatalogTests().make_snapshot(root)
            source = json.loads((folder / "default.json").read_text())
            source["commands"][0].update(hdr="DA10", rax="10", fcm1=True, tmo=100)
            payload = json.dumps(source).encode()
            (folder / "default.json").write_bytes(payload)
            meta = json.loads((folder / "provenance.json").read_text())
            meta["hashes"]["default.json"] = hashlib.sha256(payload).hexdigest()
            catalog.save(folder / "provenance.json", meta)
            catalog.build(root)
            manifest = {"dataset": "Honda-Civic", "commit": "0" * 40, "license": "test-fixture", "hashes": {}}
            for suffix in ("t=64,fc=1,f=2018-", "t=64,fc=1,f=2019-", "e=10"):
                cid = "DA10.10.221234|" + suffix
                path = f"tests/test_cases/2018/commands/{cid}.yaml"
                payload = f"command_id: {cid}\ntest_cases:\n- expected_values: {{TEST_TEMP: 60}}\n  response: 18DAF110 04 62 12 34 64\n".encode()
                catalog.save(root / "fixtures" / "Honda-Civic" / path, payload)
                manifest["hashes"][path] = hashlib.sha256(payload).hexdigest()
            catalog.save(root / "fixtures" / "Honda-Civic" / "manifest.json", manifest)
            self.assertEqual(fixtures.audit(root)["counts"], {"matched": 1, "unmatched": 1, "unsupported_addressing_or_protocol": 1})
            evidence = fixtures.query(root, "Honda-Civic", 2018, "DA10.10.221234|t=64,fc=1,f=2018-")[0]
            self.assertEqual(evidence["addressing"]["transmit_id"], "18DA10F1")
            self.assertEqual(evidence["addressing"]["receive_id"], "18DAF110")

    def test_identity_retains_year_union_and_transport(self):
        request = {"hdr": "7D2", "rax": "7DA", "cmd": {"22": "1F0D"}, "fcm1": True,
                   "tmo": "64", "filter": {"from": 2020, "to": 2008, "years": [2012, 2010]}}
        self.assertEqual(commands.identity(request), "7D2.7DA.221F0D|t=64,fc=1,f=2020-;-2008;2010;2012")
        for cid in ("7D2.7DA.221F0D|unknown=1", "7D2.7DA.221F0D|e=GG", "FFF.7DA.221F0D", "7D2.7DA.221F0D|fc=1,fc=1"):
            with self.assertRaises(ValueError):
                commands.capture_addressing(cid)

    def filtered_plan(self, root, rule):
        folder = test_support.CatalogTests().make_snapshot(root)
        source = json.loads((folder / "default.json").read_text())
        source["commands"][0]["filter"] = rule
        source["commands"][0]["dbgfilter"] = {"from": 2020, "to": 2015}
        payload = json.dumps(source).encode()
        meta = json.loads((folder / "provenance.json").read_text())
        meta["hashes"]["default.json"] = hashlib.sha256(payload).hexdigest()
        catalog.save(folder / "default.json", payload)
        catalog.save(folder / "provenance.json", meta)
        catalog.build(root)
        cid = commands.identity({k: v for k, v in source["commands"][0].items() if k != "signals"})
        path = f"tests/test_cases/2018/commands/{cid}.yaml"
        fixture = f"command_id: {cid}\ntest_cases:\n- expected_values: {{TEST_TEMP: 60}}\n  response: 7E8 04 62 12 34 64\n".encode()
        folder = root / "fixtures/Honda-Civic"
        catalog.save(folder / path, fixture)
        catalog.save(folder / "manifest.json", {"dataset": "Honda-Civic", "commit": "0" * 40,
                     "license": "test-fixture", "hashes": {path: hashlib.sha256(fixture).hexdigest()}})
        fixtures.audit(root)
        summary = plans.build(root)
        return plans.search(root, "Honda-Civic", 2018)[0], summary

    def test_read_plan_explains_year_union_without_expanding_year_coverage(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            plan, summary = self.filtered_plan(root, {"from": 2020, "to": 2015, "years": [2018]})
            self.assertEqual(plan["source_year_assessment"]["status"], "within_source_year_claim")
            self.assertEqual(plan["source_year_assessment"]["matching_components"], ["explicit_year"])
            self.assertEqual(plan["source_debug_year_assessment"]["status"], "outside_source_year_claim")
            self.assertFalse(plan["source_year_assessment"]["vehicle_fitment_verified"])
            self.assertFalse(plan["auto_execute"])
            self.assertEqual(summary["source_year_assessments"], {"within_source_year_claim": 1})
            self.assertEqual(plans.search(root, "Honda-Civic", 2020), [])

    def test_passing_fixture_outside_source_year_is_retained_with_explicit_warning(self):
        with tempfile.TemporaryDirectory() as temp:
            plan, summary = self.filtered_plan(Path(temp), {"from": 2020, "to": 2022})
            self.assertEqual(plan["evidence"]["nonnull_passing_examples"], 1)
            self.assertEqual(plan["source_year_assessment"]["status"], "outside_source_year_claim")
            self.assertIn("outside_source_year_claim", plan["warnings"])
            self.assertFalse(plan["auto_execute"])
            self.assertEqual(summary["source_year_assessments"], {"outside_source_year_claim": 1})

    def test_extended_and_unspecified_receive_addresses_are_explicit(self):
        toyota = commands.capture_addressing("750.758.2116|t=96,e=2A,ta=2A,fc=1,f=2013-")
        self.assertEqual((toyota["transmit_extension"], toyota["receive_extension"]), (0x2A, 0x2A))
        bmw = commands.capture_addressing("6F1.612.22400B|e=12,fc=1")
        self.assertEqual(bmw["receive_extension"], 0xF1)
        self.assertIsNone(commands.capture_addressing("7E0.2211A1")["receive_id"])
        fixed = commands.capture_addressing("DA18.18.220503|ta=40,fc=1,c=1A")
        self.assertEqual((fixed["transmit_id"], fixed["receive_id"]), ("1ADA1840", "1ADA4018"))

    def test_read_plans_preserve_extensions_and_do_not_invent_missing_receiver(self):
        for extended in (True, False):
            with self.subTest(extended=extended), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                folder = test_support.CatalogTests().make_snapshot(root)
                source = json.loads((folder / "default.json").read_text())
                command = source["commands"][0]
                if extended:
                    command.update(hdr="750", rax="758", eax="2A", tst="2A", fcm1=True)
                else:
                    del command["rax"]
                payload = json.dumps(source).encode()
                (folder / "default.json").write_bytes(payload)
                meta = json.loads((folder / "provenance.json").read_text())
                meta["hashes"]["default.json"] = hashlib.sha256(payload).hexdigest()
                catalog.save(folder / "provenance.json", meta)
                catalog.build(root)
                cid = commands.identity({k: v for k, v in command.items() if k != "signals"})
                path = f"tests/test_cases/2018/commands/{cid}.yaml"
                capture = "7582A0462123464" if extended else "7E80462123464"
                data = f"command_id: {cid}\ntest_cases:\n- expected_values: {{TEST_TEMP: 60}}\n  response: {capture}\n".encode()
                fixture_folder = root / "fixtures" / "Honda-Civic"
                catalog.save(fixture_folder / path, data)
                catalog.save(fixture_folder / "manifest.json", {"dataset": "Honda-Civic", "commit": "0" * 40, "license": "test-fixture", "hashes": {path: hashlib.sha256(data).hexdigest()}})
                self.assertEqual(fixtures.audit(root)["counts"], {"matched": 1})
                plans.build(root)
                plan = plans.search(root, "Honda-Civic", 2018)[0]
                if extended:
                    self.assertEqual(plan["read_request"]["transmit_extension"], 42)
                    self.assertEqual(plan["read_request"]["receive_extension"], 42)
                    self.assertTrue(plan["read_request"]["force_flow_control"])
                    self.assertEqual(plan["adapter"]["current_tcp_driver_transport_gaps"], [])
                    result = mcp.call("diagnostic_decode_elm", {"text": capture, "protocol": 6, "request": "221234", "receive_extension": 42}, root)
                    self.assertEqual(result["messages"][0]["signal_bytes"], "64")
                else:
                    self.assertIsNone(plan["read_request"]["receive_id"])
                    self.assertEqual(plan["evidence"]["observed_receive_ids"], ["7E8"])
                    self.assertIn("explicit_enhanced_receive_id_missing", plan["adapter"]["current_tcp_driver_transport_gaps"])

    def test_negative_support_claim_is_preserved_in_read_plan(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            test_support.CatalogTests().make_snapshot(root)
            catalog.build(root)
            folder = root / "fixtures" / "Honda-Civic"
            cid = "7E0.7E8.221234|f=2018-"
            files = {
                f"tests/test_cases/2018/commands/{cid}.yaml": f"command_id: {cid}\ntest_cases:\n- expected_values: {{TEST_TEMP: 60}}\n  response: 7E8 04 62 12 34 64\n".encode(),
                "tests/test_cases/2018/command_support.yaml": f"model_year: 2018\nunsupported_commands_by_ecu:\n  7E0:\n  - {cid}\n".encode()}
            for path, data in files.items():
                catalog.save(folder / path, data)
            catalog.save(folder / "manifest.json", {"dataset": "Honda-Civic", "commit": "0" * 40, "license": "test-fixture", "hashes": {p: hashlib.sha256(d).hexdigest() for p, d in files.items()}})
            fixtures.audit(root)
            self.assertEqual(plans.build(root)["support_report_claims"], 1)
            plan = plans.search(root, "Honda-Civic", 2018)[0]
            self.assertIn("upstream_unsupported_report_for_this_year", plan["warnings"])
            self.assertEqual(plan["evidence"]["support_reports"][0]["status"], "unsupported")


if __name__ == "__main__":
    unittest.main()
