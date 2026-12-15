"""Loopback JSON provider and GCS protocol fixture for the backoffice smoke test."""

from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
from threading import Thread
from urllib.parse import parse_qs, unquote, urlsplit


TECRMI_MANUAL_PATH = "/tecrmi-manual"
TECRMI_MANUAL_FIXTURE = Path(__file__).parent / "fixtures" / "tecrmi-manuals.json"


def tecrmi_manual_payload(response_number):
    fixture = json.loads(TECRMI_MANUAL_FIXTURE.read_text())
    selected, = (
        row for row in fixture["manual_html"]
        if (row["type_id"], row["country_code"], row["language_code"], row["manual_id"])
        == (71021, "US", "en", 6031)
    )
    heading = "Fixture cover procedure</h1>"
    html = selected["html"]
    assert html.count(heading) == 1
    html = html.replace(heading, f"Fixture cover procedure (response {response_number})</h1>", 1)
    return {"manual_id": selected["manual_id"], "html": html}


@contextmanager
def source_api_fixture(repairs, gemini_requests, storage_controls):
    objects = {}
    calls = {}
    generations = {}
    storage_requests = []
    bucket_prefixes = {"fixture-raw-replacement": "replacement/", "fixture-raw-third": "third/"}

    def storage_name(url, name):
        bucket = url.path.split("/b/", 1)[1].split("/", 1)[0]
        return bucket_prefixes.get(bucket, "") + name

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def send(self, code, payload=None, cache_control=None, pause=None):
            raw = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
            self.send_response(code)
            if cache_control:
                self.send_header("Cache-Control", cache_control)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            if pause and "entered" in pause and not pause["entered"].is_set():
                # Only the first acquisition pauses, leaving the replacement worker free to retry.
                pause["entered"].set()
                assert pause["release"].wait(12), "Test did not release the repair API"
            try:
                self.wfile.write(raw)
            except (BrokenPipeError, ConnectionResetError):
                # The recovery probe stops the worker while its request is open.
                pass

        def do_GET(self):
            url = urlsplit(self.path)
            if url.path == "/provider":
                assert self.headers["Authorization"] == "Bearer fixture-provider-key"
                fields = parse_qs(url.query)
                model = fields["model"][0]
                calls[model] = calls.get(model, 0) + 1
                assert "modelYear" in fields and "market" in fields and "make" in fields
                if model == "Invalid fixture":
                    return self.send(200, {"error": "Invalid coverage"})
                cache_control = {"Montero": "max-age=1", "No store fixture": "no-store"}.get(model)
                return self.send(200, {"records": [{"model": model, "call": calls[model]}]}, cache_control)
            if url.path == TECRMI_MANUAL_PATH:
                assert self.headers["Authorization"] == "Bearer fixture-tecrmi-key"
                assert parse_qs(url.query) == {
                    "make": ["Fixture Mobility"], "model": ["Atlas Fixture"],
                    "modelYear": ["2024"], "market": ["United States"],
                    "configuration": ["RMI-FIXTURE-A"],
                }
                calls[TECRMI_MANUAL_PATH] = calls.get(TECRMI_MANUAL_PATH, 0) + 1
                return self.send(200, {"manual": tecrmi_manual_payload(calls[TECRMI_MANUAL_PATH])}, "max-age=3600")
            if url.path in {"/repair", "/repair-alternate"}:
                assert self.headers["Authorization"] == "Bearer fixture-repair-key"
                fields = parse_qs(url.query)
                operation, = fields["operation"]
                reply = repairs[operation]
                fixed = {"edition": [reply["edition"]]} if "edition" in reply else {}
                if stage := reply.get("stage"):
                    fixed["stage"] = [stage]
                assert fields == {
                    "operation": [operation], "make": ["Example Motors"], "model": ["Model A"],
                    "modelYear": ["2024"], "market": ["United States"], "type": ["Car"],
                    "engine": ["ENGINE-A"], "buildDate": ["2024-05-01"],
                    "generation": ["GEN-A"], "transmission": [repairs[operation].get("transmission", "GEARBOX-A")],
                    "drivetrain": ["DRIVE-A"], "body": ["BODY-A"], "ecu": ["ECU-A"],
                    "production": ['{"factory":"PLANT-A"}'],
                } | fixed
                calls[operation] = calls.get(operation, 0) + 1
                assert url.path == reply.get("path", "/repair")
                if headers := reply.get("before_headers"):
                    headers["entered"].set()
                    assert headers["release"].wait(12), "Test did not release the repair response headers"
                return self.send(200, reply.get("raw", reply["document"]), reply.get("cache_control"), reply)
            storage_requests.append(("GET", self.path))
            name = unquote(url.path.split("/o/", 1)[1])
            assert self.headers["Authorization"] == "Bearer local-storage-fixture"
            name = storage_name(url, name)
            if storage_controls.get(name, {}).get("deny_read"):
                return self.send(403)
            query = parse_qs(url.query)
            current = str(generations.get(name, 0))
            if not query:
                return self.send(200, {"generation": current}) if name in objects else self.send(404)
            assert query["alt"] == ["media"]
            valid = name in objects and query.get("generation", [current]) == [current]
            return self.send(200, objects[name]) if valid else self.send(404)

        def do_POST(self):
            url = urlsplit(self.path)
            if url.path.startswith("/v1beta/models/") and url.path.endswith(":generateContent"):
                assert self.headers["x-goog-api-key"] == "fixture-gemini-key"
                gemini_requests.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
                text = json.dumps({"stages": ["recalls"]})
                return self.send(200, {"candidates": [{"content": {"parts": [{"text": text}]}}]})
            storage_requests.append(("POST", self.path))
            assert url.path in {
                "/upload/storage/v1/b/fixture-api-cache/o",
                "/upload/storage/v1/b/fixture-raw/o",
                "/upload/storage/v1/b/fixture-raw-replacement/o",
                "/upload/storage/v1/b/fixture-raw-third/o",
            }
            assert self.headers["Authorization"] == "Bearer local-storage-fixture"
            params = parse_qs(url.query)
            assert params["ifGenerationMatch"] == ["0"]
            name = params["name"][0]
            prefix = "api-cache/" if "/fixture-api-cache/" in url.path else "sources/"
            assert name.startswith(prefix)
            body = self.rfile.read(int(self.headers["Content-Length"]))
            name = storage_name(url, name)
            control = storage_controls.get(name, {})
            if control.get("fail"):
                return self.send(503)
            if name in objects:
                return self.send(412)
            objects[name] = body
            generations[name] = generations.get(name, 0) + 1
            if "entered" in control and not control["entered"].is_set():
                control["entered"].set()
                assert control["release"].wait(24), "Test did not release the storage response"
            self.send(200, {"generation": str(generations[name])})

        def do_DELETE(self):
            storage_requests.append(("DELETE", self.path))
            name = unquote(urlsplit(self.path).path.split("/o/", 1)[1])
            self.send(204 if objects.pop(name, None) is not None else 404)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        origin = f"http://127.0.0.1:{server.server_port}"
        yield origin, objects, calls, storage_requests
    finally:
        server.shutdown()
        thread.join()
        server.server_close()
