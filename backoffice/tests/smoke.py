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
RUN_ID = str(uuid.uuid4())


def request(path, expected=200, body=None, *, actor=None, origin=ORIGIN, base=ORIGIN, method=None):
    headers = {"Origin": origin}
    content = None
    if body is not None:
        content = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if actor in {"consumer", "main"}:
        headers["Authorization"] = "Bearer " + (KEY if actor == "consumer" else MAIN_TOKEN)
    url = urllib.request.Request(base + path, content, headers, method=method)
    fetch = STAFF.open if actor == "staff" else urllib.request.urlopen
    try:
        result = fetch(url, timeout=3)
    except urllib.error.HTTPError as error:
        result = error
    with result:
        raw = result.read()
        assert result.status == expected, (url.full_url, result.status, expected, raw[:400])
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
    assert any(item["mode"] == "API only" and item["status"] == "inactive"
               for item in workspace["sources"].values())
    assert not workspace["ai_configured"]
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


def main():
    backoffice_bin, main_bin = map(lambda path: str(Path(path).resolve()), sys.argv[1:])
    with tempfile.TemporaryDirectory(prefix="garageaid-smoke-") as root:
        env = dict(os.environ, BACKOFFICE_BIND=f"127.0.0.1:{BACKOFFICE_PORT}", BACKOFFICE_ORIGIN=ORIGIN,
                   BACKOFFICE_DEV_LOGIN="true", BACKOFFICE_CONSUMER_KEY=KEY,
                   GARAGEAID_BIND=f"127.0.0.1:{MAIN_PORT}", GARAGEAID_BEARER_TOKEN=MAIN_TOKEN,
                   BACKOFFICE_LOCAL_PORT=str(BACKOFFICE_PORT),
                   GARAGEAID_DB_PATH=root + "/main.sqlite3", GARAGEAID_WORK_ROOT=root + "/work",
                   GARAGEAID_CONVERSATION_PROVIDER="openai", OPENAI_API_KEY="unused-in-smoke-test")
        env.pop("GEMINI_API_KEY", None)
        with subprocess.Popen([main_bin], cwd=root, env=env) as main_server:
            try:
                wait_ready(main_server, MAIN_ORIGIN)
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        source = prepare(env)
                        check_release(backoffice, main_server, env)
                    finally:
                        backoffice.terminate()
                with subprocess.Popen([backoffice_bin], cwd=root, env=env) as backoffice:
                    try:
                        wait_ready(backoffice, ORIGIN)
                        check_release(backoffice, main_server, env)
                        stage = f"/api/runs/{RUN_ID}/stages/procedures"
                        assert stage_events(stage)[:2] == ["published", "reviewed"]
                        request(f"/api/sources/{source}", 204, actor="staff", body={
                            "revision": 2, "status": "inactive", "license": "Fixture removed",
                            "retain_raw": False, "retain_derived": False, "publish": False
                        })
                        path = "/v1/vehicle-information/" + env["SMOKE_VEHICLE"]
                        assert request(path, actor="consumer")["records"] == []
                    finally:
                        backoffice.terminate()
            finally:
                main_server.terminate()
    print("Verified stage progress, cancel and retry history, review gates, publication, scoped search and source removal across restart")


if __name__ == "__main__":
    main()
