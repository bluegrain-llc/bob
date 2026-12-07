#!/usr/bin/env python3
"""Opt-in strict-envelope versus native-tool DeepSeek Flash fixture comparison.

Uses the configured API account and synthetic text/images only. No app actions
execute. Both variants use stateless non-streaming HTTPS with pooled connections,
disabled thinking and the full app-tool catalog. Native results are converted to
the same validated GarageAid envelope. Preparation, camera, microphone and TTS are not
measured. This prototype does not change the production provider or protocol.
"""
import argparse
import base64
import http.client
import importlib.util
import io
import json
from pathlib import Path
import re
import socket
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("deepseek_probe", ROOT / "scripts/benchmark-garageaid-deepseek.py")
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)
b = d.bench

STRING = {"type": "string"}
IDS = {"type": "array", "items": STRING}
TOOLS = {
    "capture.photo": ({}, "Take a fresh photo for the current visual question; return an image."),
    "capture.video_start": ({}, "Start local video with microphone audio. Return status, not images."),
    "capture.video_stop": ({}, "Stop recording, clean the control speech and save locally. Return status."),
    "sessions.search": ({"query": STRING}, "Search this user's dialogs by query."),
    "sessions.create": ({"title": STRING}, "Create and select a new isolated dialog."),
    "sessions.switch": ({"id": STRING}, "Switch to a dialog identified by search results."),
    "sessions.close": ({}, "Close the current dialog, preserving history."),
    "sessions.delete_preview": ({"ids": IDS}, "Preview exact dialog deletions and ask for human confirmation."),
    "sessions.delete_confirm": ({"confirmation_id": STRING}, "Execute a valid preview only after explicit human confirmation."),
    "configuration.start": ({}, "Enter a separate settings dialog."),
    "configuration.read": ({}, "Read permitted settings in a configuration dialog."),
    "configuration.propose": ({"settings_json": STRING}, "Preview permitted settings encoded as a JSON object, without applying."),
    "configuration.apply": ({"proposal_id": STRING}, "Apply a preview only after the user's explicit apply command."),
    "configuration.finish": ({}, "Leave settings and return to the previous dialog."),
    "media.search": ({"query": STRING}, "Search this user's local media metadata; empty query lists recent items."),
    "media.rename": ({"id": STRING, "label": STRING}, "Rename an identified local media item."),
    "media.stage": ({"ids": IDS}, "Stage explicitly selected saved media for the next message."),
    "media.unstage": ({"ids": IDS}, "Remove selected media from staged attachments."),
    "media.delete_preview": ({"ids": IDS}, "Preview identified local media for human deletion confirmation."),
    "messages.send": ({"ids": IDS, "question": STRING}, "Send identified saved attachments only on the user's explicit send request."),
    "sleep": ({}, "Enter wake-only listening and cancel unfinished conversational work."),
}
assert set(TOOLS) == set(json.loads(b.SCHEMA)["properties"]["tool"]["enum"]) - {"none"}
NAMES = {name.replace(".", "_"): name for name in TOOLS}
NATIVE_RULES = b.RULES.replace(
    "Используй только JSON по схеме: answer, tool (none для ответа), arguments (JSON-строка объекта).",
    "Вызывай предоставленные функции для действий; обычный ответ пиши простым текстом, без JSON.",
).replace(
    'Для capture.photo, capture.video_start и capture.video_stop arguments всегда строка "{}": не добавляй параметры.',
    "Функции capture_photo, capture_video_start и capture_video_stop не принимают параметров.",
)
for name in sorted(TOOLS, key=len, reverse=True):
    NATIVE_RULES = NATIVE_RULES.replace(name, name.replace(".", "_"))
NATIVE_RULES += "\nВызови не более одной функции за шаг. Для configuration_propose передай settings_json как JSON-строку объекта settings."


