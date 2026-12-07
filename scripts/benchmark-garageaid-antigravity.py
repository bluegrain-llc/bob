#!/usr/bin/env python3
"""Opt-in GarageAid fixture timings through an existing Antigravity CLI Google login.

Uses synthetic text only, a fresh process/context per phase, Low effort, denied
native actions and no credit overages. The CLI still advertises native tools and
supplies its coding harness; this is not direct Gemini API latency. No production
provider changes or real app actions occur. Photo trials are explicitly skipped:
the documented streaming input accepts text blocks only. Phone costs are excluded.
"""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import signal
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("fixtures", ROOT / "scripts/benchmark-garageaid-providers.py")
fixtures = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixtures)
SETTINGS = {
    "permissions": {"deny": [f"{action}(*)" for action in (
        "command", "read_file", "write_file", "read_url", "execute_url", "mcp", "unsandboxed"
    )]},
    "useG1Credits": False,
    "historySize": 0,
    "toolPermission": "strict",
}
SECRETS = {"OPENAI_API_KEY", "GEMINI_API_KEY", "ANTHROPIC_API_KEY", "DEEPSEEK_API_KEY",
           "GARAGEAID_TOKEN", "GARAGEAID_BEARER_TOKEN"}


def phase(binary, mode, payload, image, model, effort):
    if image:
        raise ValueError("This fixture supports text input only")
    prompt = (
        fixtures.RULES
        + "\n\nYou are GarageAid in a synthetic fixture. Answer ONLY this input using the JSON schema below. "
        "Do not use any native tools, file access, delegation or browser. "
        "Return exactly one JSON object, without Markdown.\nSchema: "
        + fixtures.SCHEMA + "\nGarageAid input: " + json.dumps(payload, ensure_ascii=False)
    )
    args = [binary, "--print", prompt, "--model", model, "--effort", effort,
            "--output-format", "stream-json", "--disable-slash-commands",
            "--settings", json.dumps(SETTINGS), "--print-timeout", "60s"]
    if mode == "schema":
        args += ["--json-schema", fixtures.SCHEMA]
    environment = {key: value for key, value in os.environ.items() if key not in SECRETS}
    with tempfile.TemporaryDirectory(prefix="garageaid-agy-fixture-") as directory, tempfile.TemporaryFile() as errors:
        started = time.monotonic()
        process = subprocess.Popen(args, cwd=directory, env=environment, stdout=subprocess.PIPE,
                                   stderr=errors, stdin=subprocess.DEVNULL, start_new_session=True, text=True)

        def stop():
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass

        timer = threading.Timer(70, stop)
        timer.start()
        first = initialized = completed = result = tools_count = None
        total_bytes = 0
        try:
            while line := process.stdout.readline(1024 * 1024 + 1):
                total_bytes += len(line.encode())
                if len(line) > 1024 * 1024 or total_bytes > 4 * 1024 * 1024:
                    raise RuntimeError("Oversized Antigravity stream")
                event = json.loads(line)
                now = round((time.monotonic() - started) * 1000)
                if event.get("event") == "init":
                    initialized = now
                    tools_count = len(event.get("init", {}).get("tools", []))
                elif event.get("event") == "step_update":
                    update = event["step_update"]
                    if update.get("step_type") == "tool" or update.get("subagent_info"):
                        raise RuntimeError("Unexpected native action")
                    if update.get("step_type") == "agent_response" and update.get("text_delta") and first is None:
                        first = now
                elif event.get("event") == "result":
                    result, completed = event["result"], now
            process.wait(timeout=3)
            elapsed = round((time.monotonic() - started) * 1000)
            if process.returncode or not result or result.get("status") != "SUCCESS":
                # Never echo authentication failures or native log contents.
                raise RuntimeError("Antigravity returned no successful result")
            output = result.get("structured_output") if mode == "schema" else json.loads(result["response"])
            if not isinstance(output, dict) or set(output) != {"answer", "tool", "arguments"}:
                raise ValueError("Invalid GarageAid envelope")
            if any(not isinstance(output[key], str) for key in output):
                raise ValueError("Invalid GarageAid field types")
            if output["tool"] not in json.loads(fixtures.SCHEMA)["properties"]["tool"]["enum"]:
                raise ValueError("Unknown GarageAid action")
            if not isinstance(json.loads(output["arguments"]), dict):
                raise ValueError("Invalid GarageAid action arguments")
            return output, {
                "ms": elapsed, "first_text_delta_ms": first, "result_ms": completed,
                "cli_init_ms": initialized,
                "cli_duration_ms": round(result.get("duration_seconds", 0) * 1000),
                "usage": result.get("usage"), "native_turns": result.get("num_turns"),
                "native_actions": 0, "advertised_native_tools": tools_count,
                "effort": effort, "native_history_retained": False, "output_mode": mode,
            }
        finally:
            timer.cancel()
            if process.poll() is None:
                stop()
                process.wait(timeout=3)
            process.stdout.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--agy-bin", default="agy")
    parser.add_argument("--mode", choices=("json", "schema"), default="json")
    parser.add_argument("--cases", nargs="+", choices=fixtures.QUESTIONS, default=["text", "negative"])
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    options = parser.parse_args()
    fixtures.MODELS["hydrogen_low"] = ("antigravity", "gemini-4-hydrogen-low", "low")
    fixtures.phase = lambda provider, payload, image, model, effort: phase(
        options.agy_bin, options.mode, payload, image, model, effort
    )
    ok = True
    for repeat in range(options.repeats):
        for case in options.cases:
            if case == "photo":
                print(json.dumps({"repeat": repeat, "case": case, "skipped": True,
                                  "reason": "Documented streamed CLI input accepts text blocks only"}), flush=True)
                continue
            try:
                row = fixtures.trial("hydrogen_low", case)
            except Exception as error:
                row = {"ok": False, "case": case, "error": type(error).__name__ + ": " + str(error)}
            ok = ok and row["ok"]
            print(json.dumps({"repeat": repeat, "output_mode": options.mode, **row}, ensure_ascii=False), flush=True)
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
