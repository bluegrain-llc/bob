#!/usr/bin/env python3
"""Compare fresh Claude CLI startup and schema overhead using synthetic fixtures.

Requires an existing CLI login and uses its account allowance. No native tools
or user customization is enabled. Every model step starts a fresh private CLI;
there is no native history reuse. Prepared variants wait before submitting any
input. Both that excluded preparation and total wall time are reported. All
variants await a successful process exit and validate the complete response.
Microphone, actual camera acquisition and speech playback are excluded.
"""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import queue
import signal
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("providers", ROOT / "scripts/benchmark-garageaid-providers.py")
b = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b)
SCHEMA = json.loads(b.SCHEMA)


def envelope(value):
    if not isinstance(value, dict) or set(value) != {"answer", "tool", "arguments"}:
        raise ValueError("Invalid response fields")
    if any(not isinstance(v, str) for v in value.values()):
        raise ValueError("Invalid response field type")
    if value["tool"] not in SCHEMA["properties"]["tool"]["enum"]:
        raise ValueError("Unknown app tool")
    if len(json.dumps(value).encode()) > 65536 or any(len(v) > 32000 for v in value.values()):
        raise ValueError("Oversized response")
    if not isinstance(json.loads(value["arguments"]), dict):
        raise ValueError("Arguments must encode an object")
    return value


def result_output(event, schema):
    if event.get("subtype") != "success" or event.get("is_error") is not False:
        raise ValueError("Unsuccessful terminal result")
    if schema:
        return envelope(event.get("structured_output"))
    raw = event.get("result")
    if not isinstance(raw, str):
        raise ValueError("Missing terminal text")
    raw = raw.strip()
    # Accept one exact outer JSON fence, never prose or a JSON substring.
    for prefix in ("```json\n", "```\n"):
        if raw.startswith(prefix) and raw.endswith("\n```"):
            raw = raw[len(prefix):-4]
            break
    return envelope(json.loads(raw))


def phase(payload, image, model, schema, preparation):
    started = time.monotonic()
    deadline = started + 90
    env = {k: v for k, v in os.environ.items() if k not in (
        "OPENAI_API_KEY", "GARAGEAID_BEARER_TOKEN", "GEMINI_API_KEY",
        "ANTHROPIC_API_KEY", "DEEPSEEK_API_KEY",
    )}
    env["MAX_THINKING_TOKENS"] = "0"
    rules = b.RULES
    if not schema:
        rules += "\nReturn exactly one JSON object matching this schema, without commentary:\n" + b.SCHEMA
    args = [
        "claude", "--print", "--model", model, "--effort", "low",
        "--safe-mode", "--restricted", "--setting-sources", "",
        "--settings", '{"disableAllHooks":true,"alwaysThinkingEnabled":false}',
        "--tools", "", "--strict-mcp-config", "--mcp-config", '{"mcpServers":{}}',
        "--disable-slash-commands", "--no-chrome", "--no-session-persistence",
        "--system-prompt", rules, "--output-format", "stream-json",
        "--input-format", "stream-json", "--verbose", "--include-partial-messages",
    ]
    if schema:
        args += ["--json-schema", b.SCHEMA]
    content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
    if image:
        content.append({"type": "image", "source": {
            "type": "base64", "media_type": "image/jpeg",
            "data": b.base64.b64encode(b.IMAGE).decode(),
        }})
    message = json.dumps({"type": "user", "message": {"role": "user", "content": content}}) + "\n"
    with tempfile.TemporaryDirectory(prefix="garageaid-fresh-claude-") as directory:
        process = subprocess.Popen(
            args, cwd=directory, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, start_new_session=True, env=env,
        )
        events = queue.Queue()

        def read():
            total = 0
            try:
                while True:
                    line = process.stdout.readline(2 * 1024 * 1024 + 1)
                    total += len(line)
                    if total > 2 * 1024 * 1024:
                        raise ValueError("Oversized CLI stream")
                    if not line:
                        break
                    if line.strip():
                        events.put((json.loads(line), time.monotonic()))
            except (ValueError, OSError) as error:
                events.put(error)
            finally:
                events.put(None)

        reader = threading.Thread(target=read, daemon=True)
        reader.start()
        try:
            if preparation:
                time.sleep(preparation)
            submitted = time.monotonic()
            process.stdin.write(message.encode())
            process.stdin.close()
            terminal = None
            result = None
            first_delta = None
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError("Fresh Claude deadline")
                item = events.get(timeout=remaining)
                if item is None:
                    break
                if isinstance(item, Exception):
                    raise item
                event, at = item
                if not isinstance(event, dict) or terminal is not None:
                    raise ValueError("Invalid event or output after terminal result")
                if event.get("type") in ("assistant", "result") and at < submitted:
                    raise ValueError("Model output preceded fixture input")
                frame = event.get("event")
                delta = frame.get("delta", {}) if isinstance(frame, dict) else {}
                if first_delta is None and (delta.get("text") or delta.get("partial_json")):
                    first_delta = round((at - submitted) * 1000)
                if event.get("type") == "result":
                    terminal = at
                    result = event
            eof = time.monotonic()
            code = process.wait(timeout=max(0.001, deadline - eof))
            ended = time.monotonic()
            if code or terminal is None:
                raise ValueError("CLI failed or omitted terminal result")
            output = result_output(result, schema)
            return output, {
                "ms": round((ended - submitted) * 1000),
                "preparation_before_input_ms": round((submitted - started) * 1000),
                "total_wall_ms": round((ended - started) * 1000),
                "terminal_result_ms": round((terminal - submitted) * 1000),
                "result_to_exit_ms": round((ended - terminal) * 1000),
                "first_delta_ms": first_delta,
                "api_ms": result.get("duration_api_ms"),
                "internal_turns": result.get("num_turns"),
                "native_history_retained": False,
            }
        finally:
            # Also kill surviving descendants after a parent has exited.
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            process.wait()
            reader.join(timeout=1)
            if not process.stdin.closed:
                process.stdin.close()
            process.stdout.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--prepare-seconds", type=float, default=1.5)
    parser.add_argument("--variants", nargs="+", choices=("cold_schema", "cold_json", "prepared_schema", "prepared_json"),
                        default=["cold_schema", "cold_json", "prepared_schema", "prepared_json"])
    parser.add_argument("--extended", action="store_true")
    options = parser.parse_args()
    if not 0 <= options.prepare_seconds <= 5:
        parser.error("Preparation must be between zero and five seconds")
    original = b.phase
    ok = True
    try:
        for repeat in range(options.repeats):
            cases = ["text", "photo", "negative"]
            if options.extended and repeat == 0:
                cases += ["video_start", "video_stop", "context", "isolation", "search", "delete", "mechanical"]
            for case in cases:
                variants = options.variants if repeat % 2 == 0 else options.variants[::-1]
                for variant in variants:
                    b.phase = lambda provider, payload, image, model, effort: phase(
                        payload, image, model, variant.endswith("schema"),
                        options.prepare_seconds if variant.startswith("prepared") else 0,
                    )
                    start = time.monotonic()
                    try:
                        row = b.trial("haiku", case)
                    except Exception as error:
                        # Only synthetic fixture errors; never print upstream bodies.
                        row = {"ok": False, "case": case, "error": type(error).__name__}
                    row.update(variant=variant, repeat=repeat,
                               trial_wall_ms=round((time.monotonic() - start) * 1000))
                    ok = ok and row["ok"]
                    print(json.dumps(row, ensure_ascii=False), flush=True)
    finally:
        b.phase = original
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
