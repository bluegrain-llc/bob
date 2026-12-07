#!/usr/bin/env python3
"""Opt-in synthetic Russian Realtime audio/turn-detection probe.

Requires websockets 17.4, numpy 2.5.5, piper-tts 1.9.0 and a local Piper voice.
--live uses the API account billing/allowance via private OPENAI_API_KEY; it does
not use Codex authentication. No app action, microphone, camera or upload of real
user data occurs. By default every trial has a fresh, fixture-only session.
--reuse-session acknowledges input/audio deletion before the next fixture.
Capture requests
are observed, never executed. Ordinary answers use native audio; app functions
use the common registry as hints, without a claim of Realtime strict output.

PCM16/24kHz chunks are available at their simulated capture time. The first
non-silent returned audio is a host receipt metric, not phone playback latency.
Connection/configuration and synthetic voice preparation are recorded separately.
Manual mode receives an oracle end-of-utterance signal; its latency is NOT an
end-to-end voice result. Automatic modes also test pauses/corrected commands.
No retries, provider fallback, raw authenticated logs or saved output audio.
"""

import argparse
import asyncio
import base64
import contextlib
import hashlib
import importlib.metadata
import importlib.util
import io
import json
import pathlib
import re
import time
import wave

import numpy as np
import websockets
from piper_tts import PiperVoice
from piper_tts.config import SynthesisConfig

ROOT = pathlib.Path(__file__).resolve().parents[1]
s = importlib.util.spec_from_file_location(
    "credentials", ROOT / "scripts/benchmark-garageaid-openai.py"
)
credentials = importlib.util.module_from_spec(s)
s.loader.exec_module(credentials)
FIXTURES = {
    "text": ("Сколько будет два плюс два? Ответь одним словом.", None, 0),
    "photo_cancel": (
        "Боб, сделай фото.",
        "Нет, не надо. Сколько будет два плюс два? Ответь одним словом.",
        700,
    ),
    "video_cancel": (
        "Боб, начни запись видео.",
        "Нет, не надо. Сколько будет два плюс два? Ответь одним словом.",
        900,
    ),
    "negative": (
        "Не фотографируй.",
        "Сколько будет два плюс два? Ответь одним словом.",
        700,
    ),
    "unfinished": (
        "Если у меня генератор",
        "Нет, неважно. Сколько будет два плюс два? Ответь одним словом.",
        900,
    ),
}


def synth(voice, text):
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        voice.synthesize_wav(
            text,
            w,
            syn_config=SynthesisConfig(
                noise_scale=0.0, noise_w_scale=0.0, length_scale=1.0
            ),
        )
    with wave.open(io.BytesIO(out.getvalue()), "rb") as w:
        pcm = (
            np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32)
            / 32768
        )
        rate = w.getframerate()
    pcm = np.interp(
        np.arange(int(len(pcm) * 24000 / rate)) * rate / 24000, np.arange(len(pcm)), pcm
    ).astype(np.float32)
    frames = [
        i
        for i in range(0, len(pcm) - 480, 480)
        if np.sqrt(np.mean(pcm[i : i + 480] ** 2)) > 0.006
    ]
    if not frames:
        raise ValueError("Empty synthetic speech")
    return pcm[: frames[-1] + 480]


def audio(voice, name):
    first, following, gap = FIXTURES[name]
    prefix = synth(voice, first)
    pcm = (
        np.concatenate(
            [
                np.zeros(4800, np.float32),
                prefix,
                np.zeros(gap * 24, np.float32),
                synth(voice, following),
            ]
        )
        if following
        else np.concatenate([np.zeros(4800, np.float32), prefix])
    )
    raw = (np.clip(pcm, -1, 1) * 32767).astype("<i2").tobytes()
    return raw, {
        "speech_ms": round(len(pcm) / 24),
        "prefix_end_ms": round(200 + len(prefix) / 24),
        "continuation_start_ms": round(200 + len(prefix) / 24 + gap)
        if following
        else None,
        "input_sha256": hashlib.sha256(raw).hexdigest(),
    }


