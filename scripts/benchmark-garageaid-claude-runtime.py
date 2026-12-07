#!/usr/bin/env python3
"""Opt-in fresh-process vs persistent Claude CLI fixture timing.

Requires an existing Claude CLI login; this is not free Anthropic API access.
Uses GarageAid's exact instructions/schema and synthetic text/red JPEG fixtures only.
Warm CLI samples RETAIN native conversation history, unlike Codex's isolated
per-step threads. They are exploratory and cannot establish safe app replacement
or cross-dialog isolation. Timings exclude microphone, real camera and TTS.
The first turn includes startup; alternating measured turns each have a 90s
whole-phase deadline. Native tools/customizations and disk session saving are off.
"""
import argparse
import importlib.util
import json
import os
import pathlib
import queue
import signal
import subprocess
import tempfile
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("bench", ROOT / "scripts/benchmark-garageaid-providers.py")
b = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b)


class Client:
    def __init__(self, model):
        self.model = model
        self.previous_api_ms = 0
        self.started = time.monotonic()
        self.first = True
        self.dir = tempfile.TemporaryDirectory(prefix="garageaid-persistent-claude-")
        self.errors = tempfile.TemporaryFile()
        args = [
            "claude",
            "--print",
            "--model",
            model,
            "--effort",
            "low",
            "--safe-mode",
            "--restricted",
            "--setting-sources",
            "",
            "--settings",
            '{"disableAllHooks":true,"alwaysThinkingEnabled":false}',
            "--tools",
            "",
            "--strict-mcp-config",
            "--mcp-config",
            '{"mcpServers":{}}',
            "--disable-slash-commands",
            "--no-chrome",
            "--no-session-persistence",
            "--system-prompt",
            b.RULES,
            "--json-schema",
            b.SCHEMA,
            "--output-format",
            "stream-json",
            "--input-format",
            "stream-json",
            "--verbose",
            "--include-partial-messages",
        ]
        self.p = subprocess.Popen(
            args,
            cwd=self.dir.name,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=self.errors,
            text=True,
            start_new_session=True,
            env={**os.environ, "MAX_THINKING_TOKENS": "0"},
        )
        self.q = queue.Queue()

        def read():
            try:
                for line in self.p.stdout:
                    self.q.put(json.loads(line))
            except (ValueError, OSError):
                pass
            finally:
                self.q.put(None)

        self.reader = threading.Thread(target=read, daemon=True)
        self.reader.start()

    def phase(self, provider, payload, image, model, effort):
        if provider != "claude" or model != self.model:
            raise ValueError("Persistent fixture provider/model changed")
        content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
        if image:
            content.append(
                {
                    "type": "image",
                    "source": {
                        "type": "base64",
                        "media_type": "image/jpeg",
                        "data": b.base64.b64encode(b.IMAGE).decode(),
                    },
                }
            )
        start = self.started if self.first else time.monotonic()
        self.first = False
        self.p.stdin.write(
            json.dumps(
                {"type": "user", "message": {"role": "user", "content": content}},
                ensure_ascii=False,
            )
            + "\n"
        )
        self.p.stdin.flush()
        first = None
        while True:
            remaining = 90 - (time.monotonic() - start)
            if remaining <= 0:
                raise TimeoutError("Claude phase exceeded 90 seconds")
            try:
                e = self.q.get(timeout=remaining)
            except queue.Empty:
                raise TimeoutError("Claude phase exceeded 90 seconds") from None
            if not isinstance(e, dict):
                raise RuntimeError("Claude exited or returned an invalid frame")
            frame = e.get("event")
            delta = frame.get("delta", {}) if isinstance(frame, dict) else {}
            if first is None and (delta.get("text") or delta.get("partial_json")):
                first = round((time.monotonic() - start) * 1000)
            if e.get("type") == "result":
                if e.get("is_error") or not isinstance(e.get("structured_output"), dict):
                    raise RuntimeError("No successful structured output")
                elapsed = round((time.monotonic() - start) * 1000)
                api_total = e.get("duration_api_ms")
                api_delta = (
                    api_total - self.previous_api_ms
                    if isinstance(api_total, (int, float))
                    else None
                )
                if api_delta is not None:
                    self.previous_api_ms = api_total
                return e["structured_output"], {
                    "ms": elapsed,
                    "first_structured_delta_ms": first,
                    "api_ms": api_delta,
                    "cumulative_api_ms": api_total,
                    "cumulative_model_usage": e.get("modelUsage"),
                    "native_history_retained": True,
                }

    def close(self):
        if self.p.poll() is None:
            try:
                os.killpg(self.p.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
        try:
            self.p.wait(timeout=3)
        except subprocess.TimeoutExpired:
            os.killpg(self.p.pid, signal.SIGKILL)
            self.p.wait()
        self.reader.join(timeout=1)
        self.p.stdin.close()
        self.p.stdout.close()
        self.errors.close()
        self.dir.cleanup()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=("haiku", "sonnet"), default="haiku")
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument(
        "--cases",
        nargs="+",
        choices=("text", "photo", "negative"),
        default=["text", "photo", "negative"],
    )
    options = parser.parse_args()
    original = b.phase
    c = None
    ok = True

    def run(variant, case, repeat=None):
        nonlocal ok
        b.phase = c.phase if variant.startswith("persistent") else original
        try:
            row = b.trial(options.model, case)
        except Exception as e:
            row = {"ok": False, "case": case, "error": type(e).__name__ + ": " + str(e)}
        ok = ok and row["ok"]
        print(
            json.dumps(dict(repeat=repeat, variant=variant, **row), ensure_ascii=False), flush=True
        )

    try:
        c = Client(b.MODELS[options.model][1])
        run("persistent_cold", "text")
        if not ok:
            return 1
        for repeat in range(options.repeats):
            for case in options.cases:
                for variant in (
                    ("fresh", "persistent") if repeat % 2 == 0 else ("persistent", "fresh")
                ):
                    run(variant, case, repeat)
                    if not ok:
                        return 1
    finally:
        if c:
            c.close()
        b.phase = original
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
