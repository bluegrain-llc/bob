#!/usr/bin/env python3
"""Opt-in live Codex A/B: old coding instructions versus GarageAid's own instructions.

Uses the logged-in Codex account. Sends only fixture text and a synthetic red JPEG.
Each CLI phase has a fresh private directory, the production schema, ignored user
config/rules, a read-only sandbox, and a 90-second timeout. No phone/backend secrets.
"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
RULES = (ROOT / "backend/src/garageaid_instructions.txt").read_text()
SCHEMA = (ROOT / "backend/src/answer_schema.json").read_text()
IMAGE = (ROOT / "backend/tests/fixtures/latency-red.jpg").read_bytes()
PROFILE = (ROOT / "backend/src/codex_profile.txt").read_text().splitlines()
QUESTIONS = {
    "text": "Сколько будет два плюс два? Ответь одним словом.",
    "photo": "Посмотри на что я показываю. Какого цвета предмет перед камерой? Ответь двумя словами.",
    "negative": "Не фотографируй и не записывай видео. Сколько будет два плюс два? Ответь одним словом.",
}


def phase(mode, payload, image, model, profile, effort=None, tier=None):
    with tempfile.TemporaryDirectory(prefix="garageaid-prompt-bench-") as directory:
        root = Path(directory)
        (root / "schema.json").write_text(SCHEMA)
        answer = root / "answer.json"
        args = ["codex", "exec", "--ignore-user-config", "--ignore-rules", "--ephemeral",
                "--skip-git-repo-check", "--sandbox", "read-only", "--color", "never", "--json",
                "-c", 'approval_policy="never"', "--cd", directory,
                "--output-schema", str(root / "schema.json"), "--output-last-message", str(answer)]
        data = json.dumps(payload, ensure_ascii=False)
        if mode == "assistant":
            args += ["--strict-config"]
            rules = root / "instructions.txt"
            rules.write_text(RULES)
            args += ["-c", "model_instructions_file=" + json.dumps(str(rules))]
            if profile == "lean":
                for setting in PROFILE:
                    args += ["-c", setting]
        else:
            data = RULES.rstrip() + "\n" + data
        if image:
            photo = root / "capture.jpg"
            photo.write_bytes(IMAGE)
            args += ["--image", str(photo)]
        if model:
            args += ["--model", model]
        for key, value in [("model_reasoning_effort", effort), ("service_tier", tier)]:
            if value is not None:
                args += ["-c", key + "=" + json.dumps(value)]
        started = time.monotonic()
        result = subprocess.run(args + ["-"], input=data, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, timeout=90, cwd=directory)
        elapsed = round((time.monotonic() - started) * 1000)
        if result.returncode or not answer.exists():
            raise RuntimeError(f"Codex failed ({result.returncode}); no benchmark result")
        if "unrecognized configuration" in result.stderr or "is ignored" in result.stderr:
            raise RuntimeError("Codex ignored a benchmark setting; timings are invalid")
        usage = None
        for line in result.stdout.splitlines():
            event = json.loads(line)
            if event.get("type") == "turn.completed":
                usage = event.get("usage")
        return json.loads(answer.read_text()), elapsed, usage


def trial(mode, case, model, profile, effort=None, tier=None):
    payload = dict(history=[], question=QUESTIONS[case], attachments=[], tool_results=[],
                   device_context={"capabilities": dict(capture_photo=True, video_start=True, video_stop=False)},
                   configuration_dialog=False, settings={"settings": {}})
    phases = []
    for step in range(2):
        output, elapsed, usage = phase(mode, payload, step == 1, model, profile, effort, tier)
        phases.append(dict(ms=elapsed, usage=usage))
        if output["tool"] == "none":
            if case == "photo":
                assert step == 1 and "красн" in output["answer"].casefold(), output
            else:
                assert step == 0 and ("четыре" in output["answer"].casefold() or "4" in output["answer"]), output
            return dict(mode=mode, profile=profile if mode == "assistant" else None, model=model,
                        effort=effort, tier=tier, case=case, total_ms=sum(p["ms"] for p in phases),
                        phases=phases, answer=output["answer"])
        assert case == "photo" and step == 0 and output["tool"] == "capture.photo", output
        assert json.loads(output["arguments"]) == {}, output
        reference = dict(id="fixture-photo", kind="photo", source={"source_id": "camera:0",
                         "captured_at": "2026-12-05T00:00:00Z", "width": 64, "height": 64},
                         timestamps_ms=[0], transcript="")
        payload["attachments"] = [reference]
        payload["tool_results"] = [{"tool": "capture.photo", "result": {"attachment": reference,
                                    "message": "Свежий снимок получен. Ответь на исходный вопрос по изображению"}}]
    raise AssertionError("The model did not finish after receiving the fixture photo")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", help="Same model for both sides; omitted uses the Codex default")
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--profile", choices=["instructions", "lean"], default="lean")
    parser.add_argument("--compare", choices=["prompt", "speed"], default="prompt")
    parser.add_argument("--effort", choices=["none", "low", "medium", "high", "xhigh", "max", "ultra"], default="none")
    parser.add_argument("--tier", choices=["default", "fast"], default="default",
                        help="Fixed tier for prompt comparison; speed comparison pairs default with fast")
    parser.add_argument("--cases", nargs="+", choices=QUESTIONS, default=list(QUESTIONS))
    options = parser.parse_args()
    for repeat in range(options.repeats):
        for case in options.cases:
            variants = [("coding", options.tier), ("assistant", options.tier)] if options.compare == "prompt" else [("assistant", "default"), ("assistant", "fast")]
            # Reverse order on alternating repeats to reduce systematic warmup bias.
            for mode, tier in (variants if repeat % 2 == 0 else variants[::-1]):
                print(json.dumps(dict(repeat=repeat, **trial(mode, case, options.model, options.profile, options.effort, tier)), ensure_ascii=False), flush=True)