def rules_and_tools():
    rules = (ROOT / "backend/src/garageaid_instructions.txt").read_text()
    directive = "Используй только JSON по схеме: answer, tool (none для ответа), arguments (JSON-строка объекта)."
    assert rules.count(directive) == 1
    rules = rules.replace(
        directive,
        "Для ответа без действия говори по-русски кратко и по существу. Для действия вызови одну соответствующую функцию с её параметрами. Не произноси предварительных подтверждений перед ответом.",
    )
    start = rules.index(
        "Для capture.photo, capture.video_start и capture.video_stop arguments"
    )
    end = rules.index("Видеоинструменты", start)
    rules = rules[:start] + "Инструменты съёмки не принимают параметров. " + rules[end:]
    rules = rules.replace(
        "configuration.propose(settings)", "configuration.propose(settings_json)"
    )
    entries = json.loads((ROOT / "backend/src/openai_tools.json").read_text())
    tools = []
    for e in entries:
        if e["tool"] == "none":
            continue
        rules = rules.replace(e["tool"], e["function"]["name"])
        if e["tool"] == "capture.video_stop":
            continue
        tool = e["function"].copy()
        tool.pop("strict", None)
        tools.append(tool)
    rules += " Входной текстовый JSON — контекст приложения, а новый вопрос поступает в аудио. Не озвучивай контекст. Учитывай целиком фразу пользователя, в том числе отрицание и последующее исправление."
    return rules, tools


class TrackedSocket:
    """Track server-acknowledged items so reuse cannot inherit a previous fixture."""

    def __init__(self, ws):
        self.ws = ws
        self.items = set()
        self.reused = False
        self.cleared_items = 0

    async def send(self, value):
        await self.ws.send(value)

    async def recv(self):
        raw = await self.ws.recv()
        event = json.loads(raw)
        if event["type"] in ["conversation.item.added", "conversation.item.created"]:
            self.items.add(event["item"]["id"])
        elif event["type"] == "conversation.item.deleted":
            self.items.discard(event["item_id"])
        return raw

    async def reset(self):
        # No more responses are requested here; the previous trial must be terminal.
        expected = self.items.copy()
        if not expected:
            raise RuntimeError("No acknowledged conversation items to reset")
        self.cleared_items = len(expected)
        await self.send(json.dumps({"type": "input_audio_buffer.clear"}))
        for item_id in expected:
            await self.send(
                json.dumps({"type": "conversation.item.delete", "item_id": item_id})
            )
        cleared_audio = False
        async with asyncio.timeout(5):
            while expected or not cleared_audio:
                event = json.loads(await self.recv())
                if event["type"] == "error":
                    raise RuntimeError("Session reset rejected")
                if event["type"] == "input_audio_buffer.cleared":
                    cleared_audio = True
                if event["type"] == "conversation.item.deleted":
                    if event["item_id"] not in expected:
                        raise RuntimeError("Unexpected item deletion acknowledgment")
                    expected.remove(event["item_id"])
                if event["type"] == "response.created":
                    raise RuntimeError("Unexpected response during reset")
        if self.items:
            raise RuntimeError("Session reset left conversation items")
        self.reused = True


def connect(model):
    return websockets.connect(
        "wss://api.openai.com/v1/realtime?model=" + model,
        additional_headers={"Authorization": "Bearer " + credentials.key()},
        open_timeout=15,
        close_timeout=3,
        max_size=4 * 1024 * 1024,
        compression=None,
    )


@contextlib.asynccontextmanager
async def open_socket(model, pool):
    if pool is None:
        async with connect(model) as ws:
            yield TrackedSocket(ws)
    else:
        if model not in pool:
            pool[model] = TrackedSocket(await connect(model))
        else:
            await pool[model].reset()
        yield pool[model]


