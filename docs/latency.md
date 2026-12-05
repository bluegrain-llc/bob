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

## Experiment 3: remove the coding-agent prompt and unused tools

Codex previously received its general coding-agent instructions plus Bob's Russian rules as the user prompt. Conversational turns now use the supported `model_instructions_file` replacement with the same Bob rules. The private temporary file contains only app-owned text. The question, selected history, settings and tool results remain JSON on stdin. The app-tool schema is unchanged. A shared per-invocation profile disables shell, subagents, manual file-image viewing, image generation, sleep, apps, plugins, workflows, Code Mode, planning and web search. Image attachments still reach the model directly. The read-only sandbox, ignored user config/rules, ephemeral working directories, cancellation and execution bounds remain in force. Strict configuration rejects unsupported settings.

`scripts/benchmark-codex-prompts.py` compares the prior coding prompt with this exact profile and schema. It starts a fresh private CLI directory for every phase, alternates order between repeats, uses three repeats per case, checks that ordinary/negated questions do not request capture, and checks that a visual question requests the synthetic red photo and correctly answers after receiving it. It sends only fixture text/image through the existing Codex login; it uses no phone/backend credential.

| Fixture | Previous samples (ms) | Bob profile samples (ms) | Previous median (ms) | Bob median (ms) |
|---|---|---|---:|---:|
| Text arithmetic | 4,197 / 7,548 / 3,669 | 3,469 / 3,451 / 3,621 | 4,197 | 3,469 |
| Model photo decision plus image answer | 10,210 / 9,555 / 6,910 | 7,039 / 8,200 / 6,983 | 9,555 | 7,039 |
| Negated capture plus arithmetic | 3,747 / 4,180 / 3,853 | 3,417 / 6,220 / 4,074 | 3,853 | 4,074 |

The arithmetic first-phase input fell from about 16,663 to 7,966 tokens. All answers and expected tool choices passed. The text and photo medians improved; the negated case regressed and the samples show substantial serving variation. Three repeats do not establish p95 or guarantee a per-request gain. The photo fixture excludes microphone, camera acquisition, phone transport and TTS, so these are model/CLI component times, not end-to-end response times. The 500 ms target remains unmet.

All 23 Rust tests and clippy passed, including private app-owned rules separated from an instruction-shaped question, normal history isolation, idempotency, capture validation and disconnect cancellation. The physical Samsung live model-capture flow passed (80.234 s total test duration), including real photo delivery, model video controls and cleaned offline spoken stop. The live dialog flow passed (95.802 s total suite duration), covering selected context, new-dialog isolation, configuration preview/application, explicit photo and video questions, and return to sleep. These full test durations are not per-answer latency measurements. A final real-CLI check also accepted the strict profile and answered a negated-capture arithmetic request without capture.

```sh
python3 scripts/benchmark-codex-prompts.py --model gpt-6.1-terra --profile lean
```

Exploratory instruction-only runs had smaller, inconsistent gains. An earlier `base_instructions` CLI override was found to be ignored; those timings do not prove that replacement worked. The supported file setting was then verified, and the retained benchmark rejects ignored-setting warnings. `--strict-config` was added afterward as the production guard; it does not change the accepted model request.

Native MCP photo prototypes successfully returned an image within one CLI invocation, but did not improve the initial three photo samples (structured 8.985/6.868/9.459 s; native 8.885/11.555/8.403 s). A subsequent experiment mixing native and JSON capture instructions produced duplicate photo requests and was rejected. Native capture was not shipped from these trials. Separate service-tier probes still took seconds to first text; no paid tier or model change was deployed.

A corrected native prototype then used the same lean CLI profile, native-only photo routing and a schema that excluded JSON capture requests. It answered correctly in three runs: native 6.891/6.137/6.920 s versus structured 7.471/6.851/6.928 s. The medians differ by only 37 ms, smaller than the observed serving variation; this does not justify adding a production MCP bridge for speed. The prototype remains outside the app.

## Experiment 4: explicit minimum effort and Fast mode

At the user's request, conversational CLI invocations now explicitly set `model_reasoning_effort="none"` and `service_tier="fast"`. The traced Terra default already had reasoning disabled, so `none` pins the existing minimum rather than reducing it further. Codex maps `fast` to the priority request tier ([configuration reference](https://learn.chatgpt.com/docs/config-file/config-reference)); Fast mode uses premium processing ([official Fast mode guide](https://developers.openai.com/api/docs/guides/fast-mode)). Model/account support is required. This changes the conversation profile, leaving the compatibility `/v1/ask` path and chosen model/transcriber unchanged.

