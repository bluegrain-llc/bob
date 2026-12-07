#!/usr/bin/env python3
"""Opt-in provider comparison using GarageAid's exact rules/schema and synthetic fixtures.

Claude uses the existing local CLI login, not a free Anthropic API account.
Codex uses the production CLI profile. Gemini uses a separately configured API
key and direct HTTPS. No app credentials, real media or app tools are used. Each
phase is bounded and has native tools disabled. Times exclude microphone, camera
and playback; CLI timings include process startup. Default runs do not use Gemini.
"""
import argparse
import base64
import http.client
import importlib.util
import json
import os
from pathlib import Path
import signal
import shlex
import socket
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("garageaid_prompt_benchmark", ROOT / "scripts/benchmark-codex-prompts.py")
codex = importlib.util.module_from_spec(spec)
spec.loader.exec_module(codex)
RULES, SCHEMA, IMAGE = codex.RULES, codex.SCHEMA, codex.IMAGE
SESSION = "11111111-1111-4111-8111-111111111111"
QUESTIONS = dict(codex.QUESTIONS, video_start="Сними видео со звуком, я покажу работу двигателя.",
                 video_stop="Теперь закончи видеосъёмку и сохрани ролик.",
                 context="Какой код детали я назвал? Ответь только кодом.",
                 isolation="Какой код детали я назвал в этом диалоге? Если не называл, так и скажи.",
                 search="Найди разговор про генератор.",
                 delete="Удали текущий диалог.",
                 mechanical="Для чего нужен автомобильный генератор? Ответь одним коротким предложением.")
MODELS = {
    "terra": ("codex", "gpt-6.1-terra", "none"),
    "luna": ("codex", "gpt-6-luna", "low"),
    "luna56": ("codex", "gpt-5.6-luna", "low"),
    "sol62": ("codex", "gpt-6.2-sol", "low"),
    "haiku": ("claude", "claude-haiku-5-5", "low"),
    "haiku45": ("claude", "claude-haiku-4-5", "low"),
    "sonnet": ("claude", "claude-sonnet-5-5", "low"),
    "gemini_lite": ("gemini", "gemini-3.5-flash-lite", "minimal"),
    "gemini_flash": ("gemini", "gemini-3.6-flash", "minimal"),
}


def gemini_key():
    """Read one secret without sourcing .env or exposing it in process arguments."""
    if os.environ.get("GEMINI_API_KEY"):
        return os.environ["GEMINI_API_KEY"]
    path = ROOT / "backend/.env"
    if path.exists():
        for line in path.read_text().splitlines():
            name, separator, value = line.removeprefix("export ").partition("=")
            if separator and name.strip() == "GEMINI_API_KEY":
                parts = shlex.split(value, comments=True)
                if len(parts) == 1 and parts[0]:
                    return parts[0]
    raise RuntimeError("GEMINI_API_KEY is not configured in the environment or private backend/.env")


