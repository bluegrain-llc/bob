#!/usr/bin/env python3
"""Opt-in DeepSeek API benchmark with GarageAid's rules and synthetic fixtures.

Reads DEEPSEEK_API_KEY from the environment or private backend/.env. No app
credentials, conversations, real media or executable tools are sent. Requests
use the account's API allowance, disable thinking and never retry. JSON mode is
client-validated against GarageAid's action envelope; it is not schema-constrained
generation. Timings include HTTPS/stream reading and exclude phone/camera/TTS.
"""
import argparse
import base64
import http.client
import importlib.util
import json
import os
from pathlib import Path
import re
import shlex
import socket
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("garageaid_providers", ROOT / "scripts/benchmark-garageaid-providers.py")
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)
MODELS = {"flash": "deepseek-flash", "pro": "deepseek-v4-pro"}


def api_key():
    key = os.environ.get("DEEPSEEK_API_KEY")
    if key:
        return key
    for line in (ROOT / "backend/.env").read_text().splitlines():
        name, separator, value = line.removeprefix("export ").partition("=")
        if separator and name.strip() == "DEEPSEEK_API_KEY":
            values = shlex.split(value, comments=True)
            if len(values) == 1 and values[0]:
                return values[0]
    raise RuntimeError("DEEPSEEK_API_KEY is not configured")