The same full-profile/schema fixture alternated Standard and Fast at effort `none`, reversing order on the middle repeat:

| Fixture | Standard samples (ms) | Fast samples (ms) | Standard median (ms) | Fast median (ms) |
|---|---|---|---:|---:|
| Text arithmetic | 4,243 / 3,315 / 3,376 | 3,103 / 3,771 / 3,643 | 3,376 | 3,643 |
| Photo decision plus image answer | 7,484 / 6,879 / 9,499 | 5,951 / 6,475 / 6,033 | 7,484 | 6,033 |
| Negated capture plus arithmetic | 3,304 / 4,238 / 5,176 | 3,131 / 4,523 / 2,731 | 4,238 | 3,131 |

All fixture answers and tool choices passed. Photo and negated-capture medians improved; text median regressed. These tiny samples show serving variation and do not prove a universal speedup or the 500 ms end-to-end target. The benchmark now records explicit model, effort and tier, and can reproduce this comparison without changing deployment settings:

```sh
python3 scripts/benchmark-codex-prompts.py --model gpt-6.1-terra --compare speed --effort none
```

Verification: 23 Rust tests, clippy and release build passed. A real-CLI check of the updated comparison harness accepted both tiers and rejected capture for a negated request. The physical Samsung model-capture flow passed with the deployed Fast profile (86.502 s total test duration): fresh photo delivered in the same turn, model video start/stop, shared microphone and cleaned offline spoken stop. That full test duration is not a per-answer latency measurement.

The default prompt comparison fixes both sides to Standard and effort `none`, so adding Fast to the production profile does not confound the earlier prompt experiment. `--tier fast` can explicitly change that fixed tier.

Additional rejected probes: starting the same CLI two seconds before supplying stdin gave cold samples 3.529/3.495/3.516 s versus 3.415/4.131/3.517 s after input for prepared processes (medians 3.516/3.517 s); no pre-spawn pool was added. A separate arithmetic model sweep gave medians 3.995 s for Terra/none/Standard, 3.517 s for GPT-5.6 Luna/low/Standard, 3.557 s for GPT-6 Luna/low/Standard, and 4.484 s for GPT-6.1 Sol/low/Ultrafast. Three samples of arithmetic do not establish general assistant quality, and none approached 500 ms, so no model change was deployed.

## Experiment 5: prepare the dialog while the user speaks

Android 0.4.4 synchronizes the selected dialog on wake, independently of the existing socket warming. Previously session creation and selection synchronization waited for the first completed question. A question joins the same mutex, so preparation and the turn cannot duplicate selection. Preparation has a five-second deadline, is cancelled by cancellation or selection changes, and checks the selection revision before sending the event. Failure leaves local commands available and lets an explicit question retry synchronization. Startup remains asleep and does not connect; preparation does not send speech, start a model turn, or open capture.

`WakePreparationDeviceTest` runs the actual service and Android sockets against an isolated local fixture account. Both versions wait a fixed 1.5 seconds between wake and question submission to represent time spent speaking. The server delays session and selection responses by 250 ms each; its model fixture answers immediately. The measurement starts at text submission and ends when the server receives the turn, excluding recognition, model inference, capture and TTS.

| Sample | Previous synchronization (ms) | Prepared on wake (ms) |
|---|---:|---:|
| 1 | 559 | 59 |
| 2 | 597 | 71 |
| 3 | 588 | 48 |
| Median | **588** | **59** |

This controlled comparison demonstrates that synchronization can leave the first question's critical path when the user speaks long enough to overlap it. It does not establish a fixed 529 ms saving on a real network, a follow-up-turn improvement, or the 500 ms end-to-end target. Wake-plus-question still waits for required synchronization; correctness is retained rather than submitting against an unselected dialog. An earlier build without the preparation deadline measured 15/42/34 ms after preparation; the table uses the final bounded implementation. The first baseline attempt completed one sample, then failed to relaunch an already-open activity; the fixture now clears its activity task between samples, and the complete baseline passed.

All six physical-phone fixture tests passed: five ran together, and the additional switch-during-preparation test passed separately. Coverage includes duplicate-free wake-plus-question, sleep and dialog switching during held session creation, a failed preparation followed by a successful question, and timeout releasing the mutex while the original response is still held. All 11 JVM tests, lint and APK builds passed.

