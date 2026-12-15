"""Exercise a disposable local Postgres database and the release API."""
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import socket
import sys
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

from repair_import_smoke import RepairImports
from source_api_fixture import TECRMI_MANUAL_PATH, source_api_fixture, tecrmi_manual_payload

def available_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


BACKOFFICE_PORT, MAIN_PORT = available_port(), available_port()
while MAIN_PORT == BACKOFFICE_PORT:
    MAIN_PORT = available_port()
ORIGIN = f"http://127.0.0.1:{BACKOFFICE_PORT}"
MAIN_ORIGIN = f"http://127.0.0.1:{MAIN_PORT}"
STAFF = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
KEY = secrets.token_hex(32)
MAIN_TOKEN = secrets.token_hex(32)
STAFF_FIXTURES = {subject: secrets.token_hex(32) for subject in ("other-operator", "reviewer-only")}
RUN_ID = str(uuid.uuid4())


def request(path, expected=200, body=None, *, actor=None, origin=ORIGIN, base=ORIGIN, method=None, timeout=3):
    headers = {"Origin": origin}
    content = None
    if body is not None:
        if isinstance(body, bytes):
            content = body
            headers["Content-Type"] = "application/octet-stream"
        else:
            content = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
    if actor in {"consumer", "main"}:
        headers["Authorization"] = "Bearer " + (KEY if actor == "consumer" else MAIN_TOKEN)
    if actor in STAFF_FIXTURES:
        headers["Cookie"] = f"garageaid-session={STAFF_FIXTURES[actor]}"
    url = urllib.request.Request(base + path, content, headers, method=method)
    fetch = STAFF.open if actor == "staff" else urllib.request.urlopen
    try:
        result = fetch(url, timeout=timeout)
    except urllib.error.HTTPError as error:
        result = error
    with result:
        raw = result.read()
        acceptable = expected if isinstance(expected, tuple) else (expected,)
        assert result.status in acceptable, (url.full_url, result.status, expected, raw[:400])
        return json.loads(raw) if raw and result.headers.get_content_type() == "application/json" else raw


def wait_ready(process, origin):
    for attempt in range(100):
        if process.poll() is not None:
            raise RuntimeError(f"Server exited during startup with {process.returncode}")
        try:
            request("/healthz", base=origin)
            return
        except urllib.error.URLError:
            time.sleep(0.05)
    raise RuntimeError(f"Server never became ready at {origin}")


def check_release(backoffice, main, env):
    origin = MAIN_ORIGIN
    path = "/v1/vehicle-information/" + env["SMOKE_VEHICLE"]
    request(path, 401, base=origin)
    document = request(path + "?q=second&stage=procedures", actor="main", base=origin)
    assert document["records"][0]["steps"] == ["First fixture step", "Second fixture step"]
    assert request(path + "?q=other", actor="main", base=origin)["records"] == []
    request(path, 401)
    assert request(path, actor="consumer")["records"] == document["records"]
    previous = backoffice.poll()
    assert previous is None and main.poll() is None


def wait_for_stage(onboarding, run_id, status):
    for _ in range(40):
        progress = request(onboarding, actor="staff")
        run = next(item for item in progress["runs"] if item["id"] == run_id)
        job = run["jobs"][0]
        if job["status"] == status:
            return job
        assert job["status"] != "failed", run
        time.sleep(0.15)
    raise AssertionError(f"Stage did not reach {status}")


def stage_events(path):
    return [event["event"] for event in request(path + "/events", actor="staff")["events"]]