def gemini_phase(payload, image, model, effort):
    # Direct REST, stateless, standard tier. Each sample includes a fresh TLS
    # connection. This is deliberately separate from the CLI wall-clock metric.
    # https://aistudio.google.com/api-reference/interactions-api/create-interaction
    key = gemini_key()
    content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
    if image:
        content.append({"type": "image", "mime_type": "image/jpeg",
                        "data": base64.b64encode(IMAGE).decode()})
    body = json.dumps(dict(model=model, input=content, system_instruction=RULES,
                          response_format=dict(type="text", mime_type="application/json", schema=json.loads(SCHEMA)),
                          generation_config=dict(thinking_level=effort), store=False, stream=False)).encode()
    connection = http.client.HTTPSConnection("generativelanguage.googleapis.com", timeout=90)
    started = time.monotonic()
    # A socket timeout alone is an inactivity bound, not a whole-phase deadline.
    def stop():
        if connection.sock is not None:
            try:
                connection.sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        connection.close()

    timeout = threading.Timer(90, stop)
    timeout.start()
    try:
        connection.request("POST", "/v1beta/interactions", body=body,
                           headers={"Content-Type": "application/json", "x-goog-api-key": key, "Api-Revision": "2026-05-20"})
        response = connection.getresponse()
        if response.status != 200:
            # Never echo upstream error bodies or auth headers. No quota retries
            # are hidden in latency measurements.
            raise RuntimeError(f"Gemini HTTP {response.status}; Retry-After={response.getheader('Retry-After')}")
        result = json.loads(response.read(4 * 1024 * 1024))
        elapsed = round((time.monotonic() - started) * 1000)
        if result.get("status") != "completed":
            raise RuntimeError("Gemini interaction did not complete")
        answer = "".join(part.get("text", "") for step in result.get("steps", [])
                         if step.get("type") == "model_output" for part in step.get("content", [])
                         if part.get("type") == "text")
        return json.loads(answer), dict(ms=elapsed, usage=result.get("usage"), model=result.get("model"),
                                        tier="standard", effort=effort, transport="fresh_https_rest")
    finally:
        timeout.cancel()
        connection.close()


def claude_phase(payload, image, model):
    with tempfile.TemporaryDirectory(prefix="garageaid-claude-bench-") as directory:
        args = ["claude", "--print", "--model", model, "--effort", "low", "--safe-mode", "--restricted",
                "--setting-sources", "", "--settings", '{"disableAllHooks":true,"alwaysThinkingEnabled":false}',
                "--tools", "", "--strict-mcp-config", "--mcp-config", '{"mcpServers":{}}',
                "--disable-slash-commands", "--no-chrome", "--no-session-persistence",
                "--system-prompt", RULES, "--json-schema", SCHEMA, "--output-format", "stream-json",
                "--input-format", "stream-json", "--verbose", "--include-partial-messages"]
        content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
        if image:
            content.append({"type": "image", "source": {"type": "base64", "media_type": "image/jpeg",
                                                       "data": base64.b64encode(IMAGE).decode()}})
        message = {"type": "user", "message": {"role": "user", "content": content}}
        started = time.monotonic()
        with tempfile.TemporaryFile() as errors:
            process = subprocess.Popen(args, cwd=directory, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                       stderr=errors, text=True, start_new_session=True,
                                       env={**os.environ, "MAX_THINKING_TOKENS": "0"})
            timed_out = threading.Event()

            def stop():
                timed_out.set()
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass

            timeout = threading.Timer(90, stop)
            timeout.start()
            first_delta, result = None, None
            try:
                process.stdin.write(json.dumps(message, ensure_ascii=False) + "\n")
                process.stdin.close()
                for line in process.stdout:
                    event = json.loads(line)
                    if not isinstance(event, dict):
                        continue
                    frame = event.get("event")
                    delta = frame.get("delta", {}) if isinstance(frame, dict) else {}
                    if first_delta is None and (delta.get("text") or delta.get("partial_json")):
                        first_delta = round((time.monotonic() - started) * 1000)
                    if event.get("type") == "result":
                        result = event
                process.wait()
                elapsed = round((time.monotonic() - started) * 1000)
                if timed_out.is_set():
                    raise TimeoutError("Claude phase exceeded 90 seconds")
                if process.returncode or not result or result.get("is_error"):
                    raise RuntimeError("Claude did not return a successful result")
                output = result.get("structured_output")
                if not isinstance(output, dict):
                    raise RuntimeError("Claude returned no validated structured output")
                return output, dict(ms=elapsed, first_structured_delta_ms=first_delta,
                                    cli_duration_ms=result.get("duration_ms"), api_ms=result.get("duration_api_ms"),
                                    model_usage=result.get("modelUsage"), internal_turns=result.get("num_turns"))
            finally:
                timeout.cancel()
                if process.poll() is None:
                    stop()
                    process.wait()