The live model-capture flow passed on the same Samsung and deployed Fast backend (75.332 s total suite duration), including fresh photo delivery into the original turn and model-controlled video. The offline acoustic regression initially failed because the recognizer heard «бог ночные запись видео» instead of the video-start command. An unchanged repeat passed in 62.979 s: local photo/video, one microphone, normal and separated-name spoken-stop cleanup, and recording recovery. Matching was not loosened. Full-suite durations are not response latency measurements.

The live dialog regression also passed (72.818 s total): wake-plus-question, follow-up context, isolated new dialogs, search/switch/close/reopen, separate configuration, activity recreation, and explicit saved-photo/video sending.

```sh
adb -s <serial> shell am instrument -w \
  -e class dev.bob.assistant.WakePreparationDeviceTest -e bobWakePreparation true \
  dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
adb -s <serial> logcat -d -s BobWakePreparation:I
```

For a baseline comparison, build the same fixture with the pre-0.4.4 service and select only `prepareWhileSpeakingRemovesFirstTurnSyncWait` with `-e bobExpectPrepared false`. This fixture uses neither a production credential nor a cloud model.

## Full phone measurements and recovery fixes — 0.4.5

Six successful acoustic requests on the Samsung SM-G996B used real Vosk, the live backend and Codex, actual camera acquisition, and Russian TTS. Three text requests measured 5.300/5.811/17.300 seconds from fixture speech end to the first detectable answer audio; three model-requested photo questions measured 11.830/12.230/13.400 seconds. Medians are **5.811 seconds for text** and **12.230 seconds for photos**. These are a small controlled sample, not a field percentile or a 500 ms result.

Temporary profiling hooks used the existing microphone's boot-time PCM timestamps and 10 ms RMS windows to detect speech end and answer audio. This is approximate acoustic onset at a calibrated threshold, not exact perceptual first sound. Hooks and profiler tests were removed from the installed release. Scalar measurements, the temporary patch and fixture sources remain in ignored local artifacts; no user audio or real workshop media was used.

The following stages belong to each median-total sample, so each column adds to its measured total. Codex durations include CLI startup and inference; transport/orchestration is the residual of the phone round trips after subtracting those durations.

| Stage | Text (s) | Photo (s) |
|---|---:|---:|
| Waiting for utterance endpoint | 1.241 | 2.354 |
| Finish local recognition | 0.107 | 0.160 |
| Phone preparation and response persistence | 0.023 | 0.046 |
| Codex text answer / photo decision | 4.065 | 4.070 |
| Dispatch, capture, save and deliver photo result | — | 1.039 |
| Codex image answer | — | 4.000 |
| Backend transport and orchestration | 0.162 | 0.332 |
| Playback startup through detectable audio | 0.213 | 0.229 |
| **Total** | **5.811** | **12.230** |

Steps outside Codex cost **1.746 seconds for text** and **4.160 seconds for the photo**. Photo acquisition/save itself took 0.942 seconds inside its 1.039-second stage; camera opening took 0.065 seconds. Completing the spoken photo answer and resuming listening took another 5.403 seconds after audio onset, excluded from the initial-response total.

The 17.300-second text outlier spent 12.586 seconds waiting for an endpoint: background energy repeatedly reset the silence clock. Do not assume the configured 1.2 seconds of silence always means 1.2 seconds after the person finishes. Noise-floor calibration remains a candidate for a separate experiment.

Shorter silence endpoints were tested against eleven acoustic fixtures, including commands followed by a negation and questions with pauses. A 300 ms endpoint truncated 10/11 fixtures and would have prematurely accepted six capture commands; 500 ms truncated 6/11 with four premature captures; 700 ms truncated 3/11 with two premature captures. The existing 1.2-second endpoint rejected all six corrected capture requests. No endpoint shortening was deployed.

Profiling also exposed two correctness failures, fixed in 0.4.5:

- Local dialog creation reset coordinator activity to idle while leaving ordinary microphone input paused. Completing an idle local operation now resumes recognition. A physical acoustic regression creates a dialog and asks an ordinary question; all seven wake-preparation fixtures pass together.
- Codex upgraded from 0.165.0 to 0.171.0 and changed its default to `gpt-6.2-sol`, which rejected effort `none`. The conversational profile now pins the tested `gpt-6.1-terra`; explicit model overrides still take precedence. No fallback silently increases reasoning or drops isolation.

The stable build passes 23 Rust tests, clippy with warnings denied, 11 Android JVM tests, lint and debug/test builds. The live dialog/context/configuration/explicit-attachment regression passed in 79.203 seconds. Full-suite durations are not answer latency measurements.