def prepare(env):
    for path in ("/onboarding", "/onboarding/traverse", "/sources", "/runs", "/review"):
        assert b'<script src="/app.js"' in request(path)
    assert request("/api/auth/config") == {"local": True}
    request("/api/workspace", 401)
    request("/api/auth/local", 403, method="POST", origin="https://elsewhere.example")
    request("/api/auth/local", method="POST", actor="staff")
    workspace = request("/api/workspace", actor="staff")
    tecdoc = workspace["sources"]["tecdoc"]
    assert tecdoc["mode"] == "API only" and tecdoc["status"] == "inactive"
    assert workspace["sources"]["alldata-diy"]["name"] == "ALLDATA DIY"
    assert workspace["sources"]["gm"]["name"] == "GM Service Information"
    assert workspace["sources"]["ford-motorcraft"]["name"] == "Motorcraft Service Workshop Manual"
    assert workspace["sources"]["ford-motorcraft"]["url"] == "https://www.motorcraftservice.com/"
    nissan = workspace["sources"]["nissan-techinfo"]
    assert nissan["name"] == "Nissan & INFINITI TechInfo Publications"
    assert nissan["url"] == "https://www.nissan-techinfo.com/"
    for key in ("toyota", "alldata-diy", "gm", "ford-motorcraft", "nissan-techinfo"):
        source = workspace["sources"][key]
        assert source["mode"] == "Reference only" and source["status"] == "inactive", key
        for permission in ("procedure_file", "procedure_api", "retain_raw", "retain_derived", "publish", "ai"):
            assert source[permission] is False, (key, permission)
        for field in ("repair_routes", "procedure_connector", "repair_connector_configured"):
            assert field not in source, (key, field)
    motor = workspace["sources"]["motor-service-procedures"]
    assert motor["name"] == "MOTOR Service Procedures"
    assert motor["mode"] == "Import" and motor["stage"] == "procedures"
    assert motor["status"] == "inactive" and motor["license"] == ""
    for permission in ("procedure_file", "procedure_api", "retain_raw", "retain_derived", "publish", "ai"):
        assert motor[permission] is False, ("motor-service-procedures", permission)
    assert motor["repair_routes"]["api"] is False
    assert motor["repair_routes"]["file"] is False
    assert "procedure_connector" not in motor and "repair_connector_configured" not in motor
    assert workspace["ai_configured"]
    vehicle = request("/api/vehicles", actor="staff", body={
        "id": "", "year": "2025", "make": "Fixture", "model": "Model " + RUN_ID[:8],
        "type": "Motorcycle", "market": "Canada", "context": ["Fixture variant"]
    })["id"]
    evidence = {"stage": "procedures", "source_id": "author", "title": "Fixture procedure",
                "text": "Synthetic documentation for automated testing.",
                "citation": "https://example.org/evidence",
                "steps": ["First fixture step", "Second fixture step"]}
    source = request("/api/sources", actor="staff", body={
        "name": "Fixture manual source", "status": "active", "mode": "Manual entry",
        "reason": "Synthetic test material", "vehicle": vehicle, "stage": "procedures",
        "license": "Fixture", "retain_raw": False, "retain_derived": True, "publish": True
    })["id"]
    request(f"/api/sources/{source}", 204, actor="staff", body={
        "revision": 1, "status": "active", "license": "Fixture", "retain_raw": False,
        "retain_derived": True, "publish": True
    })
    evidence["source_id"] = source
    body = {"id": RUN_ID, "vehicle": vehicle, "method": "Manual", "stages": ["procedures"], "entry": evidence}
    assert request("/api/runs", actor="staff", body=body)["id"] == RUN_ID
    assert request("/api/runs", actor="staff", body=body)["id"] == RUN_ID
    request("/api/runs", 409, actor="staff", body={**body, "id": str(uuid.uuid4())})
    onboarding = f"/api/vehicles/{vehicle}/onboarding"
    path = f"/api/runs/{RUN_ID}"
    stage = path + "/stages/procedures"
    request(onboarding, 401)
    request(stage + "/events", 401)
    job = wait_for_stage(onboarding, RUN_ID, "review")
    assert job["attempts"] == 1 and job["source_id"] == source
    assert "records" not in job["result"]
    assert request(stage + "/review", actor="staff")["result"]["records"][0]["title"] == "Fixture procedure"
    assert stage_events(stage) == ["review", "running", "queued"]
    request(stage + "/cancel", 204, actor="staff", body={})
    assert wait_for_stage(onboarding, RUN_ID, "canceled")["retryable"]
    request(stage + "/retry", 204, actor="staff", body={})
    assert wait_for_stage(onboarding, RUN_ID, "review")["attempts"] == 2
    request(path + "/publish", 409, actor="staff", method="POST")
    request(stage + "/review", 204, actor="staff", body={"accept": [0]})
    release = request(path + "/publish", actor="staff", method="POST")["release"]
    assert request(path + "/publish", actor="staff", method="POST")["release"] == release
    progress = request(onboarding, actor="staff")
    assert progress["release"] == release and progress["vehicle"] == vehicle
    assert next(item for item in progress["stages"] if item["id"] == "procedures")["verified"] == ["Fixture procedure"]
    assert progress["runs"][0]["jobs"][0]["status"] == "published"
    assert stage_events(stage) == [
        "published", "reviewed", "review", "running", "retried", "canceled", "review", "running", "queued"
    ]
    env["SMOKE_VEHICLE"] = vehicle
    return source


