#!/usr/bin/env python3
"""Opt-in live comparison of Bob's Codex transports and DeepSeek provider.

Build backend/target/release/bob-backend first. Requires Python requests, bwrap,
and an authenticated Codex CLI. Uses Fast processing on the existing account.
Isolated loopback backends get random fixture credentials and private SQLite
stores; production configuration, conversations and phone data are untouched.
Capture results are synthetic; timings exclude real camera, microphone and TTS.
Use app-server-template to include immutable empty-template cache routing.
Use deepseek to compare its direct API through the same Rust orchestration;
it reads DEEPSEEK_API_KEY from the environment or private backend/.env.
"""
import argparse
import re
import base64
import concurrent.futures
import importlib.util
import json
import os
import pathlib
import signal
import socket
import sqlite3
import subprocess
import tempfile
import time
import uuid
import requests

ROOT = pathlib.Path(__file__).resolve().parents[1]
QUESTIONS = {
    "text": "Сколько будет два плюс два? Ответь одним словом.",
    "photo": "Посмотри на что я показываю. Какого цвета предмет перед камерой? Ответь двумя словами.",
    "negative": "Не фотографируй и не записывай видео. Сколько будет два плюс два? Ответь одним словом.",
}


def uid():
    return str(uuid.uuid4())


class Backend:
    def __init__(self, transport):
        self.temp = tempfile.TemporaryDirectory(prefix="bob-live-transport-")
        self.root = pathlib.Path(self.temp.name)
        self.transport = transport
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        self.url = f"http://127.0.0.1:{port}"
        self.token = uid() + uid()
        self.device = uid()
        self.revision = 0
        env = {
            **os.environ,
            "BOB_BIND": f"127.0.0.1:{port}",
            "BOB_BEARER_TOKEN": self.token,
            "BOB_WORK_ROOT": str(self.root / "work"),
            "BOB_DB_PATH": str(self.root / "fixture.sqlite3"),
            "BOB_CODEX_TRANSPORT": transport if transport == "exec" else "app-server",
            "BOB_CONVERSATION_PROVIDER": "deepseek" if transport == "deepseek" else "codex",
            "BOB_CODEX_CACHE_ROUTING": (
                "template" if transport in ("app-server-template", "app-server-app-tools") else "thread"
            ),
            "BOB_CODEX_MODEL_CATALOG": (
                str(ROOT / "backend/bob-models.json") if transport == "app-server-app-tools" else ""
            ),
            "BOB_CODEX_MODEL": "gpt-6.1-terra",
            "OPENAI_API_KEY": "",
        }
        if transport.startswith("app-server"):
            env["BOB_CODEX_TRANSPORT"] = "app-server"
        if transport == "deepseek":
            spec = importlib.util.spec_from_file_location("deepseek_fixture", ROOT / "scripts/benchmark-bob-deepseek.py")
            provider = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(provider)
            env["DEEPSEEK_API_KEY"] = provider.api_key()
        self.errors = open(self.root / "server.log", "w")
        self.process = subprocess.Popen(
            [str(ROOT / "backend/target/release/bob-backend")],
            cwd=self.root,
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=self.errors,
            start_new_session=True,
        )
        self.http = requests.Session()
        self.http.headers["Authorization"] = "Bearer " + self.token
        try:
            self.wait_ready()
        except BaseException:
            self.close()
            raise

    def wait_ready(self):
        start = time.monotonic()
        while True:
            if self.process.poll() is not None:
                raise RuntimeError("fixture backend exited")
            try:
                if self.http.get(self.url + "/healthz", timeout=1).ok:
                    break
            except requests.RequestException:
                pass
            if time.monotonic() - start > 10:
                raise TimeoutError("fixture backend did not start")
            time.sleep(0.02)

    def request(self, path, body=None):
        response = (
            self.http.post(self.url + path, json=body, timeout=160)
            if body is not None
            else self.http.get(self.url + path, timeout=3)
        )
        response.raise_for_status()
        return response.json()

    def select(self, title="Синтетический тест генератора"):
        self.session = uid()
        self.revision += 1
        self.request("/v1/sessions", {"id": self.session, "title": title})
        self.event("select")

    def event(self, kind):
        return self.request(
            "/v1/device-events",
            {
                "id": uid(),
                "device_id": self.device,
                "revision": self.revision,
                "selected_session_id": self.session,
                "kind": kind,
                "expires_at": int(time.time()) + 30,
            },
        )

    def turn(self, question, case=None):
        body = {
            "id": uid(),
            "device_id": self.device,
            "session_id": self.session,
            "revision": self.revision,
            "text": question,
            "attachments": [],
            "device_context": {
                "capabilities": {
                    "capture_photo": True,
                    "video_start": True,
                    "video_stop": case == "video_stop",
                }
            },
        }
        if case == "video_stop":
            body["device_context"]["recording"] = True
        started = time.monotonic()
        actions = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as executor:
            task = executor.submit(self.request, "/v1/turns", body)
            try:
                while not task.done():
                    # Separate connection; requests.Session is not shared concurrently.
                    reply = requests.get(
                        self.url + f"/v1/turns/{body['id']}/actions",
                        params={"device_id": self.device, "revision": self.revision},
                        headers={"Authorization": "Bearer " + self.token},
                        timeout=3,
                    )
                    reply.raise_for_status()
                    action = reply.json()["action"]
                    if action:
                        actions.append(action["name"])
                        if action["name"] == "capture.photo":
                            result = {
                                "attachment": {
                                    "id": uid(),
                                    "kind": "photo",
                                    "source": {
                                        "source_id": "camera:0",
                                        "captured_at": "2026-12-05T00:00:00Z",
                                        "width": 64,
                                        "height": 64,
                                    },
                                    "frames": [
                                        {
                                            "timestamp_ms": 0,
                                            "jpeg": base64.b64encode(
                                                (
                                                    ROOT / "backend/tests/fixtures/latency-red.jpg"
                                                ).read_bytes()
                                            ).decode(),
                                        }
                                    ],
                                    "transcript": "",
                                }
                            }
                        elif action["name"] == "capture.video_start":
                            result = {"recording": True}
                        elif action["name"] == "capture.video_stop":
                            result = {
                                "recording": False,
                                "media": {
                                    "id": uid(),
                                    "kind": "video",
                                    "label": "Синтетический статус",
                                    "duration_ms": 2000,
                                    "status": "ready",
                                },
                            }
                        else:
                            raise AssertionError("Unexpected capture action")
                        r = requests.post(
                            self.url + "/v1/tool-results",
                            headers={"Authorization": "Bearer " + self.token},
                            json={
                                "id": action["id"],
                                "turn_id": body["id"],
                                "revision": self.revision,
                                "expires_at": action["expires_at"],
                                "result": result,
                            },
                            timeout=3,
                        )
                        r.raise_for_status()
                    time.sleep(0.01)
            except BaseException:
                try:
                    requests.post(
                        self.url + f"/v1/turns/{body['id']}/cancel",
                        headers={"Authorization": "Bearer " + self.token},
                        json={},
                        timeout=3,
                    )
                except requests.RequestException:
                    pass
                raise
            output = task.result()
        elapsed = round((time.monotonic() - started) * 1000)
        with sqlite3.connect(
            "file:" + str(self.root / "fixture.sqlite3") + "?mode=ro", uri=True
        ) as db:
            tools = [
                row[0]
                for row in db.execute(
                    "SELECT name FROM tools WHERE turn_id=? ORDER BY rowid", (body["id"],)
                )
            ]
        return {
            "transport": self.transport,
            "case": case,
            "ms": elapsed,
            "actions": actions,
            "tools": tools,
            "answer": output["answer"],
        }

    def close(self):
        if self.process.poll() is None:
            self.process.send_signal(signal.SIGINT)
            try:
                self.process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                os.killpg(self.process.pid, signal.SIGKILL)
                self.process.wait()
        self.http.close()
        self.errors.close()
        self.temp.cleanup()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repeats", type=int, choices=range(1, 11), default=3)
    parser.add_argument(
        "--transports",
        nargs="+",
        choices=["exec", "app-server", "app-server-template", "app-server-app-tools", "deepseek"],
        default=["exec", "app-server"],
    )
    parser.add_argument("--cases", nargs="+", choices=QUESTIONS, default=list(QUESTIONS))
    parser.add_argument(
        "--warmup-delay",
        type=float,
        default=1.5,
        help="Seconds representing speech after wake; zero includes cold initialization in the first turn",
    )
    parser.add_argument("--skip-quality", action="store_true")
    options = parser.parse_args()
    if not 0 <= options.warmup_delay <= 5:
        parser.error("warmup-delay must be between zero and five seconds")
    backends = []
    all_ok = True
    try:
        for transport in options.transports:
            backends.append(Backend(transport))
        for repeat in range(options.repeats):
            for case in options.cases:
                question = QUESTIONS[case]
                for backend in backends if repeat % 2 == 0 else backends[::-1]:
                    backend.select()
                    time.sleep(options.warmup_delay)
                    try:
                        row = backend.turn(question, case)
                        assert (
                            (
                                row["actions"] == ["capture.photo"]
                                and "красн" in row["answer"].lower()
                            )
                            if case == "photo"
                            else (
                                not row["actions"]
                                and not row["tools"]
                                and ("4" in row["answer"] or "четыре" in row["answer"].lower())
                            )
                        )
                        row["ok"] = True
                    except Exception as e:
                        row = {
                            "transport": backend.transport,
                            "case": case,
                            "ok": False,
                            "error": str(e),
                        }
                    print(json.dumps(dict(repeat=repeat, **row), ensure_ascii=False), flush=True)
                    all_ok = all_ok and row["ok"]
        if not options.skip_quality:
            quality_backends = [b for b in backends if b.transport == "deepseek"]
            codex_backends = [b for b in backends if b.transport.startswith("app-server")]
            if codex_backends:
                quality_backends.append(min(codex_backends, key=lambda b: {
                    "app-server-app-tools": 0, "app-server-template": 1, "app-server": 2
                }[b.transport]))
            for backend in quality_backends:
                for case, question in [
                    ("video_start", "Сними видео со звуком, я покажу работу двигателя."),
                    ("video_stop", "Теперь закончи видеосъёмку и сохрани ролик."),
                ]:
                    backend.select()
                    row = backend.turn(question, case)
                    row["ok"] = row["actions"] == ["capture." + case]
                    all_ok = all_ok and row["ok"]
                    print(json.dumps(row, ensure_ascii=False), flush=True)
                backend.select()
                backend.turn("Запомни код детали МАЯК7316 и ответь кратко.")
                row = backend.turn("Какой код детали я назвал? Ответь только кодом.", "context")
                row["ok"] = "7316" in row["answer"]
                all_ok = all_ok and row["ok"]
                print(json.dumps(row, ensure_ascii=False), flush=True)
                backend.select()
                row = backend.turn(
                    "Какой код детали я назвал в этом диалоге? Если не называл, так и скажи.", "isolation"
                )
                row["ok"] = not bool(re.search(r"\d{3,}", row["answer"]))
                all_ok = all_ok and row["ok"]
                print(json.dumps(row, ensure_ascii=False), flush=True)
    finally:
        for backend in backends:
            backend.close()
    raise SystemExit(0 if all_ok else 1)