## Other providers and smaller models — 2026-12-05

`scripts/benchmark-bob-providers.py` sends Bob's production instructions and structured answer schema with synthetic Russian questions and a 64×64 red JPEG. A photo trial must request `capture.photo` and then describe the supplied image. No device actions execute. CLI phases use fresh private directories, disabled native tools and a 90-second bound. Only fixtures go upstream; existing logged-in accounts are used for Codex and Claude. Claude access through the user's CLI is not a free Anthropic API account or proof of zero additional charges.

Three core trials per case/model produced these medians. The photo column sums two model phases and excludes real acquisition, upload, speech recognition and playback. It must not be compared directly with the full-phone 12.230-second result above.

| Model | Text (s) | Photo decision + image answer (s) | Negated capture + text (s) |
|---|---:|---:|---:|
| Codex GPT-6.1 Terra, none/Fast | 3.674 | 7.550 | 3.670 |
| Claude Haiku 5.5, low | **1.829** | **5.209** | **2.135** |
| Claude Sonnet 5.5, low | 2.635 | 5.519 | 2.475 |
| Codex GPT-5.6 Luna, low/Fast | 4.039 | 8.940 | 3.716 |
| Codex GPT-6.2 Sol, low/Fast | 4.583 | 8.096 | 4.054 |
| Codex GPT-6 Luna, low/Fast | 4.195 | Failed 3/3 camera requests | 3.728 |
| Claude Haiku 4.5, low | 2.406 | Failed 3/3 camera requests | 2.415 |

Haiku 5.5 reduced the measured text component by 50% and photo model components by 31% relative to this Terra sample. Sonnet reduced them by 28% and 27%. These are separate model/component comparisons, not deployed whole-app improvements. Aliases resolved to `claude-haiku-5-5` and `claude-sonnet-5-5`, using Claude CLI 2.1.336; Codex used 0.171.0. Haiku/Sonnet 5.5 use adaptive thinking and cannot disable it entirely; `low` was requested. The benchmark does not represent identical reasoning budgets across providers.

Claude also reports an internal API duration. Haiku medians were 0.659 seconds for text and 2.780 seconds summed across the photo phases; Sonnet reported 1.517 and 3.141 seconds. The wall-clock medians above include roughly 1.2 seconds of wrapper overhead per CLI phase. Internal API metrics are not independently measured direct-API latency, first-token latency, or audible response time. They motivate a direct API integration experiment rather than prove its final speed.

Seven additional fixture checks cover video start/stop, history recall, new-dialog isolation, session search, exact deletion-preview IDs and a basic alternator question. Haiku 5.5, Sonnet 5.5, Terra, GPT-6.2 Sol and GPT-5.6 Luna passed all seven once; Haiku 4.5 failed video start, video stop and search by claiming those actions were unavailable. These minimal checks do not establish workshop diagnostic quality, destructive-action safety across arbitrary prompts, or production reliability. Capture and configuration regressions still need physical end-to-end verification before switching providers.

Gemini's direct REST adapter targets free-tier-eligible `gemini-3.5-flash-lite` and `gemini-3.6-flash` with minimal thinking, stateless requests, no built-in tools and a fresh HTTPS connection per phase. It reads `GEMINI_API_KEY` from the environment or ignored private `backend/.env`, never from command arguments. Authentication was not available for the initial comparison: the pre-existing Google credentials returned insufficient scope, and no cloud services or billing settings were changed. **No Gemini latency result is claimed.** The adapter's request/response shape is checked locally; live compatibility and quota remain to be verified after key setup. HTTP/quota failures are recorded rather than retried invisibly.

```sh
python3 scripts/benchmark-bob-providers.py --models terra haiku sonnet --repeats 3
python3 scripts/benchmark-bob-providers.py --models haiku sonnet \
  --cases video_start video_stop context isolation search delete mechanical --repeats 1
# Opt in after configuring a free-tier key privately:
python3 scripts/benchmark-bob-providers.py --models gemini_lite gemini_flash --repeats 3
```

Bob still starts **one `codex exec` per model step**, including two for a photo turn. The phone/backend WebSocket is persistent; it does not make Codex persistent. Current `codex app-server` offers stdio and WebSocket transports, but its CLI lacks the invocation's `--ignore-user-config` and `--ignore-rules` options. An equivalent isolated setup needs verification before replacing production. Prior tiny-prompt app-server probes were not full Bob comparisons and do not establish an end-to-end saving. App-server reuse and direct provider APIs remain experiments, not deployed changes.

