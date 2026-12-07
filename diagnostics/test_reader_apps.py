import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, reader_apps


class ReaderAppReferenceTests(unittest.TestCase):
    def test_unit_routes_keep_unknown_year_bus_session_and_inferred_response(self):
        profile = {"name": "ford-focus", "bus": {"id_bits": 11, "bitrate": 500000},
                   "diagnostics": {"protocol": "uds", "session": 1},
                   "units": {"abs": {"request": 0x760, "response": 0x768,
                                     "description": "ABS", "source": "Generated route claim"}}}
        row = list(reader_apps.unit_routes(profile, {"license": "generated"}))[0]
        self.assertEqual(row["definition"]["transmit_id"], "760")
        self.assertEqual(row["definition"]["receive_id"], "768")
        self.assertIsNone(row["definition"]["model_year_scope"])
        for field in ("bus_assignment_established", "session_requirement_established", "response_route_observed", "auto_execute"):
            self.assertFalse(row["definition"][field])
        self.assertFalse(row["vehicle_verified"])

    def test_unreviewed_module_profile_and_invalid_addresses_are_rejected(self):
        profile = {"name": "ford-focus", "bus": {"id_bits": 11, "bitrate": 500000},
                   "units": {"abs": {"request": 0x760, "response": 0x768}}}
        for value in (True, -1, 0x800, "760"):
            profile["units"]["abs"]["request"] = value
            with self.assertRaises(ValueError):
                list(reader_apps.unit_routes(profile, {}))
        profile["name"] = "all-ford"
        with self.assertRaises(ValueError):
            list(reader_apps.unit_routes(profile, {}))

    def prepare(self, root):
        package = root / "package"
        evidence = b"Generated vendor reference; no vehicle data"
        spec = {"filename": "features.html", "url": "https://example.invalid/features", "sha256": hashlib.sha256(evidence).hexdigest()}
        catalog.save(package / "sources.json", {"sources": [{"id": "test-reader", "url": spec["url"], "evidence_documents": [spec], "reuse": "Generated facts only"}]})
        catalog.save(package / "reader-app-reviews.json", {"schema_version": 1, "reviewed_at": "2026-12-07", "reviews": [{"id": "test-review", "source_id": "test-reader", "application": "Test reader", "scope": "Application feature", "facts": {"BLE": "Requires specific software support"}, "evidence_filenames": ["features.html"], "limits": "No fitment established"}]})
        return package, root / "reader-app-references/test-reader/features.html", evidence

    def test_fact_provenance_and_integrity_not_metric_coverage(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            package, path, evidence = self.prepare(root)
            catalog.save(path, evidence)
            with patch.object(catalog, "PACKAGE", package):
                rows = list(reader_apps.records(root))
                self.assertEqual(rows[0]["kind"], "reader_app_capability_reference")
                self.assertFalse(rows[0]["vehicle_verified"])
                self.assertEqual(rows[0]["provenance"]["evidence"][0]["sha256"], hashlib.sha256(evidence).hexdigest())
                path.write_bytes(b"changed vendor content")
                with self.assertRaisesRegex(ValueError, "integrity"):
                    list(reader_apps.records(root))

    def test_absent_optional_snapshot_and_partial_snapshot_are_distinct(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            package, path, _ = self.prepare(root)
            with patch.object(catalog, "PACKAGE", package):
                self.assertEqual(list(reader_apps.records(root)), [])
                path.parent.mkdir(parents=True)
                with self.assertRaisesRegex(ValueError, "evidence file"):
                    list(reader_apps.records(root))

    def test_fetch_checks_pin_before_publication_and_preserves_existing_snapshot(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            package, path, evidence = self.prepare(root)
            with patch.object(catalog, "PACKAGE", package), patch.object(catalog, "download", return_value=b"new content"):
                with self.assertRaisesRegex(ValueError, "Vendor page changed"):
                    list(reader_apps.records(root, fetch=True))
                self.assertFalse(path.exists())
            with patch.object(catalog, "PACKAGE", package), patch.object(catalog, "download", return_value=evidence) as network:
                self.assertEqual(len(list(reader_apps.records(root, fetch=True))), 1)
                self.assertEqual(path.read_bytes(), evidence)
                network.assert_called_once()
                self.assertEqual(len(list(reader_apps.records(root, fetch=True))), 1)
                network.assert_called_once()

    def test_literal_vehicle_scope_is_distinct_and_invalid_years_are_not_coerced(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            package, path, evidence = self.prepare(root)
            catalog.save(path, evidence)
            catalog.save(package / "scope.json", {"nameplates": ["Nissan-Altima"]})
            review_path = package / "reader-app-reviews.json"
            import json
            review = json.loads(review_path.read_text())
            row = review["reviews"][0]
            row["kind"] = "reader_app_vehicle_scope_reference"
            row["vehicle_scope"] = {"dataset": "Nissan-Altima", "model_years": [2000], "engine": None, "market": "unspecified"}
            catalog.save(review_path, review)
            with patch.object(catalog, "PACKAGE", package):
                result = list(reader_apps.records(root))[0]
                self.assertEqual(result["kind"], "reader_app_vehicle_scope_reference")
                self.assertIsNone(result["definition"]["vehicle_scope"]["engine"])
                self.assertEqual(result["definition"]["vehicle_scope"]["market"], "unspecified")
                row["vehicle_scope"]["model_years"] = ["2000"]
                catalog.save(review_path, review)
                with self.assertRaisesRegex(ValueError, "literal reader-app"):
                    list(reader_apps.records(root))