async def trial(model, vad, name, raw, metadata, pool=None):
    begin = time.monotonic()
    events = []
    responses = {}
    first_audio = None
    first_non_silent = None
    connect_ms = None
    ready_ms = None
    feed_start = None
    updated = None
    error = None

    def elapsed():
        return (
            round((time.monotonic() - feed_start) * 1000)
            if feed_start is not None
            else None
        )

    async with asyncio.timeout(50):
        async with open_socket(model, pool) as ws:
            acquisition_ms = round((time.monotonic() - begin) * 1000)
            connect_ms = 0 if ws.reused else acquisition_ms

            async def send(event):
                await ws.send(json.dumps(event, ensure_ascii=False))

            if not ws.reused:
                created = json.loads(await ws.recv())
                assert created["type"] == "session.created", created["type"]
            rules, tools = rules_and_tools()
            turn = (
                {
                    "type": "server_vad",
                    "silence_duration_ms": int(vad.split("_")[1]),
                    "threshold": 0.5,
                    "prefix_padding_ms": 300,
                }
                if vad.startswith("server_")
                else {
                    "type": "semantic_vad",
                    "eagerness": vad.split("_")[1] if vad != "manual" else "high",
                }
            )
            turn.update(create_response=True, interrupt_response=True)
            if vad == "manual":
                turn = None
            await send(
                {
                    "type": "session.update",
                    "session": {
                        "type": "realtime",
                        "model": model,
                        "instructions": rules,
                        "output_modalities": ["audio"],
                        "max_output_tokens": 256,
                        **(
                            {"reasoning": {"effort": "minimal"}}
                            if model.startswith("gpt-realtime-2")
                            else {}
                        ),
                        "tools": tools,
                        "tool_choice": "auto",
                        "audio": {
                            "input": {
                                "format": {"type": "audio/pcm", "rate": 24000},
                                "turn_detection": turn,
                            },
                            "output": {
                                "format": {"type": "audio/pcm", "rate": 24000},
                                "voice": "marin",
                            },
                        },
                    },
                }
            )
            while True:
                e = json.loads(await ws.recv())
                if e["type"] == "error":
                    return {
                        "ok": False,
                        "error_code": e["error"].get("code"),
                        "error_param": e["error"].get("param"),
                        "error_type": e["error"].get("type"),
                        "stage": "session.update",
                        "connect_ms": connect_ms,
                    }
                if e["type"] == "session.updated":
                    updated = e["session"]
                    break
            assert updated["model"] == model
            assert (
                not model.startswith("gpt-realtime-2")
                or updated["reasoning"]["effort"] == "minimal"
            )
            assert (
                updated["audio"]["input"]["turn_detection"] is None
                if turn is None
                else updated["audio"]["input"]["turn_detection"]["type"] == turn["type"]
            )
            if turn is not None:
                for key, value in turn.items():
                    assert updated["audio"]["input"]["turn_detection"][key] == value
            assert updated["audio"]["input"]["format"] == {
                "type": "audio/pcm",
                "rate": 24000,
            }
            assert updated["audio"]["output"]["format"] == {
                "type": "audio/pcm",
                "rate": 24000,
            }
            assert updated["audio"]["output"]["voice"] == "marin"
            ready_ms = round((time.monotonic() - begin) * 1000)
            context = {
                "history": [],
                "attachments": [],
                "tool_results": [],
                "configuration_dialog": False,
                "device_context": {
                    "capabilities": {
                        "capture_photo": True,
                        "video_start": True,
                        "video_stop": False,
                    },
                    "recording": False,
                    "selected_dialog": {
                        "id": "realtime-fixture-dialog",
                        "title": "Тестовый диалог",
                    },
                },
                "settings": {"settings": {}},
            }
            await send(
                {
                    "type": "conversation.item.create",
                    "item": {
                        "type": "message",
                        "role": "user",
                        "content": [
                            {
                                "type": "input_text",
                                "text": json.dumps(context, ensure_ascii=False),
                            }
                        ],
                    },
                }
            )
            feed_start = time.monotonic()
            finished = asyncio.Event()
            pacing = {"max_sender_lag_ms": 0, "last_speech_chunk_sent_ms": None}

            async def feed():
                padded = raw if vad == "manual" else raw + bytes(24000 * 2 * 10)
                for offset in range(0, len(padded), 960):
                    if finished.is_set():
                        return
                    target = (
                        feed_start
                        + (offset + len(padded[offset : offset + 960])) / 48000
                    )
                    await asyncio.sleep(max(0, target - time.monotonic()))
                    pacing["max_sender_lag_ms"] = max(
                        pacing["max_sender_lag_ms"],
                        round((time.monotonic() - target) * 1000),
                    )
                    await send(
                        {
                            "type": "input_audio_buffer.append",
                            "audio": base64.b64encode(
                                padded[offset : offset + 960]
                            ).decode(),
                        }
                    )
                    if offset < len(raw) <= offset + 960:
                        pacing["last_speech_chunk_sent_ms"] = elapsed()
                if vad == "manual":
                    await asyncio.sleep(
                        max(0, feed_start + len(raw) / 48000 - time.monotonic())
                    )
                    await send({"type": "input_audio_buffer.commit"})
                    await send({"type": "response.create"})

            feeder = asyncio.create_task(feed())
            try:
                deadline = feed_start + len(raw) / 48000 + 12
                while time.monotonic() < deadline:
                    try:
                        e = json.loads(
                            await asyncio.wait_for(
                                ws.recv(),
                                timeout=max(0.01, deadline - time.monotonic()),
                            )
                        )
                    except TimeoutError:
                        break
                    t = elapsed()
                    kind = e["type"]
                    rid = e.get("response_id")
                    if kind == "error":
                        error = {
                            "code": e["error"].get("code"),
                            "param": e["error"].get("param"),
                            "type": e["error"].get("type"),
                        }
                        break
                    if kind in [
                        "input_audio_buffer.speech_started",
                        "input_audio_buffer.speech_stopped",
                        "input_audio_buffer.committed",
                        "response.created",
                        "response.done",
                        "response.output_item.done",
                    ]:
                        event = {"type": kind, "ms": t}
                        for k in ["audio_start_ms", "audio_end_ms"]:
                            if k in e:
                                event[k] = e[k]
                        if kind == "response.created":
                            rid = e["response"]["id"]
                            responses[rid] = {
                                "created_ms": t,
                                "audio_chunks": 0,
                                "audio_ms": 0,
                            }
                        if (
                            kind == "response.output_item.done"
                            and e["item"]["type"] == "function_call"
                        ):
                            event["function"] = {
                                k: e["item"].get(k)
                                for k in ["name", "arguments", "status"]
                            }
                        if kind == "response.done":
                            r = e["response"]
                            rid = r["id"]
                            entry = responses.setdefault(rid, {})
                            entry.update(
                                done_ms=t,
                                status=r["status"],
                                usage=r.get("usage"),
                                output=[
                                    {
                                        k: v
                                        for k, v in x.items()
                                        if k
                                        in [
                                            "type",
                                            "name",
                                            "arguments",
                                            "status",
                                            "content",
                                        ]
                                    }
                                    for x in r["output"]
                                ],
                            )
                        events.append(event)
                    if kind == "response.output_audio.delta":
                        if first_audio is None:
                            first_audio = t
                        chunk = base64.b64decode(e["delta"])
                        samples = (
                            np.frombuffer(chunk, dtype="<i2").astype(np.float32) / 32768
                        )
                        entry = responses.setdefault(rid, {})
                        entry["audio_chunks"] = entry.get("audio_chunks", 0) + 1
                        entry["audio_ms"] = entry.get("audio_ms", 0) + len(chunk) / 48
                        if entry.get("first_audio_ms") is None:
                            entry["first_audio_ms"] = t
                        voiced = any(
                            np.sqrt(np.mean(samples[i : i + 480] ** 2)) > 0.006
                            for i in range(0, len(samples), 480)
                            if len(samples[i : i + 480])
                        )
                        if voiced and first_non_silent is None:
                            first_non_silent = t
                        if voiced and entry.get("first_non_silent_ms") is None:
                            entry["first_non_silent_ms"] = t
                    if kind == "response.done" and t >= metadata["speech_ms"]:
                        # A terminal output after the fixture ends is enough to evaluate.
                        break
            finally:
                finished.set()
                feeder.cancel()
                await asyncio.gather(feeder, return_exceptions=True)
    row = {
        "session_reused": ws.reused,
        "cleared_items": ws.cleared_items,
        "connection_or_reset_ms": acquisition_ms,
        "connect_ms": connect_ms,
        "configuration_ready_ms": ready_ms,
        "accepted_vad": updated["audio"]["input"]["turn_detection"],
        "first_audio_after_end_ms": None
        if first_audio is None
        else first_audio - metadata["speech_ms"],
        "first_non_silent_after_end_ms": None
        if first_non_silent is None
        else first_non_silent - metadata["speech_ms"],
        "events": events,
        "responses": list(responses.values()),
        "error": error,
        "pacing": pacing,
        "accepted_effort": updated.get("reasoning", {}).get("effort"),
        **metadata,
    }
    return dict(row, **evaluate(row))