def validate(output):
    if not isinstance(output, dict) or set(output) != {"answer", "tool", "arguments"}:
        raise ValueError("Invalid envelope fields")
    if any(not isinstance(v, str) for v in output.values()):
        raise ValueError("Invalid envelope types")
    if output["tool"] not in set(TOOLS) | {"none"}:
        raise ValueError("Unknown app tool")
    if len(json.dumps(output).encode()) > 65536 or any(len(v.encode()) > 32000 for v in output.values()):
        raise ValueError("Oversized envelope")
    if not isinstance(json.loads(output["arguments"]), dict):
        raise ValueError("Arguments are not an object")
    return output


class Client:
    def __init__(self, variant, reject_mixed_native=False):
        self.variant = variant
        self.reject_mixed_native = reject_mixed_native
        self.key = d.api_key()
        self.connection = None

    def close(self):
        if self.connection:
            self.connection.close()
            self.connection = None

    def phase(self, provider, payload, image, model, effort):
        assert provider == "deepseek" and model == "deepseek-flash" and effort == "none"
        native = self.variant in ("native", "native-answer")
        answer_tool = self.variant == "native-answer"
        split = self.variant == "split"
        content = [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}]
        if image:
            content.append({"type": "image_url", "image_url": {
                "url": "data:image/jpeg;base64," + base64.b64encode(b.IMAGE).decode(),
            }})
        tools = [{"type": "function", "function": {
            "name": "garageaid_response", "description": "Return GarageAid's answer or requested app action.",
            "strict": True, "parameters": json.loads(b.SCHEMA),
        }}]
        if native:
            tools = [{"type": "function", "function": {
                "name": name.replace(".", "_"), "description": description, "strict": True,
                "parameters": {"type": "object", "properties": properties,
                               "required": list(properties), "additionalProperties": False},
            }} for name, (properties, description) in TOOLS.items()]
        if split:
            tools = [{"type": "function", "function": {
                "name": "garageaid_action", "description": "Request one app action.", "strict": True,
                "parameters": {"type": "object", "properties": {
                    "tool": {"type": "string", "enum": list(TOOLS)}, "arguments": STRING,
                }, "required": ["tool", "arguments"], "additionalProperties": False},
            }}]
        if answer_tool or split:
            tools.insert(0, {"type": "function", "function": {
                "name": "garageaid_answer", "description": "Answer the user when no app action is needed.",
                "strict": True, "parameters": {"type": "object", "properties": {"answer": STRING},
                                              "required": ["answer"], "additionalProperties": False},
            }})
        rules = NATIVE_RULES if native else b.RULES + "\nJSON Schema:\n" + b.SCHEMA
        if answer_tool:
            rules = rules.replace("обычный ответ пиши простым текстом, без JSON", "для обычного ответа вызови garageaid_answer(answer)")
        if split:
            rules = b.RULES.replace(
                "Используй только JSON по схеме: answer, tool (none для ответа), arguments (JSON-строка объекта).",
                "Для ответа вызови garageaid_answer(answer). Для одного действия вызови garageaid_action(tool,arguments); arguments — JSON-строка объекта.",
            )
        body = json.dumps({
            "model": model, "thinking": {"type": "disabled"}, "reasoning_effort": "none",
            "messages": [
                {"role": "system", "content": rules},
                {"role": "user", "content": content},
            ],
            "tools": tools,
            "tool_choice": "required" if answer_tool or split else "auto" if native else {"type": "function", "function": {"name": "garageaid_response"}},
            "parallel_tool_calls": False, "max_tokens": 2048, "stream": False,
        }, ensure_ascii=False).encode()
        if self.connection is None:
            self.connection = http.client.HTTPSConnection("api.deepseek.com", timeout=90)
        connection = self.connection
        reused = connection.sock is not None
        started = time.monotonic()

        def stop():
            if connection.sock is not None:
                try:
                    connection.sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            connection.close()

        deadline = threading.Timer(90, stop)
        deadline.start()
        try:
            if not reused:
                connection.connect()
            setup = round((time.monotonic() - started) * 1000)
            connection.request("POST", "/beta/chat/completions", body=body, headers={
                "Content-Type": "application/json", "Authorization": "Bearer " + self.key,
            })
            response = connection.getresponse()
            if response.status != 200:
                raise RuntimeError(f"DeepSeek HTTP {response.status}; no retry")
            raw = response.read(2 * 1024 * 1024 + 1)
            if len(raw) > 2 * 1024 * 1024:
                raise ValueError("Oversized provider response")
            result = json.loads(raw)
            choices = result.get("choices")
            if not isinstance(choices, list) or len(choices) != 1 or choices[0].get("index") != 0:
                raise ValueError("Invalid choices")
            choice = choices[0]
            message = choice["message"]
            if message.get("role") != "assistant" or message.get("refusal") not in (None, ""):
                raise ValueError("Missing assistant output or refusal")
            calls = message.get("tool_calls") or []
            if native and not answer_tool and choice.get("finish_reason") == "stop" and not calls:
                output = {"answer": message["content"], "tool": "none", "arguments": "{}"}
            else:
                if (choice.get("finish_reason") != "tool_calls" or len(calls) != 1
                        or ((not native or self.reject_mixed_native) and message.get("content") not in (None, ""))
                        or (native and message.get("content") is not None and not isinstance(message["content"], str))):
                    raise ValueError("Incomplete or ambiguous tool result")
                call = calls[0]
                if call.get("type") != "function" or not call.get("id"):
                    raise ValueError("Invalid function call")
                function = call["function"]
                args = json.loads(function["arguments"])
                if (answer_tool or split) and function["name"] == "garageaid_answer":
                    if not isinstance(args, dict) or set(args) != {"answer"}:
                        raise ValueError("Invalid answer parameters")
                    output = {"answer": args["answer"], "tool": "none", "arguments": "{}"}
                elif split:
                    if function["name"] != "garageaid_action" or not isinstance(args, dict) or set(args) != {"tool", "arguments"}:
                        raise ValueError("Invalid action parameters")
                    output = {"answer": "", **args}
                elif native:
                    name = NAMES[function["name"]]
                    properties = TOOLS[name][0]
                    if not isinstance(args, dict) or set(args) != set(properties):
                        raise ValueError("Invalid native parameters")
                    for key, schema in properties.items():
                        if schema["type"] == "string" and not isinstance(args[key], str):
                            raise ValueError("Invalid string parameter")
                        if schema["type"] == "array" and (not isinstance(args[key], list) or
                                any(not isinstance(v, str) for v in args[key])):
                            raise ValueError("Invalid array parameter")
                    if name == "configuration.propose":
                        args = {"settings": json.loads(args["settings_json"])}
                        if not isinstance(args["settings"], dict):
                            raise ValueError("Settings are not an object")
                    output = {"answer": message.get("content") or "", "tool": name, "arguments": json.dumps(args, ensure_ascii=False)}
                else:
                    if function["name"] != "garageaid_response":
                        raise ValueError("Unexpected envelope function")
                    output = args
            return validate(output), {
                "ms": round((time.monotonic() - started) * 1000),
                "connection_setup_ms": setup, "connection_reused": reused,
                "usage": result.get("usage"), "variant": self.variant,
            }
        except BaseException:
            self.close()
            raise
        finally:
            deadline.cancel()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--variants", nargs="+", choices=("envelope", "native", "native-answer", "split"),
                        default=["envelope", "native", "native-answer"])
    parser.add_argument("--vision-checks", action="store_true",
                        help="Also compare five blinded color JPEGs per variant and repeat; requires Pillow")
    parser.add_argument("--vision-only", action="store_true", help="Run only the additional color-image checks")
    parser.add_argument("--vision-pattern", choices=("solid", "object"), default="object")
    parser.add_argument("--reject-mixed-native", action="store_true",
                        help="Reproduce the initial prototype's rejection of native text alongside a tool call")
    options = parser.parse_args()
    clients = [Client(variant, options.reject_mixed_native) for variant in options.variants]
    original = b.phase
    b.MODELS["flash"] = ("deepseek", "deepseek-flash", "none")
    ok = True
    try:
        for repeat in range(options.repeats):
            cases = [] if options.vision_only else ["text", "photo", "negative"]
            if repeat == 0 and not options.vision_only:
                cases += ["video_start", "video_stop", "context", "isolation", "search", "delete", "mechanical"]
            for case in cases:
                for client in clients if repeat % 2 == 0 else clients[::-1]:
                    b.phase = client.phase
                    try:
                        row = b.trial("flash", case)
                        if case == "isolation":
                            assert not re.search(r"\d{3,}", row["output"]["answer"])
                    except Exception as error:
                        row = {"ok": False, "case": case, "error_type": type(error).__name__,
                               "error": str(error).replace(client.key, "[redacted]")}
                    ok = ok and row["ok"]
                    print(json.dumps(dict(repeat=repeat, variant=client.variant, **row), ensure_ascii=False), flush=True)
                    if str(row.get("error", "")).startswith("DeepSeek HTTP"):
                        return 1
        if options.vision_checks or options.vision_only:
            from PIL import Image, ImageDraw
            original_image = b.IMAGE
            for repeat in range(options.repeats):
                for color, rgb, expected in [
                    ("red", (220, 25, 25), "красн"), ("green", (25, 190, 25), "зелен"),
                    ("blue", (25, 25, 220), "син"), ("black", (0, 0, 0), "черн|темн"),
                    ("white", (255, 255, 255), "бел"),
                ]:
                    encoded = io.BytesIO()
                    picture = Image.new("RGB", (128, 128), (96, 96, 96)) if options.vision_pattern == "object" else Image.new("RGB", (64, 64), rgb)
                    if options.vision_pattern == "object":
                        ImageDraw.Draw(picture).rectangle((24, 24, 103, 103), fill=rgb)
                    picture.save(encoded, format="JPEG", quality=90)
                    b.IMAGE = encoded.getvalue()
                    for client in clients if repeat % 2 == 0 else clients[::-1]:
                        observed = []
                        output = None
                        try:
                            question = "Посмотри на что я показываю. Назови цвет квадрата в центре изображения." if options.vision_pattern == "object" else b.QUESTIONS["photo"]
                            payload = dict(history=[], question=question, attachments=[], tool_results=[],
                                           device_context={"capabilities": dict(capture_photo=True,video_start=True,video_stop=False),
                                                           "selected_dialog":{"id":b.SESSION,"title":"Тестовый диалог"}},
                                           configuration_dialog=False,settings={"settings":{}})
                            output, timing = client.phase("deepseek",payload,False,"deepseek-flash","none")
                            observed.append(timing)
                            assert output["tool"] == "capture.photo" and json.loads(output["arguments"]) == {}
                            reference = dict(id="fixture-photo",kind="photo",source={"source_id":"camera:0",
                                             "captured_at":"2026-12-05T00:00:00Z","width":picture.width,"height":picture.height},timestamps_ms=[0],transcript="")
                            payload["attachments"] = [reference]
                            payload["tool_results"] = [{"tool":"capture.photo","result":{"attachment":reference,
                                                       "message":"Свежий снимок получен. Ответь на исходный вопрос по изображению"}}]
                            output, timing = client.phase("deepseek",payload,True,"deepseek-flash","none")
                            observed.append(timing)
                            assert output["tool"] == "none" and re.search(expected,output["answer"].lower().replace("ё","е"))
                            row = {"ok":True,"output":output}
                        except Exception as error:
                            row = {"ok":False,"output":output,"error_type":type(error).__name__,
                                   "error":str(error).replace(client.key,"[redacted]")}
                        row.update(variant=client.variant,repeat=repeat,case="vision_"+color,pattern=options.vision_pattern,
                                   total_ms=sum(p["ms"] for p in observed),phases=observed)
                        ok = ok and row["ok"]
                        print(json.dumps(row,ensure_ascii=False),flush=True)
                        if str(row.get("error", "")).startswith("DeepSeek HTTP"):
                            return 1
            b.IMAGE = original_image
    finally:
        b.phase = original
        for client in clients:
            client.close()
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
