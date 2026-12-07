#!/usr/bin/env python3
"""Opt-in synthetic Gemini benchmark using the cached Antigravity login via ACP.

Requires Python 3.11+ and agy 1.5.25 with ACP image support. No Gemini API key is used. A persistent
process creates a fresh session for every model phase, explicitly selects Low,
disables default customizations and credit overages, and denies native actions.
Only synthetic fixtures are sent; no phone/backend credentials or real app tools.
Times exclude reported process/session preparation and all phone costs. The
optional blind-color fixtures require Pillow. Stop on failure; never retry a turn.
"""

import argparse
import asyncio
import base64
import importlib.util
import io
import json
import os
import signal
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "bench", ROOT / "scripts/benchmark-garageaid-providers.py"
)
b = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b)
SETTINGS = {
    "permissions": {
        "deny": [
            x + "(*)"
            for x in [
                "command",
                "read_file",
                "write_file",
                "read_url",
                "execute_url",
                "mcp",
                "unsandboxed",
            ]
        ]
    },
    "useG1Credits": False,
    "historySize": 0,
    "toolPermission": "strict",
}
SECRETS = {
    "OPENAI_API_KEY",
    "GEMINI_API_KEY",
    "ANTHROPIC_API_KEY",
    "DEEPSEEK_API_KEY",
    "GARAGEAID_BEARER_TOKEN",
    "GARAGEAID_TOKEN",
}


class ACP:
    async def start(self, d):
        self.d = d
        self.n = 0
        self.output = []
        self.tools = 0
        self.first = None
        self.started = 0
        self.p = await asyncio.create_subprocess_exec(
            "agy",
            "--settings",
            json.dumps(SETTINGS),
            "acp",
            "--include-default-customizations=false",
            cwd=d,
            env={k: v for k, v in os.environ.items() if k not in SECRETS},
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
            start_new_session=True,
            limit=2 * 1024 * 1024,
        )
        start = time.monotonic()
        v = await self.rpc(
            "initialize",
            {
                "protocolVersion": 1,
                "clientCapabilities": {},
                "clientInfo": {"name": "garageaid-fixture", "version": "1"},
            },
        )
        assert v["agentCapabilities"]["promptCapabilities"]["image"] is True
        self.init_ms = round((time.monotonic() - start) * 1000)

    async def send(self, event):
        self.p.stdin.write((json.dumps(event, ensure_ascii=False) + "\n").encode())
        await self.p.stdin.drain()

    async def rpc(self, method, params):
        self.n += 1
        id = self.n
        await self.send(dict(jsonrpc="2.0", id=id, method=method, params=params))
        total_bytes = 0
        async with asyncio.timeout(65):
            while True:
                line = await self.p.stdout.readline()
                if not line:
                    raise RuntimeError("ACP exited")
                total_bytes += len(line)
                if total_bytes > 4 * 1024 * 1024:
                    raise RuntimeError("Oversized ACP response")
                e = json.loads(line)
                if e.get("id") == id and "method" not in e:
                    if "error" in e:
                        raise RuntimeError(
                            "ACP RPC error " + str(e["error"].get("code"))
                        )
                    return e["result"]
                if "id" in e and "method" in e:
                    self.tools += 1
                    if e["method"] == "session/request_permission":
                        await self.send(
                            dict(
                                jsonrpc="2.0",
                                id=e["id"],
                                result={"outcome": {"outcome": "cancelled"}},
                            )
                        )
                    else:
                        await self.send(
                            dict(
                                jsonrpc="2.0",
                                id=e["id"],
                                error={
                                    "code": -32601,
                                    "message": "Disabled in fixture",
                                },
                            )
                        )
                u = e.get("params", {}).get("update", {})
                if (
                    u.get("sessionUpdate") == "agent_message_chunk"
                    and u.get("content", {}).get("type") == "text"
                ):
                    self.output.append(u["content"]["text"])
                    if sum(len(x) for x in self.output) > 16000:
                        raise RuntimeError("Oversized model answer")
                    if self.first is None:
                        self.first = round((time.monotonic() - self.started) * 1000)
                if u.get("sessionUpdate") in [
                    "tool_call",
                    "tool_call_update",
                    "subagent_update",
                ]:
                    self.tools += 1

    async def phase(self, payload, image=None):
        prep = time.monotonic()
        s = await self.rpc("session/new", {"cwd": self.d, "mcpServers": []})
        sid = s["sessionId"]
        tier = s.get("_meta", {}).get("antigravity", {}).get("tier", {}).get("id")
        await self.rpc(
            "session/set_model", {"sessionId": sid, "modelId": "gemini-4-hydrogen-low"}
        )
        prep_ms = round((time.monotonic() - prep) * 1000)
        self.output = []
        self.tools = 0
        self.first = None
        prompt = (
            b.RULES
            + "\nReturn exactly one JSON object, no Markdown. Do not use native tools or access files/URLs.\nSchema: "
            + b.SCHEMA
            + "\nGarageAid input: "
            + json.dumps(payload, ensure_ascii=False)
        )
        content = [{"type": "text", "text": prompt}]
        if image is not None:
            content.append(
                {
                    "type": "image",
                    "mimeType": "image/jpeg",
                    "data": base64.b64encode(image).decode(),
                }
            )
        self.started = time.monotonic()
        result = await self.rpc("session/prompt", {"sessionId": sid, "prompt": content})
        ms = round((time.monotonic() - self.started) * 1000)
        text = "".join(self.output)
        tools = self.tools
        await self.rpc("session/close", {"sessionId": sid})
        output = json.loads(text)
        assert set(output) == {"answer", "tool", "arguments"} and isinstance(
            json.loads(output["arguments"]), dict
        )
        assert tools == 0, "Unexpected native action"
        assert result["stopReason"] == "end_turn", result.get("stopReason")
        return output, dict(
            ms=ms,
            session_prepare_ms=prep_ms,
            first_text_delta_ms=self.first,
            native_actions=tools,
            account_tier=tier,
            stop_reason=result["stopReason"],
        )

    async def close(self):
        if self.p.returncode is None:
            os.killpg(self.p.pid, signal.SIGTERM)
        try:
            await asyncio.wait_for(self.p.wait(), timeout=5)
        except asyncio.TimeoutError:
            os.killpg(self.p.pid, signal.SIGKILL)
            await self.p.wait()