def verify_tecrmi_live_only(fixture, repair):
    source_id = "tecrmi-manuals"
    path = f"/api/sources/{source_id}"
    _, objects, calls, storage_requests = fixture
    source = request("/api/workspace", actor="staff")["sources"][source_id]
    assert source["name"] == "TecRMI Manuals" and source["status"] == "inactive"
    assert source["url"] == "https://tecrmi-services.tecalliance.net/docs/ServiceRest.html#Manuals"
    assert source["mode"] == "API only" and source["cache_hours"] == 0
    assert source["stage"] == "procedures" and source["license"] == ""
    for field in ("retain_raw", "retain_derived", "publish", "ai", "procedure_file", "procedure_api"):
        assert source[field] is False, field
    assert repair.sql(
        "SELECT details ? 'procedure_connector' FROM sources WHERE id='tecrmi-manuals'"
    ) == "f"

    vehicle = request("/api/vehicles", actor="staff", body={
        "id": "", "year": "2024", "make": "Fixture Mobility", "model": "Atlas Fixture",
        "type": "Car", "market": "United States", "context": ["RMI-FIXTURE-A"],
    })["id"]
    lookup = {"vehicle": vehicle}
    before_objects = dict(objects)
    before_storage_requests = len(storage_requests)
    before_gemini = list(repair.gemini_requests)
    request(path + "/lookup", 401, body=lookup)
    request(path + "/lookup", 403, actor="staff", body=lookup)
    policy = {
        "revision": 1, "status": "active", "license": "Synthetic live-only TecRMI permission",
        "retain_raw": False, "retain_derived": False, "publish": False, "cache_hours": 0,
    }
    request(path, 204, actor="staff", body=policy)
    request(path + "/lookup", 409, actor="staff", body=lookup)
    assert TECRMI_MANUAL_PATH not in calls
    expected = tecrmi_manual_payload(1)
    assert expected["manual_id"] == 6031 and "Fixture cover procedure" in expected["html"]
    tested = request(path + "/test", actor="staff", body=lookup)
    assert tested["data"] == expected
    assert tested["served_from"] == "provider" and tested["cache_status"] == "off"
    assert calls[TECRMI_MANUAL_PATH] == 1
    request(path + "/lookup", 409, actor="staff", body=lookup)
    request(path + "/confirm", 204, actor="staff", body={"test_id": tested["test_id"]})
    for count in (2, 3):
        result = request(path + "/lookup", actor="staff", body=lookup)
        assert result["data"] == tecrmi_manual_payload(count)
        assert result["served_from"] == "provider" and result["cache_status"] == "off"
        assert calls[TECRMI_MANUAL_PATH] == count

    for table in ("source_api_cache", "raw_artifacts", "repair_raw_intents", "repair_import_candidates"):
        assert repair.sql(f"SELECT count(*) FROM {table} WHERE source_id='tecrmi-manuals'") == "0", table
    assert repair.sql(
        "SELECT count(*) FROM stage_jobs WHERE input->>'source_id'='tecrmi-manuals'"
    ) == "0"
    result = repair.search(vehicle, expected=404)
    assert result["error"]["code"] == "vehicle_information_not_published"
    assert objects == before_objects
    assert len(storage_requests) == before_storage_requests, storage_requests[before_storage_requests:]
    assert repair.gemini_requests == before_gemini