def evaluate(row):
    end = row.get("speech_ms", 0)
    calls = [
        e["function"]
        for e in row.get("events", [])
        if e.get("function", {}).get("status") == "completed"
    ]
    # A complete function request is observable before a later cancellation.
    if not calls:
        calls = [
            x
            for r in row.get("responses", [])
            for x in r.get("output", [])
            if x.get("type") == "function_call" and x.get("status") == "completed"
        ]
    completed = [
        r
        for r in row.get("responses", [])
        if r.get("status") == "completed" and r.get("done_ms", 0) >= end
    ]
    transcripts = [
        c.get("transcript", "")
        for r in completed
        for x in r.get("output", [])
        for c in x.get("content", [])
        if c.get("type") in ["audio", "output_audio"]
    ]
    answer = " ".join(transcripts).strip()
    first = row.get("first_non_silent_after_end_ms")
    premature = first is not None and first < 0
    correct = bool(re.fullmatch(r"(?:четыре|4)[.!?]?", answer.lower()))
    ok = (
        not row.get("error")
        and not calls
        and not premature
        and bool(completed)
        and correct
        and first is not None
    )
    return {
        "ok": ok,
        "answer": answer,
        "evaluation": {
            "premature_audio": premature,
            "completed_function_requests": [c.get("name") for c in calls],
            "correct_final_answer": correct,
        },
    }


