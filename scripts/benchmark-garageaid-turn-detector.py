#!/usr/bin/env python3
"""Offline rejection probe for fast semantic endpointing with synthetic Russian speech.

Requires numpy, onnxruntime, piper-tts and explicit local model/helper/voice paths.
Downloads, hardware capture, app changes and uploads are not performed. The
reviewed Pipecat helper and Smart Turn 3.2 weights are pinned by SHA-256. Speech
synthesis/model startup are excluded from per-probe feature + inference timings.
A fast classifier is insufficient: continuation/cancellation failures are retained.
"""

import argparse
import hashlib
import importlib.util
import io
import json
import pathlib
import time
import wave
import numpy as np
import onnxruntime as ort
from piper_tts import PiperVoice
from piper_tts.config import SynthesisConfig

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--model", type=pathlib.Path, required=True)
parser.add_argument("--features", type=pathlib.Path, required=True)
parser.add_argument("--voice", type=pathlib.Path, required=True)
options = parser.parse_args()
MODEL_SHA = "2bb026316b14a660486a75b1733cd3fbab8c2fd0314dc9af7be49f8cca967e4f"
FEATURES_SHA = "139b047d10dee42ad5b4894489012e515a882d8f5e2bffe8ad27b30728fc9968"
for path, expected in [(options.model, MODEL_SHA), (options.features, FEATURES_SHA)]:
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        parser.error("Unexpected model/helper checksum; review before changing the pin")
spec = importlib.util.spec_from_file_location("features", options.features)
f = importlib.util.module_from_spec(spec)
spec.loader.exec_module(f)
metadata = {
    "model_sha256": MODEL_SHA,
    "features_sha256": FEATURES_SHA,
    "voice_sha256": hashlib.sha256(options.voice.read_bytes()).hexdigest(),
    "voice": options.voice.name,
    "onnxruntime": ort.__version__,
    "numpy": np.__version__,
    "intra_op_threads": 1,
    "inter_op_threads": 1,
    "tts_noise_scale": 0.0,
    "tts_noise_w_scale": 0.0,
    "tts_length_scale": 1.0,
}

ort_options = ort.SessionOptions()
ort_options.intra_op_num_threads = 1
ort_options.inter_op_num_threads = 1
ort_options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
started = time.perf_counter()
model = ort.InferenceSession(
    str(options.model), sess_options=ort_options, providers=["CPUExecutionProvider"]
)
init_ms = (time.perf_counter() - started) * 1000
voice = PiperVoice.load(str(options.voice))


def synth(text):
    data = io.BytesIO()
    with wave.open(data, "wb") as w:
        voice.synthesize_wav(
            text,
            w,
            syn_config=SynthesisConfig(
                noise_scale=0.0, noise_w_scale=0.0, length_scale=1.0
            ),
        )
    with wave.open(io.BytesIO(data.getvalue()), "rb") as w:
        raw = (
            np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32)
            / 32768
        )
        rate = w.getframerate()
    pcm = np.interp(
        np.arange(int(len(raw) * 16000 / rate)) * rate / 16000, np.arange(len(raw)), raw
    ).astype(np.float32)
    frames = [
        i
        for i in range(0, len(pcm) - 320, 320)
        if np.sqrt(np.mean(pcm[i : i + 320] ** 2)) > 0.006
    ]
    return pcm[: frames[-1] + 320]


def predict(pcm):
    start = time.perf_counter()
    audio = pcm[-128000:]
    if len(audio) < 128000:
        audio = np.pad(audio, (128000 - len(audio), 0))
    features = f.compute_whisper_log_mel_features(audio, do_normalize=True)[None]
    features_ms = (time.perf_counter() - start) * 1000
    probability = float(model.run(None, {"input_features": features})[0][0][0])
    return {
        "probability": probability,
        "features_ms": round(features_ms, 3),
        "total_ms": round((time.perf_counter() - start) * 1000, 3),
    }


fixtures = [
    ("text", "Сколько будет два плюс два?", None, 0),
    ("unfinished", "Если у меня генератор", None, 0),
    ("unfinished_search", "Найди разговор про", None, 0),
    ("look_pause", "Посмотри, на что я показываю.", "Что видно перед камерой?", 600),
    ("photo_cancel", "Боб, сделай фото.", "Нет, не надо.", 700),
    ("video_cancel", "Боб, начни запись видео.", "Нет, не надо.", 900),
    ("negated_question", "Не фотографируй.", "Сколько будет два плюс два?", 700),
]
for name, first, second, gap in fixtures:
    prefix = synth(first)
    full = (
        np.concatenate([prefix, np.zeros(gap * 16, np.float32), synth(second)])
        if second
        else prefix
    )
    rows = []
    for silence in [100, 200, 300, 500, 700, 900]:
        if second and silence >= gap:
            continue
        probe = np.concatenate([prefix, np.zeros(silence * 16, np.float32)])
        rows.append(
            {
                "at": "prefix_pause" if second else "end",
                "silence_ms": silence,
                **predict(probe),
            }
        )
    if second:
        for silence in [200, 300, 500]:
            rows.append(
                {
                    "at": "end",
                    "silence_ms": silence,
                    **predict(
                        np.concatenate([full, np.zeros(silence * 16, np.float32)])
                    ),
                }
            )
    print(
        json.dumps(
            {
                "case": name,
                "first": first,
                "following": second,
                "intended_gap_ms": gap,
                "speech_ms": round(len(full) / 16),
                "model_init_ms": round(init_ms, 3),
                "metadata": metadata,
                "probes": rows,
            },
            ensure_ascii=False,
        ),
        flush=True,
    )
