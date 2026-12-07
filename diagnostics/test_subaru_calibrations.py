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
import xml.etree.ElementTree as ET

from diagnostics import applicability, catalog, mcp, subaru_calibrations as sc


def source_row(**overrides):
    row = dict(zip(sc.FIELDS, ("ECM", "2004", "Forester", "2.5L", "Turbo", "MT, AT", "FED, CAL", "UD-S222C", "P0172, P030X <Service Campaign WQD-40 only>", "None")))
    row.update(overrides)
    return row


class SubaruCalibrationTests(unittest.TestCase):
    def database(self, root):
        facts = [sc.fact(source_row(), 20, 3),
                 sc.fact(source_row(pack_number="UD-S222D"), 20, 4),
                 sc.fact(source_row(pack_number="22611AN061", specification="CANADA"), 21, 3),
                 sc.fact(source_row(year="2003", vehicle="Impreza", connector="E/G-2"), 16, 1)]
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for index, fact in enumerate(facts):
                row = {"kind": sc.KIND, "scope": fact["priority_dataset"], "key": str(index), "definition": fact,
                       "provenance": {"url": sc.URL, "page_one_based": fact["source_page_one_based"]}, "vehicle_verified": False}
                raw = json.dumps(row)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], raw, raw))
        return facts

    def test_facts_keep_identifiers_missing_years_and_blank_package_without_history_prose(self):
        item = sc.fact(source_row(year="2008, 2009", history="P0172, P030X, P030* <Service Campaign WQD-40 only>"), 4, 3)
        self.assertEqual(item["model_years"], [2008, 2009])
        self.assertEqual(item["transmission_source_tokens"], ["MT", "AT"])
        self.assertEqual(item["historical_issue_DTC_identifiers"], ["P0172"])
        self.assertEqual(item["historical_issue_DTC_wildcards"], ["P030*", "P030X"])
        self.assertEqual(item["historical_campaign_identifiers"], ["WQD-40"])
        self.assertNotIn("history", item["source_fields"])
        self.assertFalse(item["package_is_ECU_ROM_ID"])
        self.assertFalse(item["programming_supported"])
        blank = sc.fact(source_row(pack_number="", year="---", engine="WQD40", aspiration="WQD40"), 1, 1)
        self.assertEqual(blank["model_years"], [])
        self.assertIsNone(blank["engine_displacement_liters"])
        self.assertIn("source_package_number_blank", blank["issues"])
        self.assertEqual(blank["source_fields"]["pack_number"], "")
        self.assertEqual(sc.fact(source_row(vehicle="WRX"), 1, 1)["priority_dataset"], None)
        self.assertEqual(sc.fact(source_row(vehicle="XV Hybrid"), 1, 1)["priority_dataset"], None)
        with self.assertRaises(ValueError):
            sc.fact(source_row(year="2008,2008"), 1, 1)

    def test_actual_grid_cells_prevent_history_text_moving_between_unequal_rows(self):
        xs = [55 + 68 * i for i in range(11)]
        ys = [90, 112, 135, 220]
        svg = "<svg>"
        def rect(a, b, c, d):
            return f'<path fill="rgb(0%, 0%, 0%)" d="M {a} {b} L {c} {b} L {c} {d} L {a} {d} Z"/>'
        svg += "".join(rect(x, ys[0], x + .5, ys[-1]) for x in xs)
        svg += "".join(rect(xs[0], y, xs[-1], y + .5) for y in ys) + "</svg>"
        words = []
        def word(col, y, text):
            words.append(ET.Element("word", {"xMin": str(xs[col] + 2), "xMax": str(xs[col] + 50), "yMin": str(y), "yMax": str(y + 8)}))
            words[-1].text = text
        for col, field in enumerate(("Affected Unit", "Year", "Vehicle", "Engine", "Aspiration", "Transmission", "Specification", "Pack Number", "ProblemFixedHistory", "Necessary connector")):
            word(col, 96, field)
        for col, value in enumerate(source_row().values()):
            word(col, 119, value)
            word(col, 155, value)
        word(8, 207, "P0139")
        rows = sc.table_cells(svg, words)
        self.assertEqual(len(rows), 2)
        self.assertNotIn("P0139", rows[0]["history"])
        self.assertIn("P0139", rows[1]["history"])
        words[-1].set("xMax", str(xs[9] + 3))
        with self.assertRaisesRegex(ValueError, "crosses a cell boundary"):
            sc.table_cells(svg, words)
        with self.assertRaisesRegex(ValueError, "geometry"):
            sc.table_cells("<svg/>", [])

    def test_exact_filters_preserve_multiple_revisions_and_do_not_guess_currentness(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            arguments = {"dataset": "Subaru-Forester", "year": 2004, "engine_liters": 2.5,
                         "aspiration": "Turbo", "transmission": "MT", "specification": "FED", "unit": "ECM"}
            result = mcp.call("diagnostic_calibration_candidates", arguments, root)
            self.assertEqual(result["candidate_count"], 2)
            self.assertEqual([r["definition"]["source_fields"]["pack_number"] for r in result["candidates"]], ["UD-S222C", "UD-S222D"])
            self.assertFalse(result["update_eligibility_established"])
            self.assertFalse(result["installed_software_identity_established"])
            self.assertEqual(result["unspecified_filters"], ["pack_number"])
            result = sc.candidates(root, "Subaru-Forester", 2004, limit=1)
            self.assertEqual(result["candidate_count"], 2)
            self.assertTrue(result["truncated"])
            self.assertEqual(sc.candidates(root, "Subaru-Forester", 2004, specification="CANADA")["candidate_count"], 1)
            self.assertEqual(sc.candidates(root, "Subaru-Forester", 2004, transmission="5MT")["candidate_count"], 0)
            self.assertEqual(sc.candidates(root, "Subaru-Forester", 2004, pack_number="UD-S222")["candidate_count"], 0)
            self.assertEqual(sc.candidates(root, "Subaru-Forester", 2005)["candidate_count"], 0)
            for kwargs in ({"year": True}, {"year": 1999}, {"dataset": "../Subaru-Forester"}, {"engine_liters": float("nan")}, {"transmission": ""}, {"limit": 101}):
                with self.subTest(kwargs=kwargs), self.assertRaises(ValueError):
                    sc.candidates(root, **{"dataset": "Subaru-Forester", "year": 2004, **kwargs})

    def test_context_contains_year_scoped_references_excludes_Canada_and_keeps_metric_gap(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            with sqlite3.connect(root / "read-plans.sqlite3") as db:
                db.execute("CREATE TABLE plans(dataset TEXT,year INTEGER,command_id TEXT)")
            result = applicability.context(root, "Subaru-Forester", 2004)
            self.assertEqual(len(result["manufacturer_calibration_references"]), 2)
            self.assertEqual(result["metric_configuration_binding"], "not_established")
            self.assertFalse(result["catalog_ready"])
            self.assertEqual(applicability.context(root, "Subaru-Forester", 2005)["manufacturer_calibration_references"], [])
            with patch.object(catalog, "scope", return_value={"nameplates": ["Subaru-Forester"]}):
                summary = applicability.build(root)
            self.assertEqual(summary["counts"]["contexts_with_manufacturer_calibration_reference"], 1)
            with closing(sqlite3.connect(root / "vehicle-context.sqlite3")) as db:
                value = json.loads(db.execute("SELECT context FROM contexts WHERE year=2004").fetchone()[0])
            value.pop("build_input_sha256")
            self.assertEqual(value, applicability.context(root, "Subaru-Forester", 2004, limit=100))

    def test_snapshot_rejects_changed_evidence_without_network(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / sc.FOLDER
            data = b"test generated PDF placeholder"
            pdf_digest = hashlib.sha256(data).hexdigest()
            catalog.save(folder / (sc.NAME + ".pdf"), data)
            catalog.save(folder / "facts.json", {"facts": [sc.fact(source_row(), 20, 3)]})
            meta = {"id": "test", "url": sc.URL, "revision": sc.REVISION, "facts": 1, "reuse": "test-generated",
                    "hashes": {sc.NAME + ".pdf": pdf_digest, "facts.json": hashlib.sha256((folder / "facts.json").read_bytes()).hexdigest()}}
            catalog.save(folder / "snapshot.json", meta)
            with patch.object(sc, "PDF_SHA256", pdf_digest):
                self.assertEqual(len(list(sc.records(root))), 1)
                catalog.save(folder / (sc.NAME + ".pdf"), b"changed")
                with self.assertRaisesRegex(ValueError, "integrity"):
                    list(sc.records(root))

    def test_offline_stdio_configuration_filter(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "diagnostic_calibration_candidates", "arguments": {"dataset": "Subaru-Forester", "year": 2004, "transmission": "AT"}}}]
            process = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root)], input="".join(json.dumps(v) + "\n" for v in messages), text=True, capture_output=True, check=True, timeout=5)
            out = [json.loads(line) for line in process.stdout.splitlines()]
            self.assertFalse(out[1]["result"]["isError"])
            result = json.loads(out[1]["result"]["content"][0]["text"])
            self.assertEqual(result["candidate_count"], 2)
            self.assertFalse(result["programming_supported"])


if __name__ == "__main__":
    unittest.main()
