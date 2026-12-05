# Response latency experiments

The target is less than 500 ms from the end of the user's utterance to the first audible answer that addresses the request. An acknowledgement such as «Сейчас посмотрю» does not count as that answer. Photo capture remains a model decision; asleep mode must not open capture or send conversation to AI.

## Baseline: 0.4.1

A physical Samsung SM-G996B, Vosk, and the configured Codex runtime (`gpt-6.1-terra`, reasoning `none`) produced these observations on 2026-12-05:

| Stage after a visual question ends | Time |
|---|---:|
| Silence endpoint and local recognition | 3.02 s |
| Model photo decision | 7.34 s |
| Capture request, photo, save, and return | 1.64 s |
| Model image answer | 6.05 s |
| Answer available / playback requested, including other overhead | 18.22 s |
| Playback and return to listening | 12.20 s |

A simple text-only arithmetic question took 8.02 s to reach playback. These are single-flow observations, not p50/p95 or measurements of the first audible sample.

## Experiment 1: decode while the user speaks

Before this change, the phone waited for the entire utterance and then ran full-vocabulary Vosk and a constrained command pass on its PCM. Both native decoders now consume microphone chunks on a separate worker while the utterance is being recorded. Finalized segments accumulate until the same silence endpoint; the worker finalizes once and returns the complete question and local-command result. The shared AudioRecord reader and video audio never wait for decoding. A bounded PCM queue reports overload rather than silently dropping audio.

`SpeechLatencyDeviceTest` replays the same packaged Russian PCM through the same native model and both command/speech recognizers on the physical Samsung. It compares the previous batch implementation with microphone-paced decoding, asserts identical transcripts and command results, verifies silence rejection and fresh-utterance isolation, and checks that processing keeps up with input.

| Sample | Batch work after input (ms) | Streaming finalization (ms) |
|---|---:|---:|
| 1 | 1,028 | 114 |
| 2 | 1,033 | 85 |
| 3 | 1,026 | 96 |
| Median | **1,028** | **96** |

The hardware `InteractionDeviceTest` also passed: wake-only rejection, local photo/video with an unreachable backend and OpenAI conversational transcription selected, one microphone, audio/video tracks, narration retention, normal and separated-name spoken-stop cleanup, retained media and failed-recording recovery. Observed finalization tails in the acoustic run were 69–146 ms.

The 1.2 s silence endpoint, utterance limit, command matching, selected conversational transcriber, recording cleanup and model-controlled capture are unchanged. This experiment reduces decoding work after the endpoint; it does not achieve the overall 500 ms target. Model calls, camera latency and speech playback still need work. APK rollback needs no database migration.

Reproduce after installing both APKs:

```sh
adb -s <serial> shell am instrument -w \
  -e class dev.bob.assistant.SpeechLatencyDeviceTest -e bobSpeechLatency true \
  dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
adb -s <serial> logcat -d -s BobSpeechLatency:I
adb -s <serial> shell am instrument -w \
  -e class dev.bob.assistant.InteractionDeviceTest -e bobInteractionE2E true \
  dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

## Experiment 2: push model capture requests over WebSocket

Previously the phone submitted a turn over HTTP, then polled for a model-requested capture every 400 ms. Version 0.4.3 reuses an authenticated WebSocket for turns, capture requests, receipts and results. The connection warms on wake without delaying local commands. Model decisions, camera acquisition, private local saves and explicit sending remain unchanged. Large attachment payloads use the existing HTTP path before any socket submission; dropped sockets fail the draft and never replay it.

`websocket_push_removes_device_action_poll_wait` alternates three HTTP-poll and three WebSocket runs against the same local Rust server and deterministic executable model fixture. It measures turn submission through receipt of the capture request, with no camera work:

| Sample | HTTP polling (ms) | WebSocket push (ms) |
|---|---:|---:|
| 1 | 402 | 12 |
| 2 | 401 | 15 |
| 3 | 402 | 15 |
| Median | **402** | **15** |

This proves removal of the fixed polling wait in that controlled fixture. It is not an end-to-end response result or a claim of a universal 387 ms saving: the real saving depends on when the model finishes relative to a poll. The 1.2 s speech endpoint and seconds-long Codex calls still prevent the 500 ms target.

Backend coverage includes authenticated photo/video actions, image rejection, connection reuse, device binding, idempotent completed turns, cancellation, disconnect cleanup and rejection of unfinished-turn replay. Five physical-phone `TurnSocketDeviceTest` cases verify real Android sockets, exact receipts, reuse, late-response isolation, cancellation, disconnect without replay, protocol errors and pre-submission HTTP routing for oversized payloads.

The physical-phone live `ModelCaptureDeviceTest` passed in 91.22 s against the deployed WebSocket backend: an acoustic ordinary look question reached the model, its fresh photo returned in the same turn, model video start/stop worked, and local spoken stop of a model-started recording preserved narration while removing the control command. This is the duration of the complete multi-step test, not response latency.

The offline `InteractionDeviceTest` passed in 58.338 s with the unreachable backend and OpenAI transcription selected, confirming connection warming does not gate local capture. An earlier run failed when the acoustic recognizer heard «ок начни запись видео» rather than «Боб, начни запись видео». The repeat used unchanged matching; capture matching was not loosened to hide the recognition failure.

```sh
cargo test --locked --manifest-path backend/Cargo.toml websocket_push_removes_device_action_poll_wait -- --nocapture
adb -s <serial> shell am instrument -w \
  -e class dev.bob.assistant.TurnSocketDeviceTest \
  dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

### Model transport probes

Small isolated probes also used a persistent Codex app-server, a short Russian prompt, fresh ephemeral threads, the same arithmetic question and no tools. Three Terra runs over stdio reached the first text delta in 2.574/2.842/2.606 s; three over local WebSocket took 3.090/3.728/2.985 s. These sequential tiny samples do not establish a transport ranking, but do not support claiming a model speedup from WebSocket alone. A Luna/stdio probe took 2.462/3.478/2.898 s and did not improve the median. No model or service-tier change was deployed from these probes. Their prompts differ from the full Bob orchestration, so comparison to the baseline is exploratory.