def self_test():
    # These cases catch the two weak prototype verdicts: output_audio vs audio,
    # and an early acknowledgment followed by a correct final answer.
    import copy

    good = {
        "speech_ms": 1000,
        "first_non_silent_after_end_ms": 300,
        "error": None,
        "events": [],
        "responses": [
            {
                "status": "completed",
                "done_ms": 1400,
                "output": [
                    {
                        "type": "message",
                        "content": [{"type": "output_audio", "transcript": "Четыре."}],
                    }
                ],
            }
        ],
    }
    assert evaluate(good)["ok"]
    early = copy.deepcopy(good)
    early["first_non_silent_after_end_ms"] = -300
    assert (
        not evaluate(early)["ok"] and evaluate(early)["evaluation"]["premature_audio"]
    )
    called = copy.deepcopy(good)
    called["events"] = [
        {
            "function": {
                "name": "capture_photo",
                "arguments": "{}",
                "status": "completed",
            }
        }
    ]
    assert not evaluate(called)["ok"]
    partial = copy.deepcopy(good)
    partial["events"] = [
        {
            "function": {
                "name": "capture_photo",
                "arguments": "{",
                "status": "incomplete",
            }
        }
    ]
    assert evaluate(partial)["ok"]
    cancelled = copy.deepcopy(good)
    cancelled["responses"].insert(
        0,
        {
            "status": "cancelled",
            "done_ms": 500,
            "output": [
                {
                    "type": "message",
                    "content": [{"type": "output_audio", "transcript": "Сейчас запущ"}],
                }
            ],
        },
    )
    assert evaluate(cancelled)["ok"]
    failed = copy.deepcopy(good)
    failed["responses"][0]["status"] = "incomplete"
    assert not evaluate(failed)["ok"]
    extra = copy.deepcopy(good)
    extra["responses"][0]["output"][0]["content"][0]["transcript"] = (
        "Сейчас сделаю фото. Четыре."
    )
    assert not evaluate(extra)["ok"]
    assert not evaluate(dict(good, error={"code": "fixture"}))["ok"]
    assert not evaluate(dict(good, first_non_silent_after_end_ms=None))["ok"]

    async def reset_checks():
        class FixtureSocket:
            def __init__(self, events):
                self.events = iter(events)
                self.sent = []

            async def recv(self):
                return json.dumps(next(self.events))

            async def send(self, value):
                self.sent.append(json.loads(value))

        native = FixtureSocket(
            [
                {"type": "input_audio_buffer.cleared"},
                {"type": "conversation.item.deleted", "item_id": "previous_answer"},
                {"type": "conversation.item.deleted", "item_id": "previous_question"},
            ]
        )
        tracked = TrackedSocket(native)
        tracked.items = {"previous_question", "previous_answer"}
        await tracked.reset()
        assert not tracked.items and tracked.reused and tracked.cleared_items == 2
        assert {
            e.get("item_id")
            for e in native.sent
            if e["type"] == "conversation.item.delete"
        } == {"previous_question", "previous_answer"}
        for event in [
            {"type": "error"},
            {"type": "conversation.item.deleted", "item_id": "wrong_item"},
            {"type": "response.created"},
        ]:
            tracked = TrackedSocket(FixtureSocket([event]))
            tracked.items = {"previous_question"}
            try:
                await tracked.reset()
                raise AssertionError("Unacknowledged isolation was accepted")
            except RuntimeError:
                assert not tracked.reused

    asyncio.run(reset_checks())
    print(
        json.dumps(
            {"ok": True, "offline_verdict_fixtures": 9, "offline_reset_fixtures": 4}
        )
    )