def verify_source_api(fixture):
    _, objects, calls, _ = fixture
    source = "/api/sources/tecdoc"
    policy = {
        "revision": 1, "status": "active", "license": "Synthetic cache permission",
        "retain_raw": False, "retain_derived": False, "publish": False, "cache_hours": 24,
    }
    lookup = {"vehicle": "traverse"}
    request(source + "/lookup", 401, body=lookup)
    request(source + "/lookup", 403, actor="staff", body=lookup)
    request(source, 204, actor="staff", body=policy)
    assert api_readiness() == "untested"
    request(source + "/lookup", 409, actor="staff", body=lookup)
    request(source + "/confirm", 409, actor="staff", body={"test_id": "missing"})
    result = request(source + "/test", actor="staff", body=lookup)
    assert result["served_from"] == "provider" and result["cache_status"] == "stored"
    assert api_readiness() == "awaiting_confirmation"
    assert len(objects) == 1 and calls["Traverse"] == 1
    assert list(map(json.loads, objects.values())) == [result["data"]]
    request(source + "/lookup", 409, actor="staff", body=lookup)
    request(source + "/confirm", 204, actor="staff", body={"test_id": result["test_id"]})
    assert api_readiness() == "ready"
    assert request("/api/vehicles/traverse/onboarding", actor="staff")["sources"]["tecdoc"]["readiness"]["status"] == "ready"
    verify_source_cache_hit(fixture)

    montero = {"vehicle": "montero"}
    first = request(source + "/lookup", actor="staff", body=montero)
    assert first["served_from"] == "provider" and first["cache_status"] == "stored"
    time.sleep(1.1)
    second = request(source + "/lookup", actor="staff", body=montero)
    assert second["served_from"] == "provider" and second["data"] != first["data"]
    assert calls["Montero"] == 2

    def add_vehicle(model):
        return request("/api/vehicles", actor="staff", body={
            "id": "", "year": "2024", "make": "Fixture", "model": model,
            "type": "Car", "market": "United States", "context": []
        })["id"]

    no_store = {"vehicle": add_vehicle("No store fixture")}
    for _ in range(2):
        result = request(source + "/lookup", actor="staff", body=no_store)
        assert result["cache_status"] == "provider_policy" and result["served_from"] == "provider"
    assert calls["No store fixture"] == 2

    invalid = {"vehicle": add_vehicle("Invalid fixture")}
    request(source + "/test", 502, actor="staff", body=invalid)
    assert api_readiness() == "failed"
    request(source + "/lookup", 409, actor="staff", body=lookup)

    result = request(source + "/test", actor="staff", body=lookup)
    request(source + "/confirm", 204, actor="staff", body={"test_id": result["test_id"]})
    assert calls["Traverse"] == 2


def api_readiness():
    return request("/api/workspace", actor="staff")["sources"]["tecdoc"]["readiness"]["status"]


def verify_source_cache_hit(fixture):
    _, _, calls, _ = fixture
    before = calls["Traverse"]
    result = request("/api/sources/tecdoc/lookup", actor="staff", body={"vehicle": "traverse"})
    assert result["served_from"] == "cache" and calls["Traverse"] == before


def revoke_source_cache():
    source = "/api/sources/tecdoc"
    request(source, 204, actor="staff", body={
        "revision": 2, "status": "inactive", "license": "Fixture removed",
        "retain_raw": False, "retain_derived": False, "publish": False, "cache_hours": 0,
    })
    request(source + "/lookup", 403, actor="staff", body={"vehicle": "traverse"})
    assert api_readiness() == "inactive"


