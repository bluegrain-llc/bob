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