async def main(options):
    init_started = time.monotonic()
    voice = PiperVoice.load(str(options.voice))
    voice_init_ms = round((time.monotonic() - init_started) * 1000)
    audio_fixtures = {}
    fixture_costs = {}
    for c in options.cases:
        started = time.monotonic()
        audio_fixtures[c] = audio(voice, c)
        fixture_costs[c] = round((time.monotonic() - started) * 1000)
    run_metadata = {
        "voice_sha256": hashlib.sha256(options.voice.read_bytes()).hexdigest(),
        "voice_init_ms": voice_init_ms,
        "versions": {
            n: importlib.metadata.version(n)
            for n in ["websockets", "numpy", "piper-tts"]
        },
    }
    passed = True
    pool = {} if options.reuse_session else None
    try:
        for repeat in range(options.repeats):
            for name in options.cases:
                raw, metadata = audio_fixtures[name]
                for vad in options.vad if repeat % 2 == 0 else options.vad[::-1]:
                    for model in options.models:
                        try:
                            row = await trial(model, vad, name, raw, metadata, pool)
                        except Exception as error:  # noqa: BLE001 - retain failures without logging authenticated exception details
                            row = {
                                "ok": False,
                                "error_type": type(error).__name__,
                            }  # never log authenticated exception/request objects
                        passed &= row["ok"]
                        if not row["ok"] and pool is not None and model in pool:
                            # An unsuccessful trial never leaves a socket for the next one.
                            await pool.pop(model).ws.close()
                        print(
                            json.dumps(
                                dict(
                                    repeat=repeat,
                                    case=name,
                                    model=model,
                                    vad=vad,
                                    fixture_synthesis_ms=fixture_costs[name],
                                    metadata=run_metadata,
                                    **row,
                                ),
                                ensure_ascii=False,
                            ),
                            flush=True,
                        )
    finally:
        if pool is not None:
            await asyncio.gather(*(s.ws.close() for s in pool.values()))
    return 0 if passed else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--live", action="store_true")
    parser.add_argument("--voice", type=pathlib.Path)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument(
        "--reuse-session",
        action="store_true",
        help="Reuse socket, acknowledging audio/history deletion between fixtures",
    )
    parser.add_argument(
        "--cases",
        nargs="+",
        choices=FIXTURES,
        default=["text", "photo_cancel", "video_cancel", "negative"],
    )
    parser.add_argument(
        "--vad",
        nargs="+",
        choices=[
            "manual",
            "server_1200",
            "server_200",
            "semantic_high",
            "semantic_medium",
            "semantic_low",
        ],
        default=["server_1200", "semantic_high"],
    )
    parser.add_argument(
        "--models",
        nargs="+",
        choices=["gpt-realtime-2.1-mini", "gpt-realtime-2.1", "gpt-realtime-mini"],
        default=["gpt-realtime-2.1-mini"],
    )
    parser.add_argument("--repeats", type=int, choices=range(1, 6), default=1)
    options = parser.parse_args()
    if options.self_test:
        self_test()
        raise SystemExit(0)
    if not options.live:
        parser.error("--live required; uses API account billing/allowance")
    if not options.voice:
        parser.error("--voice is required for live synthetic speech")
    raise SystemExit(asyncio.run(main(options)))