def main():
    backoffice_bin, main_bin = map(lambda path: str(Path(path).resolve()), sys.argv[1:])
    repairs, gemini_requests, storage_controls = {}, [], {}
    with tempfile.TemporaryDirectory(prefix="garageaid-smoke-") as root, source_api_fixture(repairs, gemini_requests, storage_controls) as fixture:
        connectors = {
            "tecdoc": {"url": fixture[0] + "/provider", "result_pointer": "/records",
                       "bearer_token": "fixture-provider-key"},
            "tecrmi-manuals": {"url": fixture[0] + TECRMI_MANUAL_PATH, "result_pointer": "/manual",
                               "bearer_token": "fixture-tecrmi-key"},
        }
        repair = RepairImports(request, MAIN_ORIGIN, fixture[1], fixture[2], repairs, gemini_requests,
                               os.environ["BACKOFFICE_DATABASE_URL"], storage_controls)
        env = dict(os.environ, BACKOFFICE_BIND=f"127.0.0.1:{BACKOFFICE_PORT}", BACKOFFICE_ORIGIN=ORIGIN,
                   BACKOFFICE_DEV_LOGIN="true", BACKOFFICE_CONSUMER_KEY=KEY,
                   BACKOFFICE_STAFF=json.dumps({"other-operator": ["operator"], "reviewer-only": ["reviewer"]}),
                   BACKOFFICE_DEV_STORAGE_ORIGIN=fixture[0],
                   BACKOFFICE_API_CACHE_BUCKET="fixture-api-cache",
                   BACKOFFICE_RAW_BUCKET="fixture-raw",
                   BACKOFFICE_API_CONNECTORS=json.dumps(connectors),
                   GARAGEAID_BIND=f"127.0.0.1:{MAIN_PORT}", GARAGEAID_BEARER_TOKEN=MAIN_TOKEN,
                   BACKOFFICE_LOCAL_PORT=str(BACKOFFICE_PORT),
                   GARAGEAID_DB_PATH=root + "/main.sqlite3", GARAGEAID_WORK_ROOT=root + "/work",
                   GARAGEAID_CONVERSATION_PROVIDER="openai", OPENAI_API_KEY="unused-in-smoke-test")
        env.pop("GEMINI_API_KEY", None)
        with subprocess.Popen([main_bin], cwd=root, env=env) as main_server:
            try:
                env.update(GEMINI_API_KEY="fixture-gemini-key", BACKOFFICE_DEV_GEMINI_ORIGIN=fixture[0])
                wait_ready(main_server, MAIN_ORIGIN)
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        source = prepare(env)
                        assert repair.sql(
                            "SELECT details ? 'procedure_connector' FROM sources WHERE id='nissan-techinfo'"
                        ) == "f", "Expected a TechInfo source without a stored repair connector"
                        assert repair.sql(
                            "SELECT details ? 'procedure_connector' FROM sources WHERE id='motor-service-procedures'"
                        ) == "f", "Expected a MOTOR source without a stored repair connector"
                        verify_tecrmi_live_only(fixture, repair)
                        verify_source_api(fixture)
                        expired_objects = {
                            key for key, payload in fixture[1].items()
                            if json.loads(payload)[0]["call"] == 1
                        }
                        assert len(expired_objects) == 2
                        check_release(backoffice, main_server, env)
                        repair.verify_files()
                        repair.prepare_document_sources()
                        upload_file = repair.interrupt_approved_file(backoffice)
                    finally:
                        backoffice.terminate()
                for source_id in (repair.api_source, repair.connector_source, repair.scoped_api_source,
                                  repair.wiring_source):
                    connectors[source_id] = {"url": fixture[0] + "/repair", "bearer_token": "fixture-repair-key"}
                connectors[repair.connector_source]["url"] += "?edition=fixture"
                connectors[repair.conflicting_connector_source] = {
                    "url": fixture[0] + "/repair?engine=CONFLICT", "bearer_token": "fixture-repair-key",
                }
                env["BACKOFFICE_API_CONNECTORS"] = json.dumps(connectors)
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        repair.verify_recovered_file(upload_file, STAFF_FIXTURES)
                        check_release(backoffice, main_server, env)
                        verify_source_cache_hit(fixture)
                        for _ in range(40):
                            if expired_objects.isdisjoint(fixture[1]):
                                break
                            time.sleep(0.05)
                        assert expired_objects.isdisjoint(fixture[1]), "Expired cache objects were not collected"
                        revoke_source_cache()
                        stage = f"/api/runs/{RUN_ID}/stages/procedures"
                        assert stage_events(stage)[:2] == ["published", "reviewed"]
                        request(f"/api/sources/{source}", 204, actor="staff", body={
                            "revision": 2, "status": "inactive", "license": "Fixture removed",
                            "retain_raw": False, "retain_derived": False, "publish": False
                        })
                        path = "/v1/vehicle-information/" + env["SMOKE_VEHICLE"]
                        assert request(path, actor="consumer")["records"] == []
                        repair.activate_api()
                        repair.verify_documents()
                        missing_rotated = repair.prepare_missing_rotating_archive()
                        upload_probe = repair.prepare_raw_upload()
                        interrupted = repair.interrupt(backoffice)
                    finally:
                        backoffice.terminate()
                env["BACKOFFICE_RAW_BUCKET"] = "fixture-raw-replacement"
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        repair.verify_recovery(interrupted)
                        repair.verify_missing_rotating_archive(missing_rotated)
                        repair.interrupt_raw_upload(backoffice, upload_probe)
                    finally:
                        backoffice.terminate()
                env["BACKOFFICE_RAW_BUCKET"] = "fixture-raw-third"
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        repair.verify_recovered_upload(upload_probe)
                        repair.verify_revocation()
                    finally:
                        backoffice.terminate()
                connectors[repair.connector_source]["url"] = fixture[0] + "/repair-alternate?edition=fixture"
                env["BACKOFFICE_API_CONNECTORS"] = json.dumps(connectors)
                env["BACKOFFICE_RAW_BUCKET"] = "fixture-raw-replacement"
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        repair.verify_replacement_bucket()
                        repair.verify_connector_change()
                        repair.verify_revoked_before_dispatch()
                    finally:
                        backoffice.terminate()
                del env["BACKOFFICE_RAW_BUCKET"]
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        repair.verify_unavailable_bucket()
                    finally:
                        backoffice.terminate()
            finally:
                main_server.terminate()
    print("Verified onboarding, review and publication, live-source caching, and licensed repair imports across restart")


if __name__ == "__main__":
    main()