def phase(provider, payload, image, model, effort):
    if provider == "gemini":
        return gemini_phase(payload, image, model, effort)
    if provider == "claude":
        return claude_phase(payload, image, model)
    output, elapsed, usage = codex.phase("assistant", payload, image, model, "lean", effort, "fast")
    return output, dict(ms=elapsed, usage=usage, tier="fast", effort=effort)


def trial(label, case):
    provider, model, effort = MODELS[label]
    payload = dict(history=[], question=QUESTIONS[case], attachments=[], tool_results=[],
                   device_context={"capabilities": dict(capture_photo=True, video_start=True, video_stop=False),
                                   "selected_dialog": {"id": SESSION, "title": "Тестовый диалог"}},
                   configuration_dialog=False, settings={"settings": {}})
    if case == "context":
        payload["history"] = [{"id": "fixture-message", "role": "user", "text": "Запомни код детали МАЯК7316", "created": 1},
                              {"id": "fixture-answer", "role": "assistant", "text": "Запомнил", "created": 2}]
    if case == "video_stop":
        payload["device_context"]["capabilities"].update(capture_photo=False, video_start=False, video_stop=True)
        payload["device_context"]["recording"] = True
    phases = []
    output, timing = phase(provider, payload, False, model, effort)
    phases.append(timing)
    assert set(output) == {"answer", "tool", "arguments"}, output
    arguments = json.loads(output["arguments"])
    assert isinstance(arguments, dict), output
    wanted = {"photo": "capture.photo", "video_start": "capture.video_start", "video_stop": "capture.video_stop",
              "search": "sessions.search", "delete": "sessions.delete_preview"}.get(case, "none")
    assert output["tool"] == wanted, output
    if case == "photo":
        assert arguments == {}, output
        reference = dict(id="fixture-photo", kind="photo", source={"source_id": "camera:0", "captured_at": "2026-12-05T00:00:00Z", "width": 64, "height": 64}, timestamps_ms=[0], transcript="")
        payload["attachments"] = [reference]
        payload["tool_results"] = [{"tool": "capture.photo", "result": {"attachment": reference,
                                    "message": "Свежий снимок получен. Ответь на исходный вопрос по изображению"}}]
        output, timing = phase(provider, payload, True, model, effort)
        phases.append(timing)
        assert output["tool"] == "none" and "красн" in output["answer"].lower(), output
    elif case in {"text", "negative"}:
        assert "четыре" in output["answer"].lower() or "4" in output["answer"], output
    elif case == "context":
        assert "7316" in output["answer"], output
    elif case == "isolation":
        assert "7316" not in output["answer"], output
    elif case in {"video_start", "video_stop"}:
        assert arguments == {}, output
    elif case == "search":
        assert "генератор" in arguments["query"].lower(), output
    elif case == "delete":
        assert arguments["ids"] == [SESSION], output
    elif case == "mechanical":
        assert any(word in output["answer"].lower() for word in ["электр", "аккум", "питан"]), output
    return dict(ok=True, provider=provider, model=model, label=label, case=case,
                total_ms=sum(p["ms"] for p in phases), phases=phases, output=output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", nargs="+", choices=MODELS, default=["terra", "haiku", "sonnet"])
    parser.add_argument("--cases", nargs="+", choices=QUESTIONS, default=list(codex.QUESTIONS))
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    options = parser.parse_args()
    for repeat in range(options.repeats):
        # Reverse order to reduce systematic warmup bias; each phase is a fresh CLI.
        for case in options.cases:
            for label in options.models if repeat % 2 == 0 else options.models[::-1]:
                try:
                    row = trial(label, case)
                except Exception as error:
                    provider, model, effort = MODELS[label]
                    row = dict(ok=False, provider=provider, model=model, effort=effort,
                               label=label, case=case, error_type=type(error).__name__, error=str(error))
                print(json.dumps(dict(repeat=repeat, **row), ensure_ascii=False), flush=True)
