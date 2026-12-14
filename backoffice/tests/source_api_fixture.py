"""Loopback JSON provider and GCS protocol fixture for the backoffice smoke test."""

from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from threading import Thread
from urllib.parse import parse_qs, unquote, urlsplit


@contextmanager
def source_api_fixture():
    objects = {}
    calls = {}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def send(self, code, payload=None, cache_control=None):
            raw = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
            self.send_response(code)
            if cache_control:
                self.send_header("Cache-Control", cache_control)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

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
            name = unquote(url.path.split("/o/", 1)[1])
            assert self.headers["Authorization"] == "Bearer local-storage-fixture"
            assert parse_qs(url.query) == {"alt": ["media"], "generation": ["1"]}
            self.send(200, objects[name]) if name in objects else self.send(404)

        def do_POST(self):
            url = urlsplit(self.path)
            assert url.path == "/upload/storage/v1/b/fixture-api-cache/o"
            assert self.headers["Authorization"] == "Bearer local-storage-fixture"
            params = parse_qs(url.query)
            assert params["ifGenerationMatch"] == ["0"]
            name = params["name"][0]
            assert name.startswith("api-cache/") and name not in objects
            objects[name] = self.rfile.read(int(self.headers["Content-Length"]))
            self.send(200, {"generation": "1"})

        def do_DELETE(self):
            name = unquote(urlsplit(self.path).path.split("/o/", 1)[1])
            self.send(204 if objects.pop(name, None) is not None else 404)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        origin = f"http://127.0.0.1:{server.server_port}"
        yield origin, objects, calls
    finally:
        server.shutdown()
        thread.join()
        server.server_close()