Official interfaces: [Claude CLI](https://code.claude.com/docs/en/cli-reference), [Claude thinking/model settings](https://code.claude.com/docs/en/model-config), [Anthropic pricing/access](https://platform.claude.com/docs/en/about-claude/pricing), [Gemini Interactions REST](https://aistudio.google.com/api-reference/interactions-api/create-interaction), [Gemini Flash-Lite pricing](https://aistudio.google.com/docs/models/gemini-3.5-flash-lite#pricing), [Gemini Flash pricing](https://aistudio.google.com/docs/models/gemini-3.6-flash#pricing).

## Experiment 7: persistent isolated Codex runtime

Conversational turns can now use `BOB_CODEX_TRANSPORT=app-server`. The existing `exec` default and `/v1/ask` compatibility path remain available. Codex 0.171.0 stays running behind a serialized stdio JSON-RPC connection. Every model step creates a new ephemeral thread with Bob's instructions, a read-only sandbox, disabled coding tools, the same structured output schema, effort `none` and Fast processing. Selected-dialog history remains in SQLite and is supplied explicitly; no thread is resumed across dialogs or model steps.

The app-server CLI lacks exec's ignore-user-config/rules flags. A Linux `bwrap` mount namespace exposes an auth-only TOML file in place of user configuration and empty user rules/skills/instruction files. It preserves the account-pool/credential-store metadata that exec itself retains, allows normal credential refresh, and leaves host configuration unchanged. Startup fails closed when configuration cannot be parsed or the mount/runtime is unavailable. Explicit `BOB_CODEX_TRANSPORT=exec` plus a backend restart rolls back the transport; failures never silently enable coding tools or retry a model request.

Backend startup and authenticated selection synchronization can initialize the runtime in the background. Initialization receives no dialog content and starts no model turn; its deadline is five seconds. A turn still has a 90-second model-phase bound and the existing six-tool/150-second orchestration limits. Cancellation takes the runtime out of the cache and kills its whole process group. Protocol errors also retire it; a later explicit request starts fresh. Completed threads are unsubscribed with zero unload delay. Failed housekeeping preserves the completed answer and retires the process instead of caching a damaged RPC stream.

Two live comparisons passed on the same machine/account, using Terra/none/Fast and only Russian fixtures plus the synthetic red JPEG:

| Fixture | Standalone exec median (s) | Standalone persistent median (s) | Backend exec median (s) | Backend persistent median (s) |
|---|---:|---:|---:|---:|
| Text arithmetic | 4.049 | 2.930 | 4.540 | **2.919** |
| Photo decision + image answer | 8.896 | 5.853 | 7.793 | **5.900** |
| Negated capture + arithmetic | 4.405 | 2.684 | 3.922 | **2.827** |

Each cell is the median of three trials, with order reversed on alternating repeats. The standalone prototype's one-time initialization took 1.265 seconds. Its custom app-server harness also consumed about 1,000 fewer input tokens than the CLI fixture, so these savings cannot all be assigned to process startup. The backend comparison ran the actual Rust transport, session/history code, tool validation and photo-result continuation in two separate loopback fixture servers with random credentials and private databases. It waits 1.5 seconds after selection to represent speaking time that can overlap initialization. Photo delivery is synthetic and polled locally every 10 ms; the numbers exclude real microphone endpointing, capture, Tailscale transmission, and speech playback.

The final paired backend medians improved by 36% for text, 24% for the photo workflow and 28% for the negated command. All eighteen core trials and four additional action/context checks passed on the final implementation. A preliminary comparison had shown larger savings (4.832 to 2.651 seconds for text; 9.930 to 5.478 seconds for photos); the table uses the fresh final-source comparison after startup and large-image handling changes. These small controlled samples do not establish production percentiles or a 500 ms audible answer. An implementation smoke also passed text (3.796 s), photo (5.825 s), model-selected video start/stop, history recall and new-dialog isolation; video statuses in this fixture are simulated, not physical recordings. A subsequent validation photo took 9.738 seconds and a runtime-reuse probe took 7.102 seconds; cloud latency remains variable even when the same process is retained. All fixture backend/runtime processes exited after cleanup.

A separate three-pair test restarted the fixture backend for every cold text request: cold samples were 5.113/4.678/4.427 seconds (median 4.678), followed by fresh-dialog requests on the same initialized runtime at 2.631/2.371/3.441 seconds (median 2.631). The 2.047-second difference includes initialization and inference variability; it is not a pure startup timer. Warming is therefore material, and an immediate question after runtime loss can still pay this cost. Background initialization on backend startup was added after this probe to give ordinary deployments more time to prepare before the next question.

Eight new process/protocol tests pass alongside the existing 23 integration tests. They cover mount canaries remaining unchanged on the host, runtime reuse with fresh threads/images, early and stale events, cancellation of descendants, timeout and explicit recovery, malformed/oversized/error replies, unexpected native tool requests, initialization without a model turn, large inline-image echoes, idle-process death, and preserving completed answers after cleanup failure. Formatting, clippy with warnings denied and the release build pass.

```sh
cargo build --locked --release --manifest-path backend/Cargo.toml
# Requires Python requests and an authenticated Codex account; makes live Fast calls.
python3 scripts/benchmark-bob-transports.py > /tmp/bob-transports.jsonl
```

The physical Samsung disconnected from ADB before the fresh speech/camera timing run. No temporary profiling APK was installed, and the source hooks were removed again. The last physical-phone evidence remains the earlier 0.4.5 exec measurements above; the new app-server transport has **not** yet had an audible end-to-end measurement. Gemini still requires the promised private API key. Background-noise endpoint adaptation remains a separate candidate; no silence policy changed in this experiment.

The thread lifecycle and protocol are documented in the [official app-server interface](https://learn.chatgpt.com/docs/app-server).

## Experiment 8: remove more Codex prompt overhead (not deployed)

A local, unauthenticated loopback Responses fixture captured synthetic model requests from Codex 0.171.0. It received no authentication header and made no external model call. Despite the legacy disable flags in Bob's profile, Terra's model catalog still selected Code Mode and exposed JavaScript execution and collaboration descriptions. This explains much of the remaining prompt overhead; disabling an older feature flag does not prove that the current model request has no native tools.

An isolated app-server comparison added these current settings, preserving Bob's instructions, schema, model, effort, Fast tier and environment/permission information:

```toml
agents.enabled = false
features.multi_agent_v2 = false
features.goals = false
skills.include_instructions = false
tools.experimental_request_user_input.enabled = false
include_collaboration_mode_instructions = false
```

The arithmetic request fell from 7,071 to 3,107 input tokens. This did not remove every native tool: the catalog still supplied Code Mode, file-patch, resource and clock descriptions. No catalog or runtime security policy was modified to force their removal.

Three alternating repeats of each fixture, plus seven behavior checks, all passed (25 results). Each photo result includes the model's capture decision and its answer from the synthetic red JPEG.

| Fixture | Current samples (ms) | Smaller-prompt samples (ms) | Current median | Smaller-prompt median |
|---|---|---|---:|---:|
| Text | 2,297 / 2,517 / 2,174 | 2,346 / 3,198 / 2,456 | 2,297 ms | 2,456 ms |
| Photo | 5,461 / 5,316 / 4,636 | 6,079 / 5,412 / 8,562 | 5,316 ms | 6,079 ms |
| Negated capture | 2,459 / 2,546 / 3,088 | 3,872 / 2,603 / 2,930 | 2,546 ms | 2,930 ms |

The current text prompt had 4,992 cached input tokens; the smaller prompt had zero on its first two text samples and 2,048 on its third. Serving variability and cache differences limit this small comparison. It establishes no latency benefit, so the candidate was not deployed. Additional checks covered video start/stop, selected history, new-dialog isolation, search, deletion preview and a mechanical question. These remain model-component fixtures, with no physical microphone, camera or playback.

## Experiment 9: persistent Claude CLI (comparison only)

`scripts/benchmark-bob-claude-runtime.py` compares fresh Claude CLI invocations with one running `claude --print --input-format stream-json --output-format stream-json` process. Both use the same Bob rules, structured-output schema, synthetic text/red JPEG fixtures, pinned `claude-haiku-5-5`, low effort, existing local login, disabled native tools/customizations and no on-disk session persistence. Complete structured results are validated; partial JSON is not treated as an answer. Each phase has a 90-second deadline, failure stops the run and teardown kills the fixture process group.

The first persistent text turn took about 1.74 s including most CLI initialization. It is excluded from the warm comparison below. Three alternating repeats per case then passed, as did that first turn (19 results):

| Fixture | Fresh-process samples (ms) | Warm-process samples (ms) | Fresh median | Warm median |
|---|---|---|---:|---:|
| Text | 1,856 / 2,081 / 1,994 | 929 / 794 / 798 | 1,994 ms | **798 ms** |
| Model photo decision plus synthetic image answer | 5,315 / 5,272 / 5,641 | 1,831 / 1,491 / 1,708 | 5,315 ms | **1,708 ms** |
| Negated capture | 1,844 / 2,162 / 2,208 | 732 / 824 / 959 | 2,162 ms | **824 ms** |

This shows a useful direction for Claude, with a material comparison limit: **the running Claude process retains native conversation history between requests**. The fresh process has no such history; Codex production uses fresh ephemeral threads with bounded application-owned context. This probe therefore does not establish dialog isolation, bounded long-running context, cancellation recovery or a safe production replacement. A production adapter would need those behaviors before use. CLI API-duration and usage counters accumulate across turns; the public script reports API-duration differences and labels cumulative fields explicitly. Wall-clock results above do not use those counters.

These timings exclude microphone endpointing/transcription, phone transport, real camera capture/save, image transfer and TTS. Even the 732 ms fastest complete warm result exceeds 500 ms before those steps. The last physical-phone trace still has a 1.2-second silence endpoint and roughly 0.2-second playback startup. Production continues using Codex's persistent app-server with Terra/none/Fast; no Claude provider switch or app change was deployed.

The existing Claude login is subscription access, not evidence of a free Anthropic API. The documented [`--bare` shortcut](https://code.claude.com/docs/en/headless#start-faster-with-bare-mode) cannot use that OAuth login and requires separate API authentication, so it was not tested. Gemini still requires the separately configured free-tier key; no Gemini result is inferred from these measurements.

Reproduce with fixture data only (requires the installed authenticated Claude CLI and uses its account allowance):

```sh
python3 scripts/benchmark-bob-claude-runtime.py --model haiku --repeats 3
```

The published script also passed all seven results of a fresh one-repeat live run after adding deadline enforcement and cumulative-counter handling. Its warm text/photo/negative times were 862/3,214/788 ms; the slower photo repeat illustrates serving variability. No physical-phone validation was possible in these experiments because the Samsung was disconnected.

## Experiment 10: share cache routing without sharing dialogs

`BOB_CODEX_CACHE_ROUTING=template` is an opt-in for the persistent app-server. Codex 0.171.0 uses an ephemeral root fork's metadata session ID for cache routing. Each model step now forks a fresh ephemeral child from one runtime-private, one-line metadata file containing only a UUID, runtime metadata and Bob's static instructions. The source never contains a question, image, tool result or answer. A read-only mount prevents the runtime from appending to it. Children have separate IDs and working directories, receive bounded application-owned history, and never become another child's source. Cancellation removes the runtime/template; the next explicit request creates a new key. Initialization makes no model turn.

The implementation checks that the fork response is ephemeral before sending user input. Unsupported forks and protocol errors fail closed without an automatic retry. The default `thread` route, exec transport and compatibility API remain available. The path-based fork and rollout metadata format depend on Codex 0.171.0; an upgrade needs revalidation. This route also selects a legacy native harness with fewer unused tool/collaboration descriptions: arithmetic input fell from about 7,073 to 4,783 tokens. Its warm cached prefix was about 4,608 tokens. The measured gain therefore cannot be attributed solely to cache routing.

A local unauthenticated Responses fixture checked two child requests: their cache keys matched, while the second contained neither the first question nor its answer. This checks the native request construction without sending app data externally. Four new Rust tests cover an immutable source, unique child IDs/images/model overrides, cancellation and template replacement, unsupported fork rejection, and rejection of non-ephemeral replies before user data is dispatched. All 35 Rust tests, formatting, clippy with warnings denied and the release build pass.

### Actual Rust API comparison

Three alternating repeats per fixture used two isolated loopback backends with private databases, random fixture credentials, Terra/none/Fast, and the same rules/schema. All eighteen timed trials and four video/history/isolation checks passed. The photo is a synthetic red JPEG; video tool statuses are simulated.

| Fixture | Independent-thread samples (ms) | Template samples (ms) | Previous median | Template median |
|---|---|---|---:|---:|
| Text | 3,501 / 3,848 / 2,768 | 3,146 / 1,949 / 3,492 | 3,501 ms | **3,146 ms** |
| Photo decision + image answer | 6,265 / 5,489 / 5,770 | 4,416 / 4,200 / 4,908 | 5,770 ms | **4,416 ms** |
| Negated capture | 5,408 / 3,414 / 3,008 | 2,605 / 2,207 / 2,892 | 3,414 ms | **2,605 ms** |

A preceding standalone app-server prototype passed all 25 results (three paired repeats plus seven action/context checks); its medians were text 2,837→2,243 ms, photo 5,352→4,759 ms and negation 2,976→2,354 ms. The first cold template request can be slower. Neither comparison establishes p95 or a guaranteed per-request saving.

```sh
cargo build --locked --release --manifest-path backend/Cargo.toml
python3 scripts/benchmark-bob-transports.py \
  --transports app-server app-server-template --repeats 3
```

### Physical Samsung: speech end through audible answer

The reconnected Samsung SM-G996B used real speaker-to-microphone Russian fixtures, Vosk, actual camera capture/save, deployed WebSocket backend and Android TTS. Temporary hooks timestamped shared-microphone RMS in 10 ms windows and service stages; the first two consecutive windows above a pre-measured noise threshold locate answer onset. This is an acoustic approximation, not a perceptual listening study. Each variant uses three fresh-dialog trials per case. Wake/setup and question playback occur before the measured interval. The normal 0.4.5 APK was restored after profiling; no endpoint, capture policy or transcriber changed.

| Flow | Independent-thread samples (s) | Template samples (s) | Previous median | Template median |
|---|---|---|---:|---:|
| Text | 7.330 / 4.450 / 5.009 | 4.661 / 3.821 / 4.440 | 5.009 s | **4.440 s** |
| Photo | 8.489 / 10.689 / 10.480 | 8.570 / 8.799 / 8.460 | 10.480 s | **8.570 s** |

Text improved 11% and photo 18% by these medians. Baseline and candidate blocks ran sequentially, so network/serving variation can affect the comparison. An earlier unchanged baseline attempt failed on an empty local transcript after four completed samples; its partial trace was retained, and the unchanged baseline was repeated. These measurements do not establish workshop recognition accuracy or the 500 ms goal.

The template photo trial nearest its median has this additive breakdown:

| Stage | Time |
|---|---:|
| Speech end → silence endpoint | 1.359 s |
| Final transcription | 0.155 s |
| Phone preparation | 0.047 s |
| Model photo decision + backend/phone round trip | 3.109 s |
| Dispatch + camera opening | 0.104 s |
| Capture and local save | 0.867 s |
| Close camera, prepare attachment and receipt | 0.041 s |
| Image answer + backend/phone round trip | 2.449 s |
| Save answer + first audible TTS sound | 0.439 s |
| **Total** | **8.570 s** |

Backend model-phase timers for this exact trial were 3.045 and 2.272 seconds. Subtracting their sum leaves **3.253 seconds outside model execution**, including endpointing, recognition, transport/orchestration, real photo acquisition and TTS startup. The median-total template text trial was 4.440 seconds: 2.579 seconds in the backend model phase and **1.861 seconds outside it**. Full answer playback and return to listening take an additional 5.40 seconds for this photo answer and 1.08 seconds for text; they are excluded from first-audible latency. The photo view was dark/blurred and the answer reported that limitation. The model still chose capture; no local visual-question bypass was added.

### Other ideas tested and rejected

Fresh prestarted Claude Haiku 5.5 processes preserve per-request isolation, unlike experiment 9's history-retaining process. Starting each fresh CLI 1.5 seconds before text input / 1.0 second before an image step, then accepting its complete structured result without waiting for CLI exit, passed 34 fixture results. Text median fell from 1,894 to 763 ms; photo from 5,649 to 3,317 ms. Preparation time is excluded to represent overlap with speaking/capture. Accepting strict JSON within an exact single Markdown fence instead of Claude's schema-output wrapper passed 16 further results, with 624 ms text and 2,254 ms photo medians. Unwrapped strict-JSON parsing failed three of sixteen cases. These are private prototypes, not a production Claude adapter or free Anthropic API measurement, and exclude phone costs.

CPU-only llama.cpp b13007 probes of Qwen3.5 0.8B and 2B tested a smaller local model instead of making unsupported speed estimates. Warm arithmetic medians were 576 and 806 ms, but the full Bob action/answer suite passed only 9/16 and 8/16 cases. A shorter action-only router reached 228–415 ms while passing only 3/11 cases, including unsafe capture decisions on negated/unrelated requests. A 2B native-tool variant passed 3/10. These models were rejected; the existing Ollama service and production provider were not changed. Gemini's promised private key remains absent, so no Gemini speed result is claimed.