class Client:
    def __init__(self, reuse=False, output_mode="json"):
        self.key = api_key()
        self.reuse = reuse
        self.connection = None
        self.requests = 0
        self.output_mode = output_mode

    def close(self):
        if self.connection is not None:
            self.connection.close()
            self.connection = None

    def phase(self, provider, payload, image, model, effort):
        assert provider == "deepseek" and effort == "none"
        if image and model != "deepseek-flash":
            raise RuntimeError("This model does not support image input")
        content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
        if image:
            content.append({"type": "image_url", "image_url": {
                "url": "data:image/jpeg;base64," + base64.b64encode(bench.IMAGE).decode()}})
        request = {
            "model": model,
            "messages": [{"role": "system", "content": bench.RULES + "\nJSON Schema:\n" + bench.SCHEMA},
                         {"role": "user", "content": content}],
            "thinking": {"type": "disabled"},
            "reasoning_effort": "none",
            "response_format": {"type": "json_object"},
            "max_tokens": 512,
            "stream": True,
            "stream_options": {"include_usage": True},
        }
        if self.output_mode == "strict-tool":
            request.pop("response_format")
            request["tools"] = [{"type": "function", "function": {
                "name": "garageaid_response", "description": "Return GarageAid's answer or requested app action.",
                "strict": True, "parameters": json.loads(bench.SCHEMA)}}]
            request["tool_choice"] = {"type": "function", "function": {"name": "garageaid_response"}}
        body = json.dumps(request, ensure_ascii=False).encode()
        if self.connection is None:
            self.connection = http.client.HTTPSConnection("api.deepseek.com", timeout=90)
        connection = self.connection
        reused = self.reuse and connection.sock is not None
        timed_out = threading.Event()

        def stop():
            timed_out.set()
            if connection.sock is not None:
                try:
                    connection.sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            connection.close()

        deadline = threading.Timer(90, stop)
        started = time.monotonic()
        deadline.start()
        try:
            if not reused:
                connection.connect()
            setup_ms = round((time.monotonic() - started) * 1000)
            path = "/beta/chat/completions" if self.output_mode == "strict-tool" else "/chat/completions"
            connection.request("POST", path, body=body, headers={
                "Content-Type": "application/json", "Authorization": "Bearer " + self.key})
            response = connection.getresponse()
            headers_ms = round((time.monotonic() - started) * 1000)
            if response.status != 200:
                # Upstream bodies and auth headers may contain secrets; never print them.
                raise RuntimeError(f"DeepSeek HTTP {response.status}; no retry")
            text, usage, finish = "", None, None
            first = None
            complete_ms = None
            done_ms = None
            received = 0
            done = False
            tool_name = ""
            while True:
                line = response.readline(65537)
                if not line:
                    break
                received += len(line)
                if len(line) > 65536 or received > 2 * 1024 * 1024:
                    raise RuntimeError("DeepSeek stream exceeded the fixture limit")
                if not line.startswith(b"data:"):
                    continue
                data = line[5:].strip()
                if data == b"[DONE]":
                    done = True
                    done_ms = round((time.monotonic() - started) * 1000)
                    break
                event = json.loads(data)
                if event.get("usage"):
                    usage = event["usage"]
                for choice in event.get("choices", []):
                    frame = choice.get("delta", {})
                    delta = frame.get("content")
                    if self.output_mode == "strict-tool":
                        if delta:
                            raise RuntimeError("Unexpected text outside the structured tool output")
                        delta = ""
                        for tool in frame.get("tool_calls", []):
                            if tool.get("index") != 0:
                                raise RuntimeError("Unexpected extra tool output")
                            function = tool.get("function", {})
                            tool_name += function.get("name", "")
                            delta += function.get("arguments", "")
                    if delta:
                        if first is None:
                            first = round((time.monotonic() - started) * 1000)
                        text += delta
                    if choice.get("finish_reason"):
                        finish = choice["finish_reason"]
                        complete_ms = round((time.monotonic() - started) * 1000)
            # Consume the response terminator so an opted-in keep-alive connection
            # can serve the next independent request without retaining model state.
            response.read(65536)
            if timed_out.is_set():
                raise TimeoutError("DeepSeek phase exceeded 90 seconds")
            wanted_finish = "tool_calls" if self.output_mode == "strict-tool" else "stop"
            if not done or finish != wanted_finish:
                raise RuntimeError("DeepSeek returned an unfinished result")
            if self.output_mode == "strict-tool" and tool_name != "garageaid_response":
                raise RuntimeError("DeepSeek returned an unexpected tool name")
            output = json.loads(text)
            if (not isinstance(output, dict) or set(output) != {"answer", "tool", "arguments"}
                    or not all(isinstance(output[k], str) for k in output)
                    or output["tool"] not in json.loads(bench.SCHEMA)["properties"]["tool"]["enum"]
                    or not isinstance(json.loads(output["arguments"]), dict)):
                raise RuntimeError("DeepSeek returned an invalid GarageAid action envelope")
            self.requests += 1
            return output, dict(ms=round((time.monotonic() - started) * 1000),
                                first_structured_delta_ms=first, response_headers_ms=headers_ms,
                                complete_message_ms=complete_ms, stream_done_ms=done_ms,
                                connection_setup_ms=setup_ms,
                                usage=usage, effort="none", model=model,
                                transport="https_chat_completions", connection_reused=reused,
                                schema_enforcement=("strict_function_plus_client_validation"
                                                    if self.output_mode == "strict-tool"
                                                    else "json_mode_plus_client_validation"))
        except BaseException:
            self.close()
            raise
        finally:
            deadline.cancel()
            if not self.reuse:
                self.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", nargs="+", choices=MODELS, default=["flash"])
    parser.add_argument("--cases", nargs="+", choices=bench.QUESTIONS, default=["text", "photo", "negative"])
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--reuse-connection", action="store_true")
    parser.add_argument("--output-mode", choices=["json", "strict-tool"], default="json")
    options = parser.parse_args()
    client = Client(options.reuse_connection, options.output_mode)
    bench.phase = client.phase
    for label, model in MODELS.items():
        bench.MODELS[label] = ("deepseek", model, "none")
    all_ok = True
    try:
        for repeat in range(options.repeats):
            for case in options.cases:
                for label in options.models if repeat % 2 == 0 else options.models[::-1]:
                    if label == "pro" and case == "photo":
                        print(json.dumps(dict(repeat=repeat, label=label, case=case, skipped=True,
                                              reason="DeepSeek Pro declares text-only input")), flush=True)
                        continue
                    try:
                        row = bench.trial(label, case)
                        if case == "isolation":
                            assert not re.search(r"\d{3,}", row["output"]["answer"])
                    except Exception as error:
                        # Only fixture/assertion output or sanitized transport errors.
                        row = dict(ok=False, provider="deepseek", model=MODELS[label], label=label,
                                   case=case, error_type=type(error).__name__,
                                   error=str(error).replace(client.key, "[redacted]"))
                    print(json.dumps(dict(repeat=repeat, **row), ensure_ascii=False), flush=True)
                    all_ok = all_ok and row["ok"]
                    if not row["ok"] and row.get("error", "").startswith("DeepSeek HTTP"):
                        raise SystemExit(1)
    finally:
        client.close()
    raise SystemExit(0 if all_ok else 1)
