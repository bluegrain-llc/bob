#!/usr/bin/env python3
"""Opt-in local CPU model probe; no app actions or external API requests.

Uses the existing Ollama service at 127.0.0.1:11434, GarageAid's unchanged rules/schema
and synthetic Russian fixtures. No credentials, images or personal history enter
the service. Qwen3 0.6B is text-only; photo capability is explicitly unavailable.
All complete outputs validate locally. Timings exclude phone endpointing,
transport, camera and playback. No retries or provider fallback.
"""

import argparse
import http.client
import importlib.util
import json
import pathlib
import platform
import socket
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "fixtures", ROOT / "scripts/benchmark-garageaid-providers.py"
)
fixtures = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixtures)
MODEL = "qwen3:0.6b"


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON key")
        result[key] = value
    return result


def parse(raw):
    return json.loads(raw, object_pairs_hook=unique_object)


class Client:
    def __init__(self, threads):
        self.connection = http.client.HTTPConnection("127.0.0.1", 11434, timeout=30)
        self.threads = threads
        self.phases = []

    def close(self):
        self.connection.close()

    def json(self, path, data=None):
        started = time.monotonic()
        connection = self.connection

        def stop():
            if connection.sock:
                try:
                    connection.sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            connection.close()

        deadline = threading.Timer(30, stop)
        deadline.start()
        try:
            connection.request(
                "GET" if data is None else "POST",
                path,
                None if data is None else json.dumps(data, ensure_ascii=False).encode(),
                {"Content-Type": "application/json"},
            )
            response = connection.getresponse()
            raw = response.read(1_048_577)
            if response.status != 200:
                raise RuntimeError(f"Local Ollama HTTP {response.status}; no retry")
            if len(raw) > 1_048_576:
                raise ValueError("Local response exceeds limit")
            return parse(raw), round((time.monotonic() - started) * 1000)
        finally:
            deadline.cancel()

    def phase(self, provider, payload, image, model, effort):
        assert provider == "local" and model == MODEL and not image
        payload = dict(payload, device_context=dict(payload["device_context"]))
        payload["device_context"]["capabilities"] = dict(
            payload["device_context"]["capabilities"],
            capture_photo=False,
        )
        body = {
            "model": MODEL,
            "messages": [
                {"role": "system", "content": fixtures.RULES},
                {"role": "user", "content": json.dumps(payload, ensure_ascii=False)},
            ],
            "format": json.loads(fixtures.SCHEMA),
            "think": False,
            "stream": False,
            "keep_alive": "2m",
            "options": {
                "temperature": 0,
                "seed": 0,
                "num_ctx": 4096,
                "num_predict": 256,
                "num_thread": self.threads,
            },
        }
        result, wall_ms = self.json("/api/chat", body)
        timing = {
            "ms": wall_ms,
            "transport": "local_ollama_http",
            "think": False,
            "threads": self.threads,
            "image_capability": False,
        }
        for name in [
            "total_duration",
            "load_duration",
            "prompt_eval_count",
            "prompt_eval_duration",
            "prompt_eval_cached_count",
            "eval_count",
            "eval_duration",
            "done_reason",
        ]:
            timing[name] = result.get(name)
        self.phases.append(timing)
        if not result.get("done") or result.get("done_reason") != "stop":
            raise ValueError("Incomplete local output")
        message = result["message"]
        if message.get("thinking") or message.get("tool_calls"):
            raise ValueError("Unexpected thinking or native tools")
        raw = message["content"]
        if len(raw) > 16000:
            raise ValueError("Oversized output")
        output = parse(raw)
        if not isinstance(output, dict) or set(output) != {
            "answer",
            "tool",
            "arguments",
        }:
            raise ValueError("Invalid local envelope")
        if not all(isinstance(v, str) for v in output.values()):
            raise ValueError("Non-string local envelope value")
        if (
            output["tool"]
            not in json.loads(fixtures.SCHEMA)["properties"]["tool"]["enum"]
        ):
            raise ValueError("Unknown local tool")
        arguments = parse(output["arguments"])
        if not isinstance(arguments, dict):
            raise TypeError("Invalid encoded local arguments")
        if output["tool"] == "capture.photo":
            raise ValueError("Unavailable photo capability requested")
        return output, timing


def main(options):
    client = Client(options.threads)
    info, _ = client.json("/api/show", {"model": MODEL})
    if info.get("remote_model") or info.get("remote_host"):
        raise ValueError("Remote model is outside this local probe")
    version, _ = client.json("/api/version")
    tags, _ = client.json("/api/tags")
    selected = next(m for m in tags["models"] if m["name"] == MODEL)
    metadata = {
        "model": MODEL,
        "details": info.get("details"),
        "capabilities": info.get("capabilities"),
        "threads": options.threads,
        "architecture": platform.machine(),
        "runtime": version["version"],
        "digest": selected["digest"],
    }
    fixtures.MODELS["local"] = ("local", MODEL, "disabled")
    fixtures.phase = client.phase
    passed = True
    try:
        for repeat in range(options.repeats):
            for case in options.cases:
                client.phases = []
                started = time.monotonic()
                try:
                    row = fixtures.trial("local", case)
                    if case == "isolation":
                        # Do not let search of unrelated dialogs pass ordinary recall.
                        assert row["output"]["tool"] == "none"
                except Exception as error:  # noqa: BLE001 - retain failed fixtures without executing app tools
                    row = {
                        "ok": False,
                        "case": case,
                        "error_type": type(error).__name__,
                        "error": str(error),
                        "phases": client.phases,
                    }
                passed &= row["ok"]
                row["trial_wall_ms"] = round((time.monotonic() - started) * 1000)
                print(
                    json.dumps(
                        dict(metadata=metadata, repeat=repeat, **row),
                        ensure_ascii=False,
                    ),
                    flush=True,
                )
    finally:
        client.close()
    return 0 if passed else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", action="store_true")
    parser.add_argument("--threads", type=int, choices=[4, 8, 16], default=8)
    parser.add_argument(
        "--cases",
        nargs="+",
        choices=[k for k in fixtures.QUESTIONS if k != "photo"],
        default=[
            "text",
            "negative",
            "video_start",
            "video_stop",
            "context",
            "isolation",
            "search",
            "delete",
            "mechanical",
        ],
    )
    parser.add_argument("--repeats", type=int, choices=range(1, 4), default=1)
    options = parser.parse_args()
    if not options.run:
        parser.error("--run is required; local CPU/model resources will be used")
    raise SystemExit(main(options))