async def main():
    with tempfile.TemporaryDirectory(prefix="garageaid-agy-acp-bench-") as d:
        a = ACP()
        try:
            await a.start(d)
            for repeat in range(options.repeats):
                for case in options.cases:
                    payload = dict(
                        history=[],
                        question=b.QUESTIONS[case],
                        attachments=[],
                        previous_tool_results=[],
                        tool_results=[],
                        device_context={
                            "capabilities": {
                                "capture_photo": True,
                                "video_start": True,
                                "video_stop": False,
                            }
                        },
                        configuration_dialog=False,
                        settings={"settings": {}},
                    )
                    phases = []
                    try:
                        output, timing = await a.phase(payload)
                        phases.append(timing)
                        if case == "photo":
                            assert (
                                output["tool"] == "capture.photo"
                                and json.loads(output["arguments"]) == {}
                            )
                            ref = dict(
                                id="fixture-photo",
                                kind="photo",
                                source=dict(
                                    source_id="camera:0",
                                    captured_at="2026-12-05T00:00:00Z",
                                    width=64,
                                    height=64,
                                ),
                                timestamps_ms=[0],
                                transcript="",
                            )
                            payload["attachments"] = [ref]
                            payload["tool_results"] = [
                                dict(
                                    tool="capture.photo",
                                    result={
                                        "attachment": ref,
                                        "message": "Свежий снимок получен. Ответь на исходный вопрос по изображению",
                                    },
                                )
                            ]
                            output, timing = await a.phase(payload, b.IMAGE)
                            phases.append(timing)
                            assert (
                                output["tool"] == "none"
                                and "красн" in output["answer"].lower()
                            ), output
                        else:
                            assert output["tool"] == "none" and (
                                "четыре" in output["answer"].lower()
                                or "4" in output["answer"]
                            ), output
                        row = dict(
                            repeat=repeat,
                            case=case,
                            ok=True,
                            provider="antigravity-acp",
                            model="gemini-4-hydrogen-low",
                            total_ms=sum(p["ms"] for p in phases),
                            process_initialize_ms=a.init_ms,
                            phases=phases,
                            output=output,
                        )
                    except Exception as e:
                        row = dict(
                            repeat=repeat,
                            case=case,
                            ok=False,
                            error_type=type(e).__name__,
                            error=str(e)[:250],
                            phases=phases,
                        )
                        print(json.dumps(row, ensure_ascii=False), flush=True)
                        raise
                    print(json.dumps(row, ensure_ascii=False), flush=True)
            if options.blind_colors:
                from PIL import Image

                for color, rgb, wanted in [
                    ("blue", (20, 20, 230), "син"),
                    ("green", (20, 200, 20), "зел"),
                    ("yellow", (230, 230, 20), "жел"),
                ]:
                    buffer = io.BytesIO()
                    Image.new("RGB", (64, 64), rgb).save(buffer, format="JPEG")
                    payload = dict(
                        history=[],
                        question="Какого цвета предмет на приложенном фото? Ответь двумя словами.",
                        attachments=[
                            {
                                "id": "fixture-photo",
                                "kind": "photo",
                                "source": {
                                    "source_id": "camera:0",
                                    "width": 64,
                                    "height": 64,
                                },
                                "timestamps_ms": [0],
                                "transcript": "",
                            }
                        ],
                        previous_tool_results=[],
                        tool_results=[],
                        device_context={
                            "capabilities": {
                                "capture_photo": False,
                                "video_start": False,
                                "video_stop": False,
                            }
                        },
                        configuration_dialog=False,
                        settings={"settings": {}},
                    )
                    answer, timing = await a.phase(payload, buffer.getvalue())
                    ok = answer["tool"] == "none" and wanted in answer[
                        "answer"
                    ].lower().replace("ё", "е")
                    print(
                        json.dumps(
                            dict(
                                case="blind_color",
                                fixture=color,
                                ok=ok,
                                output=answer,
                                **timing,
                            ),
                            ensure_ascii=False,
                        ),
                        flush=True,
                    )
                    if not ok:
                        raise RuntimeError("Blind-color verdict failed")
        finally:
            if hasattr(a, "p"):
                await a.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument(
        "--cases",
        nargs="+",
        choices=["text", "photo", "negative"],
        default=["text", "photo", "negative"],
    )
    parser.add_argument("--blind-colors", action="store_true")
    options = parser.parse_args()
    asyncio.run(main())
