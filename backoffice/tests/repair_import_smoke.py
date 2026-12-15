"""Synthetic licensed import and interruption checks used by the backoffice smoke test."""

from hashlib import sha256
from base64 import b64encode
from copy import deepcopy
import json
from pathlib import Path
import select
import subprocess
from threading import Event, Thread
import time
from urllib.parse import urlencode
import uuid
import urllib.error
from http.client import RemoteDisconnected


FILE = "approved_import_file"
API = "authorized_api_response"
OPERATION = "head-gasket"
STAGE = "/stages/procedures"
FIXTURE = Path(__file__).parent / "fixtures" / "provider-procedure.json"


def document(revision, title="Synthetic head-gasket procedure"):
    procedure = json.loads(FIXTURE.read_text())
    procedure["provenance"]["revision"] = revision
    procedure["title"] = title
    return procedure


def source_policy(revision=1, *, file=False, api=False, raw=False, active=True):
    return {
        "revision": revision, "status": "active" if active else "inactive",
        "license": "Synthetic permission for the smoke test",
        "retain_raw": raw, "retain_derived": active, "publish": active,
        "procedure_file": file, "procedure_api": api,
    }


class RepairImports:
    def __init__(self, request, main_origin, objects, calls, replies, gemini_requests, database, storage_controls):
        self.request = request
        self.main_origin = main_origin
        self.objects = objects
        self.calls = calls
        self.replies = replies
        self.gemini_requests = gemini_requests
        self.storage_controls = storage_controls
        self.psql = ["psql", database, "-XqAt", "-v", "ON_ERROR_STOP=1"]

    def staff(self, path, expected=200, **kwargs):
        return self.request(path, expected, actor="staff", **kwargs)

    def vehicle(self, engine, context="ENGINE-A", transmission="GEARBOX-A", date="2024-05-01", expected=200):
        selection = {
            "id": "", "year": "2024", "make": "Example Motors", "model": "Model A",
            "type": "Car", "market": "United States", "build_date": date,
            "context": [context],
        }
        if engine:
            selection["repair_variant"] = {"engine": engine, "transmission": transmission,
                                           "generation": "GEN-A", "drivetrain": "DRIVE-A",
                                           "body": "BODY-A", "ecu": "ECU-A",
                                           "production": {"factory": "PLANT-A"}}
        response = self.staff("/api/vehicles", expected, body=selection)
        return response["id"] if expected == 200 else response

    def add_source(self, name, vehicle=None, stage="procedures"):
        return self.staff("/api/sources", body={
            "name": name, "status": "inactive", "mode": "Import",
            "reason": "Synthetic material", "stage": stage, "vehicle": vehicle,
        })["id"]

    def set_source(self, source, policy, expected=204):
        return self.staff("/api/sources/" + source, expected, body=policy)

    def start(self, source, vehicle, payload=None, *, operation=OPERATION, run=None,
              expected=200, timeout=3, stage=None):
        run = run or str(uuid.uuid4())
        route = FILE if payload is not None else API
        fields = dict(id=run, vehicle=vehicle, source_id=source, operation=operation, delivery=route)
        if stage:
            fields["stage"] = stage
        query = urlencode(fields)
        body = payload if isinstance(payload, bytes) else json.dumps(payload).encode() if payload is not None else b""
        result = self.staff("/api/repair-imports?" + query, expected, body=body, timeout=timeout)
        if expected != 200:
            return result
        assert result["id"] == run
        self.last_start_status = result["status"]
        self.archive_restored = result.get("archive_restored", False)
        return run

    def job(self, vehicle, run, status):
        path = f"/api/vehicles/{vehicle}/onboarding"
        for _ in range(80):
            snapshot = self.staff(path)
            attempt = next(r for r in snapshot["runs"] if r["id"] == run)["jobs"][0]
            if attempt["status"] == status:
                return attempt
            assert attempt["status"] != "failed", attempt
            time.sleep(0.1)
        raise AssertionError((run, status, attempt))

    def result(self, run, stage=STAGE):
        return self.staff(f"/api/runs/{run}{stage}/review")["result"]

    def review(self, run, accept, expected=204, stage=STAGE):
        return self.staff(f"/api/runs/{run}{stage}/review", expected, body={"accept": accept})

    def publish(self, run, expected=200):
        return self.staff(f"/api/runs/{run}/publish", expected, method="POST")

    def search(self, vehicle, expected=200, query=""):
        return self.request(f"/v1/vehicle-information/{vehicle}?stage=procedures&q={query}",
                            expected, actor="main", base=self.main_origin)

    def raw_for(self, source):
        prefix = f"sources/{source}/"
        return {key: value for key, value in self.objects.items()
                if key.removeprefix("replacement/").removeprefix("third/").startswith(prefix)}

    def prepare_document_sources(self):
        self.wiring_source = self.add_source("Synthetic wiring API", self.exact, "wiring")
        self.manual_source = self.add_source("Synthetic manual files", self.exact, "service-manuals")

    def verify_documents(self):
        procedure = document("document-rev")
        manual = {key: procedure[key] for key in ("schema_version", "provenance", "applicability")}
        manual.update(kind="service_manual", operation="service-handbook", title="Synthetic workshop manual",
                      text="Synthetic chapter index", sections=[{"title": "Cooling",
                      "text": "Cooling chapter fixture content"}])
        self.set_source(self.manual_source, source_policy(file=True))
        run = self.start(self.manual_source, self.exact, manual, stage="service-manuals",
                         operation=manual["operation"])
        self.job(self.exact, run, "review")
        self.review(run, [0], stage="/stages/service-manuals")
        self.publish(run)
        published = f"/v1/vehicle-information/{self.exact}"
        result = self.request(published + "?stage=service-manuals&q=cooling", actor="main", base=self.main_origin)
        assert result["records"][0]["document"]["sections"] == manual["sections"]
        assert not self.raw_for(self.manual_source)

        diagram = deepcopy(manual)
        # A minimal PDF fixture. It is never executed or rendered by the server.
        pdf = b"%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n"
        diagram.update(kind="wiring_diagram", operation="power-distribution", title="Synthetic wiring",
                       text="Main power distribution fixture",
                       assets=[{"title": "Distribution diagram", "media_type": "application/pdf",
                                "content_base64": b64encode(pdf).decode()}])
        diagram.pop("sections")
        stage = "/stages/wiring"
        def import_wiring(payload=None, expected=200):
            return self.start(self.wiring_source, self.exact, payload, stage="wiring",
                              operation=diagram["operation"], expected=expected)

        self.set_source(self.wiring_source, source_policy(api=True, file=True))
        missing = import_wiring(diagram)
        self.job(self.exact, missing, "review")
        result = self.result(missing, stage)
        assert not result["records"]
        assert any("raw retention" in gap["reason"] for gap in result["repair"]["gaps"])
        self.staff(f"/api/runs/{missing}{stage}/cancel", 204, method="POST")
        assert not self.raw_for(self.wiring_source)

        self.set_source(self.wiring_source, source_policy(2, api=True, file=True, raw=True))
        wrong = deepcopy(diagram)
        wrong["applicability"][0]["variant"]["engine"] = "WRONG"
        denied = import_wiring(wrong)
        self.job(self.exact, denied, "review")
        result = self.result(denied, stage)
        assert not result["records"] and not result["repair"]["document_id"]
        self.staff(f"/api/runs/{denied}{stage}/cancel", 204, method="POST")
        assert not self.raw_for(self.wiring_source)

        self.replies[diagram["operation"]] = {"document": diagram, "stage": "wiring"}
        run = import_wiring()
        self.job(self.exact, run, "review")
        assert self.calls[diagram["operation"]] == 1
        result = self.result(run, stage)
        asset, = result["records"][0]["document"]["assets"]
        assert "content_base64" not in asset and len(self.raw_for(self.wiring_source)) == 1
        path = asset["download"]
        staff_path = path.replace("/v1/vehicle-information/", "/api/vehicles/")
        assert self.staff(staff_path) == pdf
        self.request(path, 404, actor="consumer")
        self.review(run, [0], stage=stage)
        self.publish(run)
        result = self.request(published + "?stage=wiring&q=distribution", actor="main", base=self.main_origin)
        assert len(result["records"]) == 1 and "content_base64" not in json.dumps(result)
        assert self.request(path, actor="consumer") == pdf
        assert self.request(path, actor="main", base=self.main_origin) == pdf
        self.request(path, 401, base=self.main_origin)
        self.set_source(self.wiring_source, source_policy(3, active=False))
        self.request(path, 404, actor="main", base=self.main_origin)
        self.staff(staff_path, 404)
        assert not self.request(published + "?stage=wiring", actor="consumer")["records"]

    def verify_files(self):
        self.exact = self.vehicle("ENGINE-A")
        wrong = self.vehicle("ENGINE-B")
        legacy = self.vehicle(None)
        self.file_source = self.add_source("Synthetic file source")
        self.connector_source = self.add_source("Synthetic connector policy probe")
        self.conflicting_connector_source = self.add_source("Synthetic conflicting connector")
        self.api_source = self.add_source("Synthetic repair API")
        self.scoped_api_source = self.add_source("Synthetic scoped repair API", self.exact)
        raw_vehicle = self.vehicle("ENGINE-A", "Raw file storage probe", date="2024-05-02")
        raw_source = self.add_source("Synthetic private file source", raw_vehicle)
        self.raw_source, self.raw_vehicle = raw_source, raw_vehicle
        payload = document("file-original")

        self.start(self.file_source, self.exact, payload, expected=403)
        self.set_source(self.file_source, source_policy(file=True))
        self.start(self.file_source, legacy, payload, expected=400)
        self.start(self.file_source, self.exact, expected=403)
        malformed = document("file-invalid")
        malformed["title"] = "Invalid\0title"
        outcome = self.start(self.file_source, self.exact, malformed, expected=400)
        assert "null character" in outcome["error"]
        self.staff("/api/runs", 400, body={
            "id": str(uuid.uuid4()), "vehicle": self.exact, "method": "Manual", "stages": ["procedures"],
            "entry": {"stage": "procedures", "source_id": self.file_source, "title": "Unauthorized entry",
                      "text": "Synthetic material", "citation": "https://example.invalid/test", "steps": ["Fixture"]},
        })
        self.set_source(raw_source, source_policy(file=True, raw=True))
        bound = self.staff("/api/workspace")["repair_upload_limit"]
        self.start(raw_source, raw_vehicle, b" " * (bound + 1), expected=413)
        assert not self.raw_for(raw_source)
        original_bytes = json.dumps(payload, indent=2).encode().replace(
            b"Synthetic first step", br"\u0053ynthetic first step"
        ) + b"\n"
        self.original_bytes = original_bytes
        raw_run = self.start(raw_source, raw_vehicle, original_bytes)
        self.job(raw_vehicle, raw_run, "review")
        stored = {f"sources/{raw_source}/{sha256(original_bytes).hexdigest()}": original_bytes}
        assert self.raw_for(raw_source) == stored
        self.review(raw_run, [0])
        self.publish(raw_run)
        raw_repeat = self.start(raw_source, raw_vehicle, payload)
        assert self.last_start_status == "failed"
        assert self.job(raw_vehicle, raw_repeat, "failed")["result"]["duplicate"]
        assert self.raw_for(raw_source) == stored

        mismatch = document("file-original")
        mismatch["provenance"]["citation"] += "#out-of-scope-private-citation"
        mismatch["applicability"][0]["variant"]["engine"] = "ENGINE-B"
        run = self.start(raw_source, raw_vehicle, mismatch)
        self.job(raw_vehicle, run, "review")
        diagnostic = self.result(run)
        assert diagnostic["repair"]["applicability"]["status"] == "mismatch"
        assert not diagnostic["records"] and not diagnostic["repair"]["document_id"]
        assert "#out-of-scope-private-citation" not in json.dumps(diagnostic)
        assert self.raw_for(raw_source) == stored
        self.staff(f"/api/runs/{run}{STAGE}/cancel", 204, method="POST")

        multiple = document("scoped-multiple")
        extra = json.loads(json.dumps(multiple["applicability"][0]))
        extra["variant"]["engine"] = "ENGINE-B"
        extra["citation"] = "https://example.invalid/#out-of-scope-extra-row"
        multiple["applicability"].insert(0, extra)
        run = self.start(raw_source, raw_vehicle, multiple)
        self.job(raw_vehicle, run, "review")
        review = self.result(run)
        candidate, = review["records"]
        assert candidate["applicability_index"] == 0
        applies, = candidate["procedure"]["applicability"]
        assert applies["variant"]["engine"] == "ENGINE-A"
        assert "#out-of-scope-extra-row" not in json.dumps(review)
        assert self.raw_for(raw_source) == stored
        self.review(run, [0])
        self.publish(run)
        assert "#out-of-scope-extra-row" not in json.dumps(self.search(raw_vehicle))

        restore = document("archive-restoration")
        self.restore_bytes = json.dumps(restore, indent=2).encode()
        self.restore_run = self.start(raw_source, raw_vehicle, self.restore_bytes)
        self.job(raw_vehicle, self.restore_run, "review")
        restore_key = f"sources/{raw_source}/{sha256(self.restore_bytes).hexdigest()}"
        assert self.objects.pop(restore_key) == self.restore_bytes
        block = {"entered": Event(), "release": Event()}
        self.storage_controls[restore_key] = block
        errors = []

        def restore_while_reviewing():
            try:
                self.start(raw_source, raw_vehicle, self.restore_bytes, run=self.restore_run, timeout=25)
            except Exception as error:
                errors.append(error)

        thread = Thread(target=restore_while_reviewing, daemon=True)
        thread.start()
        try:
            assert block["entered"].wait(6), "Published-file restore fixture did not lock the reviewed run"
            self.review(self.restore_run, [0], 409)
            assert self.staff("/api/workspace")["runs"]
            assert any(record["vehicle_id"] == raw_vehicle for record in self.search(raw_vehicle)["records"])
        finally:
            block["release"].set()
            thread.join(timeout=8)
        assert not thread.is_alive() and not errors, errors
        self.review(self.restore_run, [0])
        self.publish(self.restore_run)
        restore_key = f"sources/{raw_source}/{sha256(self.restore_bytes).hexdigest()}"
        assert self.objects.pop(restore_key) == self.restore_bytes
        duplicate_restore = self.start(raw_source, raw_vehicle, self.restore_bytes)
        assert self.archive_restored and self.job(raw_vehicle, duplicate_restore, "failed")["result"]["duplicate"]
        assert self.objects[restore_key] == self.restore_bytes
        assert self.start(raw_source, raw_vehicle, self.restore_bytes, run=self.restore_run) == self.restore_run
        assert self.archive_restored and self.last_start_status == "published"

        generic = b"Synthetic separate generic source archive"
        generic_key = f"sources/{raw_source}/{sha256(generic).hexdigest()}"
        path = f"/api/sources/{raw_source}/raw"
        first = self.staff(path, body=generic)
        assert self.objects[generic_key] == generic
        self.storage_controls[generic_key] = {"fail": True}
        assert self.staff(path, body=generic) == first

        combination = self.vehicle("ENGINE-A", "Coverage probe", date="2024-05-03")
        manual = str(uuid.uuid4())
        self.staff("/api/runs", body={
            "id": manual, "vehicle": combination, "method": "Manual", "stages": ["procedures"],
            "entry": {"stage": "procedures", "source_id": "author", "title": "Legacy synthetic procedure",
                      "text": "Synthetic manual material", "citation": "https://example.invalid/legacy",
                      "steps": ["Fixture"]},
        })
        self.job(combination, manual, "review")
        self.review(manual, [0])
        self.publish(manual)
        assert "Exact prerequisites for gasket replacement" in json.dumps(self.search(combination))
        imported = self.start(self.file_source, combination, payload)
        self.job(combination, imported, "review")
        self.review(imported, [0])
        self.publish(imported)
        combined = self.search(combination)
        assert len(combined["records"]) == 2
        assert "Exact prerequisites for gasket replacement" not in json.dumps(combined)
        assert "Oil and filter service procedure" in json.dumps(combined)
        workspace = self.staff(f"/api/vehicles/{combination}/onboarding")
        stage = next(item for item in workspace["stages"] if item["id"] == "procedures")
        assert stage["gaps"] == ["Oil and filter service procedure"]

        oil_only = self.vehicle("ENGINE-A", "Oil filter coverage probe", date="2024-05-04")
        oil = document("oil-coverage")
        oil["operation"] = "oil-filter"
        imported = self.start(self.file_source, oil_only, oil, operation="oil-filter")
        self.job(oil_only, imported, "review")
        self.review(imported, [0])
        self.publish(imported)
        delivered = self.search(oil_only)
        assert "Oil and filter service procedure" not in json.dumps(delivered)
        assert "Exact prerequisites for gasket replacement" in json.dumps(delivered)
        workspace = self.staff(f"/api/vehicles/{oil_only}/onboarding")
        stage = next(item for item in workspace["stages"] if item["id"] == "procedures")
        assert stage["gaps"] == ["Exact prerequisites for gasket replacement"]

        wrong_run = self.start(self.file_source, wrong, payload)
        self.job(wrong, wrong_run, "review")
        result = self.result(wrong_run)
        assert result["repair"]["applicability"]["status"] == "mismatch" and not result["records"], result
        self.review(wrong_run, [0], 400)
        self.review(wrong_run, [])
        self.publish(wrong_run)
        assert self.search(wrong)["records"] == []

        for canonical in ("oil-filter", None):
            altered = document("operation-probe")
            if canonical is None:
                altered.pop("operation")
            else:
                altered["operation"] = canonical
            attempt = self.start(self.file_source, self.exact, altered)
            self.job(self.exact, attempt, "review")
            result = self.result(attempt)
            assert not result["records"]
            assert any(gap["field"] == "operation" for gap in result["repair"]["gaps"]), result
            self.staff(f"/api/runs/{attempt}{STAGE}/cancel", 204, method="POST")

        incomplete = document("file-original", "Incomplete private validation fixture")
        incomplete["provenance"]["citation"] += "#private-validation-sentinel"
        incomplete["steps"][0]["torque"][0]["passes"].pop()
        run = self.start(self.file_source, self.exact, incomplete)
        self.job(self.exact, run, "review")
        result = self.result(run)
        assert result["repair"]["revision"] == "file-original"
        assert not result["records"]
        assert any(".torque" in gap["field"] and "citation" in gap for gap in result["repair"]["gaps"])
        self.review(run, [0], 400)
        self.review(run, [])
        self.publish(run)
        gap_run = run
        staff_gap = self.staff(f"/api/runs/{gap_run}{STAGE}/review")
        assert not staff_gap["editable"] and not staff_gap["can_publish"], staff_gap
        assert staff_gap["result"]["repair"] == result["repair"]
        visible = self.search(self.exact)
        assert not visible["records"] and "private-validation-sentinel" not in json.dumps(visible)
        assert "file-original" not in json.dumps(visible)

        discarded = self.start(self.file_source, self.exact, original_bytes)
        self.job(self.exact, discarded, "review")
        stored_input = json.loads(self.sql(f"SELECT input FROM stage_jobs WHERE run_id='{discarded}'"))
        assert set(stored_input) == {"source_id", "source_revision", "repair_import"}, stored_input
        metadata = stored_input["repair_import"]
        assert set(metadata) == {"delivery", "file_sha256", "projected", "operation"}, metadata
        assert metadata["file_sha256"] == sha256(original_bytes).hexdigest()
        assert metadata["projected"]["records"][0]["procedure"]["steps"][0]["instruction"]["text"] == "Synthetic first step"
        assert r"\u0053ynthetic first step" not in json.dumps(stored_input)
        assert self.sql(f"SELECT count(*) FROM raw_artifacts WHERE source_id='{self.file_source}'") == "0"
        self.review(discarded, [])
        self.publish(discarded)
        assert not self.sql(f"SELECT input#>'{{repair_import,projected}}' FROM stage_jobs WHERE run_id='{discarded}'")

        canceled = self.start(self.file_source, self.exact, payload)
        self.job(self.exact, canceled, "review")
        self.staff(f"/api/runs/{canceled}{STAGE}/cancel", 204, method="POST")

        run = self.start(self.file_source, self.exact, original_bytes)
        assert self.start(self.file_source, self.exact, original_bytes, run=run, operation=" Head_Gasket ") == run
        self.start(self.file_source, self.exact, incomplete, run=run, expected=409)
        job = self.job(self.exact, run, "review")
        assert job["operation"] == OPERATION and job["result"]["document_revision"] == "file-original"
        assert self.result(run)["records"][0]["title"] == payload["title"]
        assert self.staff("/api/ai/plan", body={
            "vehicle": self.exact, "stages": ["recalls", "procedures"], "request": "Check scheduled coverage",
        }) == {"stages": ["recalls"]}
        capture, = self.gemini_requests
        prompt = json.loads(capture["contents"][0]["parts"][0]["text"])
        assert prompt == {"make": "Example Motors", "model": "Model A", "year": "2024",
                          "market": "United States", "request": "Check scheduled coverage",
                          "allowed": ["recalls"]}, prompt
        for detail in (payload["provenance"]["document_id"], payload["provenance"]["citation"],
                       payload["title"], "Synthetic first step"):
            assert detail not in json.dumps(capture)

        assert self.search(self.exact, query="head-gasket")["records"] == []
        self.publish(run, 409)
        self.review(run, [0])
        assert self.search(self.exact)["records"] == []
        self.publish(run)
        record, = self.search(self.exact, query="head-gasket")["records"]
        assert record["procedure"]["provenance"]["revision"] == "file-original"
        assert record["vehicle_id"] == self.exact
        assert record["procedure"]["applicability"][record["applicability_index"]]["variant"]["engine"] == "ENGINE-A"
        assert self.search(wrong)["records"] == []

        duplicate = self.start(self.file_source, self.exact, payload, operation="HEAD_GASKET")
        duplicate_job = self.job(self.exact, duplicate, "failed")
        assert duplicate_job["result"]["duplicate"] and not duplicate_job["retryable"]
        self.staff(f"/api/runs/{duplicate}{STAGE}/cancel", 409, method="POST")
        self.staff(f"/api/runs/{duplicate}{STAGE}/retry", 409, method="POST")
        conflict = self.vehicle("ENGINE-A", "The same confirmed fitment with a different note", expected=409)
        assert conflict["vehicle"] == self.exact and "Open its record" in conflict["error"]
        alias = uuid.uuid4().hex
        self.sql(f"INSERT INTO vehicles (id,scope) SELECT '{alias}',jsonb_set(scope,'{{id}}',to_jsonb('{alias}'::text)) "
                 f"FROM vehicles WHERE id='{self.exact}'")
        old_alias = self.start(self.file_source, alias, payload)
        self.job(alias, old_alias, "review")
        self.review(old_alias, [0])
        self.publish(old_alias)
        alias_record, = self.search(alias)["records"]
        assert alias_record["vehicle_id"] == alias
        published = self.search(self.exact)
        assert "Exact prerequisites for gasket replacement" not in json.dumps(published)
        assert "Oil and filter service procedure" in json.dumps(published)

        newer = document("file-new", "Renamed head-gasket procedure")
        run = self.start(self.file_source, self.exact, newer)
        self.job(self.exact, run, "review")
        original, = self.search(self.exact)["records"]
        assert original["procedure"]["provenance"]["revision"] == "file-original"
        self.review(run, [0])
        self.publish(run)
        updated, = self.search(self.exact)["records"]
        assert updated["procedure"]["provenance"]["revision"] == "file-new" and updated["title"] == newer["title"]
        assert not self.raw_for(self.file_source)

        self.set_source(self.file_source, source_policy(2, active=False))
        withdrawn = self.search(self.exact)
        assert not withdrawn["records"] and "synthetic-document-12" not in json.dumps(withdrawn)
        assert "document_revision" not in self.job(self.exact, duplicate, "failed")["result"]
        self.staff(f"/api/runs/{gap_run}{STAGE}/review", 403)
        self.staff("/api/ai/plan", 400, body={
            "vehicle": self.exact, "stages": ["procedures"], "request": "Head-gasket fixture",
        })
        self.set_source(self.file_source, source_policy(3, file=True))
        reconsidered = self.start(self.file_source, self.exact, payload)
        self.job(self.exact, reconsidered, "review")
        self.staff(f"/api/runs/{reconsidered}{STAGE}/cancel", 204, method="POST")

    def interrupt_approved_file(self, backoffice):
        payload = document("interrupted-approved-original")
        contents = json.dumps(payload, indent=2).encode()
        key = f"sources/{self.raw_source}/{sha256(contents).hexdigest()}"
        control = {"entered": Event(), "release": Event()}
        self.storage_controls[key] = control
        run = str(uuid.uuid4())
        request_ended = Event()
        unexpected = []

        def upload():
            try:
                self.start(self.raw_source, self.raw_vehicle, contents, run=run, timeout=25)
                unexpected.append("Request completed before the controlled interruption")
            except (RemoteDisconnected, urllib.error.URLError):
                pass
            except Exception as error:
                unexpected.append(error)
            finally:
                request_ended.set()

        thread = Thread(target=upload, daemon=True)
        thread.start()
        try:
            assert control["entered"].wait(6), "File upload did not reach private storage"
            assert self.objects[key] == contents
            assert self.sql(f"SELECT status||':'||lease FROM stage_jobs WHERE run_id='{run}'") == "queued:file-upload"
            assert self.sql(f"SELECT count(*) FROM repair_raw_intents WHERE run_id='{run}'") == "1"
            self.staff("/api/workspace")
            assert any(item["procedure"]["provenance"]["revision"] == "archive-restoration"
                       for item in self.search(self.raw_vehicle)["records"])
            backoffice.terminate()
            backoffice.wait(timeout=5)
            assert request_ended.wait(5) and not unexpected, unexpected
            self.sql(f"UPDATE stage_jobs SET leased_at=now()-interval '11 minutes' WHERE run_id='{run}'")
        finally:
            control["release"].set()
            thread.join(timeout=5)
        return run

    def verify_recovered_file(self, run, staff_fixtures):
        recovered = self.job(self.raw_vehicle, run, "review")
        assert recovered["result"]["document_revision"] == "interrupted-approved-original"
        assert self.sql(f"SELECT count(*) FROM repair_raw_intents WHERE run_id='{run}'") == "0"
        self.staff(f"/api/runs/{run}{STAGE}/cancel", 204, method="POST")

        contents = json.dumps(document("missing-approved-original")).encode()
        key = f"sources/{self.raw_source}/{sha256(contents).hexdigest()}"
        self.storage_controls[key] = {"fail": True}
        missing = str(uuid.uuid4())
        error = self.start(self.raw_source, self.raw_vehicle, contents, run=missing, expected=409)
        assert "resubmit" in error["error"]
        self.job(self.raw_vehicle, missing, "queued")
        self.sql(f"UPDATE stage_jobs SET leased_at=now()-interval '11 minutes' WHERE run_id='{missing}'")
        attempt = self.job(self.raw_vehicle, missing, "failed")
        assert not attempt["retryable"] and attempt["result"]["original_required"]
        assert attempt["can_resume_original"] and "owned_raw_file" not in attempt
        for subject, token in staff_fixtures.items():
            self.sql(f"INSERT INTO identities (token_hash,subject,email,expires_at) "
                     f"VALUES ('{sha256(token.encode()).hexdigest()}','{subject}','fixture@example.invalid',now()+interval '1 hour')")
            onboarding = self.request(f"/api/vehicles/{self.raw_vehicle}/onboarding", actor=subject)
            job = next(item for item in onboarding["runs"] if item["id"] == missing)["jobs"][0]
            assert not job.get("can_resume_original")
            path = "/api/repair-imports?" + urlencode({
                "id": missing, "vehicle": self.raw_vehicle, "source_id": self.raw_source,
                "operation": OPERATION, "delivery": FILE,
            })
            self.request(path, 409 if subject == "other-operator" else 403, body=contents, actor=subject)
        wrong = self.start(self.raw_source, self.raw_vehicle, document("wrong-resume-file"), run=missing, expected=409)
        assert "same original file" in wrong["error"]
        assert key not in self.objects and self.job(self.raw_vehicle, missing, "failed")["can_resume_original"]
        self.staff(f"/api/runs/{missing}{STAGE}/retry", 409, method="POST")
        del self.storage_controls[key]
        assert self.start(self.raw_source, self.raw_vehicle, contents, run=missing) == missing
        retry = self.job(self.raw_vehicle, missing, "review")
        assert retry["result"]["document_revision"] == "missing-approved-original"
        assert self.objects[key] == contents
        self.staff(f"/api/runs/{missing}{STAGE}/cancel", 204, method="POST")

        revoked = self.add_source("Synthetic revoked file recovery", self.raw_vehicle)
        self.set_source(revoked, source_policy(file=True, raw=True))
        key = f"sources/{revoked}/{sha256(contents).hexdigest()}"
        self.storage_controls[key] = {"fail": True}
        revoked_run = str(uuid.uuid4())
        self.start(revoked, self.raw_vehicle, contents, run=revoked_run, expected=409)
        self.sql(f"UPDATE stage_jobs SET leased_at=now()-interval '11 minutes' WHERE run_id='{revoked_run}'")
        assert self.job(self.raw_vehicle, revoked_run, "failed")["can_resume_original"]
        self.set_source(revoked, source_policy(2, active=False))
        assert not self.job(self.raw_vehicle, revoked_run, "failed").get("can_resume_original")
        self.start(revoked, self.raw_vehicle, contents, run=revoked_run, expected=403)
        self.set_source(revoked, source_policy(3, file=True, raw=True))
        assert not self.job(self.raw_vehicle, revoked_run, "failed").get("can_resume_original")
        self.start(revoked, self.raw_vehicle, contents, run=revoked_run, expected=409)

    def activate_api(self):
        invalid = self.set_source(self.conflicting_connector_source, source_policy(api=True), expected=400)
        assert "connector" in invalid["error"]
        self.set_source(self.api_source, source_policy(api=True, raw=True))
        self.set_source(self.connector_source, source_policy(api=True))
        self.set_source(self.scoped_api_source, source_policy(api=True, raw=True))
        op = "scoped-api-mismatch"
        payload = document(op)
        payload["operation"] = op
        payload["applicability"][0]["variant"]["engine"] = "ENGINE-B"
        payload["provenance"]["citation"] += "#scoped-api-private"
        self.replies[op] = {"document": payload}
        mismatch = self.start(self.scoped_api_source, self.exact, operation=op)
        self.job(self.exact, mismatch, "review")
        result = self.result(mismatch)
        assert result["repair"]["applicability"]["status"] == "mismatch"
        assert not result["records"] and not result["repair"]["document_id"]
        assert "#scoped-api-private" not in json.dumps(result)
        assert not self.raw_for(self.scoped_api_source)
        self.staff(f"/api/runs/{mismatch}{STAGE}/cancel", 204, method="POST")
        self.staff(f"/api/sources/{self.api_source}/lookup", 403, body={"vehicle": self.exact})
        source = self.staff("/api/workspace")["sources"][self.api_source]
        assert source["repair_routes"] == {"file": False, "api": True}
        assert "procedure_connector" not in source
        for header, operation in [("no-store", "no-store"), ('private="policy"', "private-response")]:
            self.replies[operation] = {"document":document(operation), "cache_control":header}
            run = self.start(self.api_source, self.exact, operation=operation)
            rejected = self.job(self.exact, run, "failed")
            assert "disallows retention" in rejected["result"]["error"]
            assert not self.raw_for(self.api_source)

        headers = {"entered": Event(), "release": Event()}
        self.replies["delayed-headers"] = {
            "document":document("delayed-headers"), "cache_control": "no-store", "before_headers": headers,
        }
        held = self.start(self.api_source, self.exact, operation="delayed-headers")
        try:
            assert headers["entered"].wait(6), "Worker never requested response headers"
            self.set_source(self.api_source, source_policy(2, active=False), expected=409)
            self.staff(f"/api/runs/{held}{STAGE}/cancel", 409, method="POST")
            self.publish(held, 409)
            assert self.staff("/api/workspace")["sources"][self.api_source]["repair_routes"]["api"]
        finally:
            headers["release"].set()
        self.job(self.exact, held, "failed")

        self.replies["stale-connector"] = {"document": document("stale-connector"), "cache_control": "no-store",
                                             "edition": "fixture"}
        self.connector_run = self.start(self.connector_source, self.exact, operation="stale-connector")
        assert self.job(self.exact, self.connector_run, "failed")["retryable"]

        prior = document("api-prior")
        self.api_prior_bytes = json.dumps(prior, indent=2).encode() + b"\n"
        self.replies[OPERATION] = {"document": prior, "raw": self.api_prior_bytes}
        run = self.start(self.api_source, self.exact)
        self.job(self.exact, run, "review")
        self.review(run, [0])
        self.publish(run)
        assert self.visible_revision() == "api-prior"

        alternate = self.vehicle("ENGINE-A", "Transmission selection probe", transmission="GEARBOX-B")
        gearbox_document = document("api-transmission")
        gearbox_document["operation"] = "transmission-probe"
        gearbox_document["applicability"][0]["variant"]["transmission"] = "GEARBOX-B"
        self.replies["transmission-probe"] = {"document": gearbox_document, "transmission": "GEARBOX-B"}
        matched = self.start(self.api_source, alternate, operation="transmission-probe")
        self.job(alternate, matched, "review")
        assert self.result(matched)["records"][0]["procedure"]["applicability"][0]["variant"]["transmission"] == "GEARBOX-B"
        self.staff(f"/api/runs/{matched}{STAGE}/cancel", 204, method="POST")
        # Isolate the restart probe's archive counts from this independent fixture.
        self.api_prior_extra = self.raw_for(self.api_source)

    def sql(self, statement):
        return subprocess.check_output([*self.psql, "-c", statement], text=True, timeout=5).strip()

    def visible_revision(self):
        record, = self.search(self.exact)["records"]
        return record["procedure"]["provenance"]["revision"]

    def interrupt(self, backoffice):
        blocked = {"document":document("api-recovered"), "entered":Event(), "release":Event()}
        self.replies[OPERATION] = blocked
        run = self.start(self.api_source, self.exact)
        try:
            assert blocked["entered"].wait(6), "Worker never started API acquisition"
            self.job(self.exact, run, "running")
            assert self.visible_revision() == "api-prior"
            backoffice.terminate()
            backoffice.wait(timeout=5)
            self.sql(f"UPDATE stage_jobs SET leased_at=now()-interval '11 minutes' WHERE run_id='{run}' "
                     "AND status='running'")
        finally:
            blocked["release"].set()
        return run

    def verify_recovery(self, run):
        recovered = self.job(self.exact, run, "review")
        assert recovered["attempts"] == 2 and self.calls[OPERATION] == 3
        events = self.staff(f"/api/runs/{run}{STAGE}/events")["events"]
        assert [event["event"] for event in events] == ["review", "resumed", "running", "queued"]
        recovered_bytes = json.dumps(self.replies[OPERATION]["document"]).encode()
        retained = self.api_prior_extra | {f"replacement/sources/{self.api_source}/{sha256(recovered_bytes).hexdigest()}": recovered_bytes}
        assert self.raw_for(self.api_source) == retained
        assert self.visible_revision() == "api-prior"
        self.review(run, [0])
        self.publish(run)
        assert self.visible_revision() == "api-recovered"

        self.replies[OPERATION]["raw"] = json.dumps(self.replies[OPERATION]["document"], indent=2).encode()
        duplicate = self.start(self.api_source, self.exact)
        assert self.job(self.exact, duplicate, "failed")["result"]["duplicate"]
        assert self.raw_for(self.api_source) == retained

    def prepare_missing_rotating_archive(self):
        operation = "missing-rotating-archive"
        original = document("old-bucket-missing-response")
        original["operation"] = operation
        self.replies[operation] = {"document": original}
        self.rotated_original = original
        checksum = sha256(json.dumps(original).encode()).hexdigest()
        key = f"sources/{self.api_source}/{checksum}"
        self.storage_controls[key] = {"fail": True, "deny_read": True}
        run = self.start(self.api_source, self.exact, operation=operation)
        failure = self.job(self.exact, run, "failed")
        assert failure["result"]["document_revision"] == original["provenance"]["revision"]
        assert key not in self.objects
        assert self.sql(f"SELECT bucket FROM repair_raw_intents WHERE run_id='{run}'") == "fixture-raw"
        changed = document("new-bucket-changed-response")
        changed["operation"] = operation
        self.replies[operation]["document"] = changed
        return run

    def verify_missing_rotating_archive(self, run):
        before = dict(self.objects)
        self.staff(f"/api/runs/{run}{STAGE}/retry", 204, method="POST")
        failure = self.job(self.exact, run, "failed")
        assert "differs from the pending archive" in failure["result"]["error"], failure
        assert self.objects == before
        assert self.sql(f"SELECT bucket FROM repair_raw_intents WHERE run_id='{run}'") == "fixture-raw"

        operation = "missing-rotating-archive"
        self.replies[operation]["document"] = self.rotated_original
        self.staff(f"/api/runs/{run}{STAGE}/retry", 204, method="POST")
        restored = self.job(self.exact, run, "review")
        assert restored["result"]["document_revision"] == self.rotated_original["provenance"]["revision"]
        data = json.dumps(self.rotated_original).encode()
        assert self.objects[f"replacement/sources/{self.api_source}/{sha256(data).hexdigest()}"] == data
        self.staff(f"/api/runs/{run}{STAGE}/cancel", 204, method="POST")

    def prepare_raw_upload(self):
        operation = "archive-upload-probe"
        payload = document("original-before-upload-interruption")
        payload["operation"] = operation
        self.replies[operation] = {"document": payload}
        self.upload_bytes = json.dumps(payload).encode()
        self.upload_old_key = f"sources/{self.api_source}/{sha256(self.upload_bytes).hexdigest()}"
        self.upload_key = "replacement/" + self.upload_old_key

        self.storage_controls[self.upload_old_key] = {"fail": True, "deny_read": True}
        run = self.start(self.api_source, self.exact, operation=operation)
        failed = self.job(self.exact, run, "failed")
        assert failed["retryable"]
        assert failed["result"]["document_revision"] == payload["provenance"]["revision"]
        assert "error" in failed["result"]
        return run

    def interrupt_raw_upload(self, backoffice, run):
        operation = "archive-upload-probe"
        payload = self.replies[operation]["document"]
        self.replies[operation]["raw"] = json.dumps(payload, indent=2).encode()
        self.staff(f"/api/runs/{run}{STAGE}/retry", 204, method="POST")
        changed = self.job(self.exact, run, "failed")
        assert "differs from the pending archive" in changed["result"]["error"]
        assert self.sql(f"SELECT count(*) FROM repair_raw_intents WHERE run_id='{run}'") == "1"
        assert self.upload_key not in self.objects
        del self.replies[operation]["raw"]

        control = {"entered": Event(), "release": Event()}
        self.storage_controls[self.upload_key] = control
        self.staff(f"/api/runs/{run}{STAGE}/retry", 204, method="POST")
        try:
            assert control["entered"].wait(6), "Worker never reached the private raw upload"
            assert self.objects[self.upload_key] == self.upload_bytes
            hashed = sha256(self.upload_bytes).hexdigest()
            intents = self.sql(f"SELECT bucket,sha256 FROM repair_raw_intents WHERE run_id='{run}' ORDER BY bucket")
            assert intents.splitlines() == [f"fixture-raw|{hashed}", f"fixture-raw-replacement|{hashed}"]
            assert self.sql(f"SELECT count(*) FROM raw_artifacts WHERE sha256='{hashed}'") == "0"
            self.staff("/api/workspace")
            assert self.visible_revision() == "api-recovered"
            self.staff(f"/api/runs/{run}{STAGE}/cancel", 409, method="POST")
            self.set_source(self.api_source, source_policy(2, active=False), expected=409)
            backoffice.terminate()
            backoffice.wait(timeout=5)
            self.sql(f"UPDATE stage_jobs SET leased_at=now()-interval '11 minutes' WHERE run_id='{run}'")
            self.replies[operation]["document"] = document("different-after-worker-restart")
            # Retirement preserves read access to B but it can no longer accept uploads.
            self.storage_controls[self.upload_key] = {"fail": True}
        finally:
            control["release"].set()
        return run

    def verify_recovered_upload(self, run):
        recovered = self.job(self.exact, run, "review")
        assert recovered["attempts"] == 4
        assert self.calls["archive-upload-probe"] == 3, "Recovery refetched mutable provider bytes"
        assert self.objects[self.upload_key] == self.upload_bytes
        assert recovered["result"]["document_revision"] == "original-before-upload-interruption"
        assert self.sql(f"SELECT bucket FROM repair_raw_intents WHERE run_id='{run}'") == "fixture-raw"
        hashed = sha256(self.upload_bytes).hexdigest()
        assert self.sql(f"SELECT bucket FROM raw_artifacts WHERE sha256='{hashed}'") == "fixture-raw-replacement"
        assert "third/" + self.upload_old_key not in self.objects
        assert self.visible_revision() == "api-recovered"
        self.staff(f"/api/runs/{run}{STAGE}/cancel", 204, method="POST")

    def verify_replacement_bucket(self):
        run = self.start(self.raw_source, self.raw_vehicle, self.restore_bytes)
        assert self.archive_restored and self.job(self.raw_vehicle, run, "failed")["result"]["duplicate"]
        hash_value = sha256(self.restore_bytes).hexdigest()
        assert self.objects[f"replacement/sources/{self.raw_source}/{hash_value}"] == self.restore_bytes
        assert self.sql(f"SELECT bucket FROM raw_artifacts WHERE sha256='{hash_value}' ORDER BY bucket").splitlines() == [
            "fixture-raw", "fixture-raw-replacement",
        ]
        assert self.start(self.raw_source, self.raw_vehicle, self.restore_bytes, run=self.restore_run) == self.restore_run
        assert self.archive_restored

    def verify_unavailable_bucket(self):
        source = self.staff("/api/workspace")["sources"][self.raw_source]
        assert source["procedure_file"]
        assert not source["repair_routes"]["file"]
        self.start(self.raw_source, self.raw_vehicle, self.restore_bytes, expected=503)

    def verify_revocation(self):
        paused = {"document":document("revoked-while-fetching"), "entered":Event(), "release":Event()}
        self.replies[OPERATION] = paused
        raw = self.raw_for(self.api_source)
        pending = self.start(self.api_source, self.exact)
        try:
            assert paused["entered"].wait(6), "Worker never started the revocation probe"
            for _ in range(40):
                response = self.set_source(self.api_source, source_policy(2, active=False), expected=(204, 409))
                if response == b"":
                    break
                assert "request is using" in response["error"]
                time.sleep(0.05)
            else:
                raise AssertionError("Source lock remained held while reading the response body")
            self.set_source(self.api_source, source_policy(2, api=True, raw=True), expected=409)
        finally:
            paused["release"].set()
        job = self.job(self.exact, pending, "failed")
        assert not job["retryable"] and "revoked-while-fetching" not in json.dumps(job)
        assert self.search(self.exact)["records"] == []
        assert self.raw_for(self.api_source) == raw
        self.start(self.api_source, self.exact, expected=403)

    def verify_connector_change(self):
        operation = "stale-connector"
        prior_calls = self.calls[operation]
        retry = f"/api/runs/{self.connector_run}{STAGE}/retry"
        source = self.staff("/api/workspace")["sources"][self.connector_source]
        assert not source["repair_routes"]["api"] and source["repair_connector_configured"]
        assert not self.job(self.exact, self.connector_run, "failed")["retryable"]
        self.staff(retry, 409, method="POST")

        ordinary_edit = source_policy(2, api=True) | {"license": "Unrelated license note edit"}
        self.set_source(self.connector_source, ordinary_edit)
        source = self.staff("/api/workspace")["sources"][self.connector_source]
        assert not source["repair_routes"]["api"] and source["repair_connector_configured"]
        self.start(self.connector_source, self.exact, operation=operation, expected=403)
        assert self.calls[operation] == prior_calls

        explicit_approval = source_policy(3, api=True) | {"approve_repair_api_connector": True}
        self.set_source(self.connector_source, explicit_approval)
        source = self.staff("/api/workspace")["sources"][self.connector_source]
        assert source["repair_routes"]["api"] and not source.get("repair_connector_configured")
        self.replies[operation]["path"] = "/repair-alternate"
        self.revocation_run = self.start(self.connector_source, self.exact, operation=operation)
        assert self.job(self.exact, self.revocation_run, "failed")["retryable"]
        assert self.calls[operation] == prior_calls + 1

    def verify_revoked_before_dispatch(self):
        # Queue the already-validated request on another connection while revocation holds the source row.
        prior_calls = self.calls["stale-connector"]
        run = self.revocation_run
        with subprocess.Popen(self.psql, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as revocation:
            try:
                revocation.stdin.write(
                    "BEGIN; UPDATE sources SET revision=revision+1, "
                    "details=jsonb_set(details,'{status}','\"inactive\"'::jsonb) "
                    f"WHERE id='{self.connector_source}'; SELECT 'source-locked';\n"
                )
                revocation.stdin.flush()
                assert select.select([revocation.stdout], [], [], 5)[0]
                assert revocation.stdout.readline().strip() == "source-locked"
                self.sql(f"UPDATE stage_jobs SET status='queued', result=NULL, lease=NULL, leased_at=NULL WHERE run_id='{run}'")
                for _ in range(60):
                    if self.sql("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock' "
                                "AND query LIKE 'SELECT details,revision FROM sources%FOR SHARE%')") == "t":
                        break
                    time.sleep(0.1)
                else:
                    raise AssertionError("Worker never tried to acquire the source dispatch lock")
                assert self.calls["stale-connector"] == prior_calls
                revocation.stdin.write("COMMIT;\n")
                revocation.stdin.flush()
            finally:
                revocation.stdin.close()
                try:
                    assert revocation.wait(timeout=5) == 0
                except subprocess.TimeoutExpired:
                    revocation.kill()
                    revocation.wait(timeout=5)
                    raise

        job = self.job(self.exact, run, "failed")
        assert not job["retryable"] and not job["result"].get("document_revision")
        assert self.calls["stale-connector"] == prior_calls
