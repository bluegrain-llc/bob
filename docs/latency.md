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
  -e class com.bluegrain.garageaid.SpeechLatencyDeviceTest -e garageaidSpeechLatency true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
adb -s <serial> logcat -d -s GarageAidSpeechLatency:I
adb -s <serial> shell am instrument -w \
  -e class com.bluegrain.garageaid.InteractionDeviceTest -e garageaidInteractionE2E true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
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
  -e class com.bluegrain.garageaid.TurnSocketDeviceTest \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
```

### Model transport probes

Small isolated probes also used a persistent Codex app-server, a short Russian prompt, fresh ephemeral threads, the same arithmetic question and no tools. Three Terra runs over stdio reached the first text delta in 2.574/2.842/2.606 s; three over local WebSocket took 3.090/3.728/2.985 s. These sequential tiny samples do not establish a transport ranking, but do not support claiming a model speedup from WebSocket alone. A Luna/stdio probe took 2.462/3.478/2.898 s and did not improve the median. No model or service-tier change was deployed from these probes. Their prompts differ from the full GarageAid orchestration, so comparison to the baseline is exploratory.

## Experiment 3: remove the coding-agent prompt and unused tools

Codex previously received its general coding-agent instructions plus GarageAid's Russian rules as the user prompt. Conversational turns now use the supported `model_instructions_file` replacement with the same GarageAid rules. The private temporary file contains only app-owned text. The question, selected history, settings and tool results remain JSON on stdin. The app-tool schema is unchanged. A shared per-invocation profile disables shell, subagents, manual file-image viewing, image generation, sleep, apps, plugins, workflows, Code Mode, planning and web search. Image attachments still reach the model directly. The read-only sandbox, ignored user config/rules, ephemeral working directories, cancellation and execution bounds remain in force. Strict configuration rejects unsupported settings.

`scripts/benchmark-codex-prompts.py` compares the prior coding prompt with this exact profile and schema. It starts a fresh private CLI directory for every phase, alternates order between repeats, uses three repeats per case, checks that ordinary/negated questions do not request capture, and checks that a visual question requests the synthetic red photo and correctly answers after receiving it. It sends only fixture text/image through the existing Codex login; it uses no phone/backend credential.

| Fixture | Previous samples (ms) | GarageAid profile samples (ms) | Previous median (ms) | GarageAid median (ms) |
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
  -e class com.bluegrain.garageaid.WakePreparationDeviceTest -e garageaidWakePreparation true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
adb -s <serial> logcat -d -s GarageAidWakePreparation:I
```

For a baseline comparison, build the same fixture with the pre-0.4.4 service and select only `prepareWhileSpeakingRemovesFirstTurnSyncWait` with `-e garageaidExpectPrepared false`. This fixture uses neither a production credential nor a cloud model.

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

`scripts/benchmark-garageaid-providers.py` sends GarageAid's production instructions and structured answer schema with synthetic Russian questions and a 64×64 red JPEG. A photo trial must request `capture.photo` and then describe the supplied image. No device actions execute. CLI phases use fresh private directories, disabled native tools and a 90-second bound. Only fixtures go upstream; existing logged-in accounts are used for Codex and Claude. Claude access through the user's CLI is not a free Anthropic API account or proof of zero additional charges.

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
python3 scripts/benchmark-garageaid-providers.py --models terra haiku sonnet --repeats 3
python3 scripts/benchmark-garageaid-providers.py --models haiku sonnet \
  --cases video_start video_stop context isolation search delete mechanical --repeats 1
# Opt in after configuring a free-tier key privately:
python3 scripts/benchmark-garageaid-providers.py --models gemini_lite gemini_flash --repeats 3
```

GarageAid still starts **one `codex exec` per model step**, including two for a photo turn. The phone/backend WebSocket is persistent; it does not make Codex persistent. Current `codex app-server` offers stdio and WebSocket transports, but its CLI lacks the invocation's `--ignore-user-config` and `--ignore-rules` options. An equivalent isolated setup needs verification before replacing production. Prior tiny-prompt app-server probes were not full GarageAid comparisons and do not establish an end-to-end saving. App-server reuse and direct provider APIs remain experiments, not deployed changes.

Official interfaces: [Claude CLI](https://code.claude.com/docs/en/cli-reference), [Claude thinking/model settings](https://code.claude.com/docs/en/model-config), [Anthropic pricing/access](https://platform.claude.com/docs/en/about-claude/pricing), [Gemini Interactions REST](https://aistudio.google.com/api-reference/interactions-api/create-interaction), [Gemini Flash-Lite pricing](https://aistudio.google.com/docs/models/gemini-3.5-flash-lite#pricing), [Gemini Flash pricing](https://aistudio.google.com/docs/models/gemini-3.6-flash#pricing).

## Experiment 7: persistent isolated Codex runtime

Conversational turns can now use `GARAGEAID_CODEX_TRANSPORT=app-server`. The existing `exec` default and `/v1/ask` compatibility path remain available. Codex 0.171.0 stays running behind a serialized stdio JSON-RPC connection. Every model step creates a new ephemeral thread with GarageAid's instructions, a read-only sandbox, disabled coding tools, the same structured output schema, effort `none` and Fast processing. Selected-dialog history remains in SQLite and is supplied explicitly; no thread is resumed across dialogs or model steps.

The app-server CLI lacks exec's ignore-user-config/rules flags. A Linux `bwrap` mount namespace exposes an auth-only TOML file in place of user configuration and empty user rules/skills/instruction files. It preserves the account-pool/credential-store metadata that exec itself retains, allows normal credential refresh, and leaves host configuration unchanged. Startup fails closed when configuration cannot be parsed or the mount/runtime is unavailable. Explicit `GARAGEAID_CODEX_TRANSPORT=exec` plus a backend restart rolls back the transport; failures never silently enable coding tools or retry a model request.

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
python3 scripts/benchmark-garageaid-transports.py > /tmp/garageaid-transports.jsonl
```

The physical Samsung disconnected from ADB before the fresh speech/camera timing run. No temporary profiling APK was installed, and the source hooks were removed again. The last physical-phone evidence remains the earlier 0.4.5 exec measurements above; the new app-server transport has **not** yet had an audible end-to-end measurement. Gemini still requires the promised private API key. Background-noise endpoint adaptation remains a separate candidate; no silence policy changed in this experiment.

The thread lifecycle and protocol are documented in the [official app-server interface](https://learn.chatgpt.com/docs/app-server).

## Experiment 8: remove more Codex prompt overhead (not deployed)

A local, unauthenticated loopback Responses fixture captured synthetic model requests from Codex 0.171.0. It received no authentication header and made no external model call. Despite the legacy disable flags in GarageAid's profile, Terra's model catalog still selected Code Mode and exposed JavaScript execution and collaboration descriptions. This explains much of the remaining prompt overhead; disabling an older feature flag does not prove that the current model request has no native tools.

An isolated app-server comparison added these current settings, preserving GarageAid's instructions, schema, model, effort, Fast tier and environment/permission information:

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

`scripts/benchmark-garageaid-claude-runtime.py` compares fresh Claude CLI invocations with one running `claude --print --input-format stream-json --output-format stream-json` process. Both use the same GarageAid rules, structured-output schema, synthetic text/red JPEG fixtures, pinned `claude-haiku-5-5`, low effort, existing local login, disabled native tools/customizations and no on-disk session persistence. Complete structured results are validated; partial JSON is not treated as an answer. Each phase has a 90-second deadline, failure stops the run and teardown kills the fixture process group.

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
python3 scripts/benchmark-garageaid-claude-runtime.py --model haiku --repeats 3
```

The published script also passed all seven results of a fresh one-repeat live run after adding deadline enforcement and cumulative-counter handling. Its warm text/photo/negative times were 862/3,214/788 ms; the slower photo repeat illustrates serving variability. No physical-phone validation was possible in these experiments because the Samsung was disconnected.

## Experiment 10: share cache routing without sharing dialogs

`GARAGEAID_CODEX_CACHE_ROUTING=template` is an opt-in for the persistent app-server. Codex 0.171.0 uses an ephemeral root fork's metadata session ID for cache routing. Each model step now forks a fresh ephemeral child from one runtime-private, one-line metadata file containing only a UUID, runtime metadata and GarageAid's static instructions. The source never contains a question, image, tool result or answer. A read-only mount prevents the runtime from appending to it. Children have separate IDs and working directories, receive bounded application-owned history, and never become another child's source. Cancellation removes the runtime/template; the next explicit request creates a new key. Initialization makes no model turn.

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
python3 scripts/benchmark-garageaid-transports.py \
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

CPU-only llama.cpp b13007 probes of Qwen3.5 0.8B and 2B tested a smaller local model instead of making unsupported speed estimates. Warm arithmetic medians were 576 and 806 ms, but the full GarageAid action/answer suite passed only 9/16 and 8/16 cases. A shorter action-only router reached 228–415 ms while passing only 3/11 cases, including unsafe capture decisions on negated/unrelated requests. A 2B native-tool variant passed 3/10. These models were rejected; the existing Ollama service and production provider were not changed. Gemini's promised private key remains absent, so no Gemini speed result is claimed.

## Experiment 11: remove native coding tools through model metadata

The older `features.code_mode=false` flag does not override Terra's catalog-selected Code Mode. An isolated metadata profile sets direct tool mode, disables the native shell/Node REPL/patch tools and advertises no experimental tools. Current collaboration/skill flags suppress unused native guidance. GarageAid's structured app-tool schema and instructions are unchanged: the model still decides when to capture and Rust still authenticates, validates and executes actions.

The optional app-server setting `GARAGEAID_CODEX_MODEL_CATALOG` snapshots a deployment-owned JSON catalog into a private 0600 runtime file mounted read-only. Reads are bounded to 512 KiB; missing, invalid, empty and oversized catalogs fail without retrying another profile. The included `backend/garageaid-models.json` contains Terra metadata for Codex 0.171.0 and no account or app data. It requires revalidation with CLI/model changes; custom deployments should maintain metadata for their selected models. Unset the variable and restart to restore bundled metadata. Conversation settings cannot read or edit the catalog. Default, exec and compatibility behavior remain unchanged.

An unauthenticated loopback Responses fixture confirmed zero native tools in the request while preserving the selected model, GarageAid instructions, app schema, effort, Fast tier and read-only permissions. The compact checked-in metadata produces the same model request as the full experimental metadata after normalizing generated message IDs and temporary working directories. Arithmetic input fell from about 4,785 to 1,517 tokens; the warm cached prefix was about 1,408 tokens. These are model request measurements, not estimates from file size.

The standalone app-server probe alternated three repeats per case and passed all 25 action/context checks. Text median improved 2,714→2,239 ms, photo 4,596→4,212 ms and negation 2,532→2,084 ms. The actual Rust API comparison also passed all eighteen timed trials and four video/history/isolation checks:

| Fixture | Template samples (ms) | App-tool profile samples (ms) | Previous median | Candidate median |
|---|---|---|---:|---:|
| Text | 3,597 / 3,009 / 2,238 | 2,675 / 1,855 / 6,752 | 3,009 ms | **2,675 ms** |
| Photo | 4,725 / 5,393 / 5,437 | 8,696 / 4,985 / 4,396 | 5,393 ms | **4,985 ms** |
| Negated capture | 2,441 / 3,950 / 3,224 | 2,265 / 2,345 / 2,216 | 3,224 ms | **2,265 ms** |

These fixtures exclude real microphone, camera, device transport and playback. The first candidate photo and final candidate text were substantially slower than their paired baselines, despite the improved medians. Three repeats do not establish tail latency or a universal gain. Both variants use immutable empty-template forks and Terra/none/Fast. All 37 Rust tests pass, including catalog snapshot isolation, read-only mounting, failure without fallback and the existing cancellation/native-tool rejection suite; clippy passes with warnings denied.

```sh
python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template app-server-app-tools --repeats 3
```

A separate retest of only the six smaller-prompt flags with template routing passed 25 checks but did not improve medians: text 2,220→2,249 ms, photo 4,388→4,458 ms and negation 1,931→1,976 ms. That candidate was rejected. The gain above requires changing the model's native tool metadata as well.

### Phone follow-up for experiment 11

A fresh phone baseline with the catalog disabled completed two trials, then failed with a backend-unavailable error while the host was under heavy memory contention. Its trace and failure events were retained. No candidate phone timing was collected, so experiment 11 has no new physical-phone speed claim and the catalog remains disabled in production. The profiling hooks were removed, the normal APKs restored, and the deployed backend rebuilt without timing hooks. The API improvements above remain preliminary component evidence.

## Experiment 12: DeepSeek API with user-provided authentication

`scripts/benchmark-garageaid-deepseek.py` reads `DEEPSEEK_API_KEY` from the environment or private `backend/.env`, sends only the same synthetic Russian fixtures/red JPEG, and never executes app tools. The supplied key is stored privately with 0600 permissions and is not printed or committed. All provider API keys are removed from both Codex subprocess paths; the 37-test Rust run also passed with dummy provider secrets present in its parent environment.

Authenticated model discovery exposes `deepseek-flash` (DeepSeek-V4.1-Flash, text/image) and `deepseek-v4-pro` (text only). Pro photo trials are explicitly skipped, not counted as passes. Both use thinking disabled. Flash's image support is documented in the [official vision guide](https://api-docs.deepseek.com/guides/vision/).

The first fresh-HTTPS JSON-mode arithmetic smoke passed in 2,015 ms (first content delta 1,921 ms, uncached prompt). A three-repeat JSON-mode batch during heavy host memory pressure gave Flash text 9,103/8,753/1,699 ms, photo 24,141/5,525/4,317 ms and negation 8,323/1,456/1,435 ms. Flash passed 9/9 checks; Pro returned unparsable JSON on two of three arithmetic requests. These samples are retained but do not establish normal provider latency.

The next run used DeepSeek's [strict function-call mode](https://api-docs.deepseek.com/guides/tool_calls/), with only `garageaid_response` declared. Its arguments are the unchanged GarageAid answer/action schema; the function is an output channel and never executes code. The API validates the schema, and the fixture client validates the complete result and action arguments. Thinking remains disabled. HTTPS reuse retains no model conversation state: each request supplies only its explicit fixture payload/history.

| Flow | Flash samples (ms) | Flash median | Pro samples (ms) | Pro median |
|---|---|---:|---|---:|
| Text | 1,268 / 1,106 / 984 | **1,106 ms** | 1,487 / 1,217 / 1,524 | 1,487 ms |
| Photo decision + synthetic image answer | 1,781 / 1,968 / 1,871 | **1,871 ms** | Unsupported | — |
| Negated capture + arithmetic | 823 / 851 / 780 | **823 ms** | 1,572 / 1,416 / 1,464 | 1,464 ms |

All fifteen supported timed trials and fourteen additional video/history/isolation/search/deletion-preview/mechanical checks passed: Flash 16/16 and Pro 13/13. Three Pro photo trials were skipped. The representative median Flash photo flow spends 1,127 ms choosing capture and 744 ms answering the image. The median text result reached its first structured argument delta at 998 ms and completed at 1,106 ms. The first structured delta is not an audible answer. A separate strict-mode smoke measured 392 ms for fresh DNS/TCP/TLS setup; reused connections report zero setup time. Completion, stream-DONE and return timings were within a few milliseconds in this repeat, so no material stream-cleanup saving was established.

These are direct API component timings, excluding microphone endpointing/recognition, actual camera acquisition/save, phone/backend orchestration and TTS. They are not a physical-phone result or proof of the 500 ms goal. Codex remains the production provider. The existing Codex component measurements use its native harness and either the Rust orchestration or standalone app-server fixture, so cross-provider speed ratios are provisional until measured through the same backend/phone path. DeepSeek account use is not evidence of free API access.

```sh
python3 scripts/benchmark-garageaid-deepseek.py --models flash pro \
  --cases text photo negative --repeats 3 --reuse-connection --output-mode strict-tool
python3 scripts/benchmark-garageaid-deepseek.py --models flash pro \
  --cases video_start video_stop context isolation search delete mechanical \
  --repeats 1 --reuse-connection --output-mode strict-tool
```

## Experiment 13: Antigravity CLI after Google sign-in

Installed the official `agy` 1.5.25 Linux CLI, verified its archive checksum, and completed personal Google OAuth. Its authenticated `usage` and `models` commands succeeded. Access and refresh credentials remain in the CLI's private 0600 credential file, outside Git; the one-time code and token values are not included here. GarageAid's production provider is unchanged. This login is not a Gemini AI Studio API key or evidence of direct Gemini REST access.

The account advertises Gemini 4 Hydrogen at Low, Medium, High and XHigh effort. Tests used `gemini-4-hydrogen-low` with explicit Low effort and credit overages disabled. The initial structured-output arithmetic smoke passed in 9,048 ms, with two native model turns and 13,204 reported input tokens. Its strict permission mode produced no native actions. This was one initial sample, not a paired estimate of schema overhead.

The subsequent single-turn JSON run used GarageAid's unchanged answer/action schema in the prompt and validated the complete response locally. Every phase started in a fresh empty directory and a new CLI conversation. Explicit permission rules deny commands, file access, URLs and MCP; the CLI still advertises 60 native tools and supplies its coding instructions. Native tools were never invoked. This harness differs from the direct API clients and cannot establish a controlled cross-provider speed ratio.

| Text fixture | Samples | Median |
|---|---|---:|
| Arithmetic | 4,023 / 3,903 / 3,674 ms | **3,903 ms** |
| Negated capture + arithmetic | 8,747 / 3,975 / 4,089 ms | **4,089 ms** |

All six timed checks and seven further video-start/video-stop/context/isolation/search/deletion-preview/mechanical checks passed. The context fixture had a 13,963 ms outlier. At the median arithmetic sample, CLI initialization appeared at 1,773 ms, first JSON text at 3,410 ms, the validated result at 3,588 ms and process return at 3,903 ms. The CLI reported 1,799 ms internal duration and 11,026 input tokens. Its internal duration is not independently measured network/model time; the first JSON delta is not a substantive audible answer.

The [documented streamed CLI input](https://antigravity.google/docs/cli/headless/) accepts only text content blocks. This fixture therefore explicitly skips image trials; it does not establish that the underlying model lacks vision. The [official settings schema](https://antigravity.google/schemas/v1/settings.json) defines the permission rules and credit-overage switch used by the published runner. No phone recognition, real capture or TTS costs are included. These results do not support a production switch for speed, and the 500 ms speech-to-audio goal remains unmet.

```sh
python3 scripts/benchmark-garageaid-antigravity.py --cases text negative --repeats 3
python3 scripts/benchmark-garageaid-antigravity.py \
  --cases video_start video_stop context isolation search delete mechanical --repeats 1
# Optional native structured-output comparison:
python3 scripts/benchmark-garageaid-antigravity.py --mode schema --cases text --repeats 1
```

## Experiment 14: DeepSeek through the same backend orchestration

Add an opt-in `GARAGEAID_CONVERSATION_PROVIDER=deepseek` adapter using the tested Flash model and strict `garageaid_response` output function. It uses the existing application-owned history, authentication, tool executor, capture-result validation and cancellation guards. Requests disable thinking, reuse the backend's HTTPS pool, and have no native coding harness. Complete non-streaming responses are bounded and validated before any action is dispatched. Transport errors, redirects, truncated output and invalid envelopes fail without retries or provider fallback. `/v1/ask` retains Codex; the default conversational provider remains Codex.

The paired fixture runs both providers through the same release Rust backend, authenticated sessions/turns, SQLite and simulated device-result flow. Codex uses template cache routing with the optional model catalog disabled; DeepSeek uses its direct API. Every timed trial gets a newly selected dialog, the same Russian question and synthetic 64-pixel red JPEG. The runner alternates provider order across three repeats. The 1.5-second post-selection preparation allowance is excluded for both; DeepSeek's first HTTPS request remains in its first sample.

| Flow | Codex samples (ms) | Codex median | DeepSeek samples (ms) | DeepSeek median | Reduction |
|---|---|---:|---|---:|---:|
| Text | 3,165 / 2,446 / 2,116 | 2,446 | 1,102 / 848 / 746 | **848** | 65.3% |
| Photo decision + image answer | 3,921 / 4,450 / 4,682 | 4,450 | 1,956 / 1,725 / 1,847 | **1,847** | 58.5% |
| Negated capture + arithmetic | 1,819 / 2,050 / 3,133 | 2,050 | 809 / 832 / 943 | **832** | 59.4% |

All 26 results pass: eighteen timed trials plus video start/stop, dialog recall and new-dialog isolation for both providers. This is stronger evidence than the earlier comparisons of unlike CLI/API clients, but still a small sample and not a tail-latency guarantee. These times include Rust orchestration and the simulated device round trips, while excluding microphone recognition, actual capture and TTS.

```sh
cargo build --locked --release --manifest-path backend/Cargo.toml
python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template deepseek --repeats 3
```

Provider selection and credentials remain deployment settings. Configuration exposes the effective provider/model and preserves incompatible saved overrides as inactive for rollback. Applying an older proposal revalidates it against the current provider policy. Rust tests cover selected-history isolation, authenticated photo result handling, unavailable capture capabilities, rejection of invented deletion confirmation, cancelled/deduplicated turns, timeout, oversized/truncated/invalid responses, upstream failure without retries, and incompatible configuration proposals after a provider change. Cancelling a request does not guarantee cancellation of provider-side computation or billing.

### Physical phone and excluded costs

The Samsung RFCR10YX6KV completed three real acoustic text and three photo trials per provider with the same temporary profiling APK, shared microphone, Vosk, CameraX, backend and Android TTS. Two initial Codex attempts failed local transcription because fixture speech was routed to Bluetooth. Cached traces from an earlier run were rejected by comparing their timestamps with the new events. With Bluetooth temporarily disabled, the unchanged test passed for all three variants below. This is a block-per-variant comparison; serving and acoustic conditions can vary.

| Provider/profile | Text samples (ms) | Text median | Photo samples (ms) | Photo median |
|---|---|---:|---|---:|
| Codex template, bundled catalog | 4,740 / 4,690 / 3,880 | **4,690** | 7,560 / 8,080 / 7,860 | **7,860** |
| DeepSeek Flash | 5,001 / 2,750 / 2,800 | **2,800** | 5,130 / 5,290 / 5,269 | **5,269** |
| Codex template, app-tools catalog | 4,651 / 7,920 / 3,931 | **4,651** | 7,478 / 7,560 / 7,140 | **7,478** |

DeepSeek reduces the measured medians by 40.3% for text and 33.0% for photos. Its first text trial is slower than the Codex median and is retained; these samples do not establish a cold-start or tail guarantee. The app-tools catalog has essentially unchanged text latency, a small photo improvement and a slower text outlier. It remains optional and disabled after testing rather than becoming the production profile.

The representative median DeepSeek photo trial totals **5.269 s**:

| Stage | Time |
|---|---:|
| Speech end → silence endpoint | 1.413 s |
| Finish local transcription | 0.131 s |
| Prepare phone request | 0.040 s |
| Capture decision round trip | 1.175 s |
| Open capture source | 0.060 s |
| Capture and save | 0.756 s |
| Close capture, prepare attachment/receipt | 0.014 s |
| Image answer round trip | 1.243 s |
| Save response | 0.010 s |
| TTS request → first audible sound | 0.424 s |
| Remaining dispatch gaps | 0.004 s |

**2.852 s is outside the two provider round trips**, and another **7.276 s** of answer playback/listening resumption follows the first sound. The provider round trips include backend/network overhead, so they are not pure model execution time. The median text trial spends 1.111 s in its backend round trip and **1.689 s outside it**, with another 1.111 s of playback/resumption excluded. Even removing model latency alone would not achieve the 500 ms end-to-end target.


## Experiment 15: selectable providers and model quality limits

Keep Codex as the default while allowing deployment configuration to select DeepSeek Flash/Pro, Gemini Interactions API, or the existing Claude CLI login. `GARAGEAID_DEEPSEEK_MODEL`, `GARAGEAID_GEMINI_MODEL`, and `GARAGEAID_CLAUDE_MODEL` select the model for that provider; the permitted per-user overrides are provider-specific. All paths use the same authenticated sessions, bounded SQL history, capture-result checks, confirmation requirements and cancellation guards. The Gemini and Claude adapters share the bounded response/envelope validator with DeepSeek. They do not fall back to Codex or another API account.

DeepSeek Pro is text-only. The backend masks model-requested photo capture, rejects explicit images/video frames before a Pro API call, and explains the missing capability. Local capture remains available. Pro can request video controls because those commands return recording status rather than analyzed frames.

Gemini uses the [Interactions API](https://aistudio.google.com/api-reference/interactions-api/create-interaction), `store:false`, the current API revision, explicit structured output and Minimal effort for Flash Lite/3.6 Flash (Low for the other selected model names). A separate Gemini API key is still absent; request-contract, image flow, history/isolation, cancellation and failure tests use an HTTP fixture. The consumer Antigravity login is not used as an API key. No live Gemini API speed result is claimed. A separate primary-agent CLI experiment reduced its prompt to 3,601 reported input tokens and took 3.793 s for one arithmetic answer, but still advertised 60 native tools. Two synthetic image @-mention probes explicitly could not see the staged JPEG. That CLI remains available to the benchmark script; it is not a verified multimodal backend provider.

Claude starts one fresh local CLI per model step at Low effort, using the existing login. Its native tools, MCP, hooks, user settings, slash commands and native session persistence are disabled. It accepts explicit JPEGs over stdin and only returns a validated successful terminal result. Cancellation/timeout kills its process group, including descendants. Startup and any internal CLI retries remain inside GarageAid's existing deadlines. This establishes a selectable provider; it does not yet remove its per-step process startup cost.

The initial live Rust model-selection suite retained 22 passing results, one Pro video-start HTTP 502, and three explicit Pro image skips. A separate Claude run passed text (2.548 s), simulated photo (5.351 s), negated capture (1.980 s), video stop and both history checks, but rejected one video-start request with HTTP 400. Later targeted video-start repeats passed for both providers. These repeats do not erase the original failures.

Categorical diagnostics then identified Pro responses with non-object JSON inside the encoded arguments and, in another case, an invalid envelope. Logs contain fixed error categories, not model content, authentication headers or upstream bodies. A stricter argument pattern and a separate schema branch with an exact empty-argument enum were tested. Each still retained a Pro video-start failure. Both experimental schemas were removed; Rust's validation was preserved. A later full forced-function suite retained 13/13 passing Flash checks, 13/13 Claude checks, but only 3/10 passing Pro checks (plus three image skips). Its failures are retained rather than excluded from timing summaries. The benchmark now records failed quality cases and continues the suite instead of losing the remaining cases to an uncaught exception.

Pro now explicitly uses `response_format:json_object`, without native output functions, and includes examples of the unchanged GarageAid envelope. This is the selected protocol for Pro, not a retry or provider fallback. Complete one-choice, non-truncated output still passes the same local field/type/tool/argument-object validation before the authenticated executor sees it. The new live suite passes all ten supported checks, with three explicit image skips: text samples 1.781/1.319/1.366 s (median 1.366 s), negated capture 1.589/1.167/0.902 s (median 1.167 s), both video controls, context and new-dialog isolation. These small samples do not establish a tail guarantee.

The latest complete Flash strict-function run passes 13/13 checks: text 0.859/0.888/0.837 s (median 0.859 s), simulated photo 1.987/1.662/1.951 s (median 1.951 s), negated capture 0.654/0.816/0.755 s (median 0.755 s), video controls and history/isolation. Claude 2.1.336 with Haiku 5.5 also passes 13/13 in that run: text 2.328/1.830/2.560 s (median 2.328 s), photo 4.923/5.221/5.414 s (median 5.221 s), negated capture 2.045/2.041/1.817 s (median 2.041 s). Each trial starts a new dialog; order alternates, no preparation allowance is excluded, and capture receipts are synthetic. They include backend/orchestration but exclude phone endpointing, actual camera, and TTS. Only successful samples contribute timings; failures are counted separately above.

The extended parameter-bearing tool run passes all 21 checks across Flash, Pro JSON and Claude, including session search and an exact deletion preview. No deletion confirmation is sent or executed.

An isolated Codex template regression smoke passes arithmetic, model-selected photo and negated capture. Its individual timings (3.913/4.502/1.845 s) are smoke results, not a new controlled speed comparison.

```sh
python3 scripts/benchmark-garageaid-transports.py \
  --transports deepseek-flash deepseek-pro claude-haiku --repeats 3 --warmup-delay 0
python3 scripts/benchmark-garageaid-transports.py \
  --transports deepseek-flash deepseek-pro claude-haiku \
  --repeats 1 --cases text --extended-quality --warmup-delay 0
# Once GEMINI_API_KEY is configured:
python3 scripts/benchmark-garageaid-transports.py \
  --transports gemini-lite gemini-flash --repeats 3 --warmup-delay 0
```

The default production provider remains Codex. Configuration/credentials and configured APKs stay private. The replacement Xiaomi is visible to ADB, but its main APK installation is blocked by `INSTALL_FAILED_USER_RESTRICTED`; only the test package is installed. A debug test-server override permits a future USB loopback check without requiring Tailscale first. No replacement-phone latency, audio, camera or recording result has been established.

## Experiment 16: local semantic turn completion

The [Smart Turn 3.2 model](https://github.com/pipecat-ai/smart-turn) supports Russian and analyzes audio rather than the transcript. Test its CPU ONNX classifier as a possible replacement for the fixed silence wait, without changing GarageAid's endpointing or sending any audio to an API.

Use the 8,679,182-byte CPU checkpoint at Hugging Face revision `f766f81d3cfdf7737ac64aad813d91bbfd56bf93`, SHA-256 `2bb026316b14a660486a75b1733cd3fbab8c2fd0314dc9af7be49f8cca967e4f`. The reviewed [Pipecat Whisper feature helper](https://github.com/pipecat-ai/pipecat/blob/3b2dccd843c65d1632631ceac248a5128fb32242/src/pipecat/audio/turn/smart_turn/_whisper_features.py) is pinned to SHA-256 `139b047d10dee42ad5b4894489012e515a882d8f5e2bffe8ad27b30728fc9968`. The runner rejects other weights/helper bytes before loading them.

Seven synthetic Russian cases use local Piper Irina speech with both noise scales zero and length scale one. Speech is resampled to 16 kHz, measured at several silence intervals, then padded at the beginning/truncated to the latest eight seconds as in the reference implementation. ONNX runs with one intra-op and one inter-op thread. The 47 feature-plus-inference probes have a 21.045 ms median; model initialization takes 17.672 ms. TTS synthesis/model download/startup and the entire Android path are excluded. These are host measurements, not phone inference timings.

At 300 ms of silence, the completion probabilities are:

| Synthetic boundary | Intended continuation | Probability of completion |
|---|---|---:|
| Arithmetic question ends | None | 0.9801 |
| «Если у меня генератор» | Incomplete clause | 0.9875 |
| «Найди разговор про» | Missing search subject | 0.3564 |
| First look sentence ends | Second question after 600 ms | 0.9875 |
| Photo command ends | «Нет, не надо» after 700 ms | 0.0232 |
| Video command ends | «Нет, не надо» after 900 ms | 0.9740 |
| «Не фотографируй» ends | Arithmetic question after 700 ms | 0.9777 |

A 0.5 or 0.9 threshold cuts off the video cancellation and other continuations. A threshold above the normal question's score cannot separate it from the unfinished clause with the higher score. The detector is rejected for production endpointing. This small synthetic probe cannot characterize general Russian accuracy, but its failures are sufficient to reject using it to authorize early actions in GarageAid. The existing silence wait remains in place and the 500 ms end-to-end goal remains unmet.

With local copies of the pinned model/helper and the Irina voice/config, reproduce without a phone or cloud API:

```sh
# Isolated environment: numpy 2.5.5, onnxruntime 1.32.0, piper-tts 1.9.0.
OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 python scripts/benchmark-garageaid-turn-detector.py \
  --model /path/to/smart-turn-v3.2-cpu.onnx \
  --features /path/to/_whisper_features.py \
  --voice /path/to/ru_RU-irina-medium.onnx
```

The [model files](https://huggingface.co/pipecat-ai/smart-turn-v3/tree/f766f81d3cfdf7737ac64aad813d91bbfd56bf93) and [Piper voice card](https://huggingface.co/rhasspy/piper-voices/blob/main/ru/ru_RU/irina/medium/MODEL_CARD) describe their sources. Voice weights, generated audio and downloaded code are not bundled with GarageAid or committed.

## Experiment 17: separate Claude startup, output protocol and shutdown

The reproducible `benchmark-garageaid-claude-fresh.py` compares schema output with prompt-constrained JSON and a fresh empty process prepared 1.5 seconds before input. Every model step has its own private process; none retains another step's native history. All 64 synthetic action/answer fixtures pass, including photo, negation, video controls, history/isolation, search and deletion preview. No actual capture or deletion executes. These are existing Claude-login measurements, not free Anthropic API access.

Three-repeat response medians, including successful CLI exit, are:

| Fresh process / protocol | Text | Photo (two model steps) | Negated capture |
|---|---:|---:|---:|
| Cold / schema | 2.044 s | 5.573 s | 2.394 s |
| Cold / JSON | 1.907 s | 4.974 s | 1.640 s |
| Prepared / schema | 1.588 s | 5.506 s | 1.540 s |
| Prepared / JSON | 1.322 s | 3.193 s | 1.403 s |

Prepared rows exclude 1.5 seconds per model step: full trial wall medians for prepared JSON are 2.822 s text and 6.195 s photo. The result file records both quantities. Cold JSON photo retains a 20.549 s sample; prepared schema photo retains 21.235 s and video start 18.239 s. Small passing samples do not establish reliable tails or authorize weakening action validation. Production keeps schema output and fresh process startup; no preparation allowance or native history is hidden in the following comparison.

Across all 76 model steps, the median delay from a complete terminal result to process exit is 580.5 ms. Remove that delay by validating the successful terminal result, terminating its single-use process group, draining already-written stdout and reaping the child. The complete stream still must validate: malformed trailing output, duplicate results, partial output and excess bytes fail. A nonzero exit is accepted only for the deliberately stopped process receiving SIGKILL after its validated result; other failures remain errors. Cancellation still discards unfinished output and kills descendants.

Compare the saved running binary from commit `9301659` with this change through actual isolated Rust backends, alternating order and creating a fresh dialog for each timed trial:

| Fixture | Previous samples (ms) | Candidate samples (ms) | Previous median | Candidate median |
|---|---|---|---:|---:|
| Text | 2,098 / 1,791 / 1,917 | 2,079 / 1,329 / 1,586 | 1.917 s | **1.586 s** |
| Photo | 5,567 / 4,888 / 5,440 | 4,465 / 4,025 / 4,214 | 5.440 s | **4.214 s** |
| Negated capture | 1,979 / 1,855 / 2,086 | 1,475 / 1,398 / 1,441 | 1.979 s | **1.441 s** |

All 30 paired Rust API checks pass, including each variant's model video start/stop, selected-history recall, new-dialog isolation, parameter-bearing session search and deletion preview. No deletion confirmation executes. These preliminary medians improve by 17%, 23% and 27%. The first text pair is almost unchanged, so the result is not a uniform per-request guarantee. The timings include backend HTTP/orchestration and complete validated model steps, without prestarting Claude, but exclude phone silence endpointing, recognition, real camera acquisition/save, phone transport and first audible TTS. The current 1.2-second silence endpoint alone exceeds the 500 ms end-to-end goal. Codex remains the production provider, and this change improves the selectable Claude path only.

Retained artifacts: `artifacts/bob-claude-fresh-isolated.jsonl` and `artifacts/bob-claude-terminal-comparison.jsonl`. Reproduce with a saved previous release binary and the newly built candidate:

```sh
python3 scripts/benchmark-garageaid-claude-fresh.py --repeats 3 --extended
python3 scripts/benchmark-garageaid-transports.py --transports claude-haiku \
  --baseline-binary /path/to/previous/garageaid-backend \
  --repeats 3 --warmup-delay 0 --extended-quality
```

## Experiment 18: shorter DeepSeek function results

DeepSeek supports client-executed [strict function calls](https://api-docs.deepseek.com/guides/tool_calls/) in non-thinking mode. Compare the current forced `garageaid_response(answer,tool,arguments)` with native app functions and with two smaller output functions. Every variant sends explicit bounded fixture context, uses pooled non-streaming HTTPS, disables thinking and executes no real app action.

The first native-tool prototype passes 29/32 fixtures. It includes one wrong color answer, a baseline deletion request that incorrectly asks to close the dialog, and a native deletion-preview response rejected because the prototype disallowed text beside a tool call. Correct that native parser rule and add a strict `garageaid_answer` variant: the second run passes 47/48, retaining a wrong white answer for the red image. The full-native plain-text variant passes its 16 checks in that run, but the earlier wrong-color result remains evidence against a broad quality claim. Neither full-native variant is shipped.

Splitting output into `garageaid_answer(answer)` and `garageaid_action(tool,arguments)` retains strict typed results and reduces generated fields. Both variants pass all 32 core fixtures (16 each). Direct API medians improve 0.848→0.612 s text, 1.739→1.557 s photo and 0.811→0.721 s negation. Reported text completion tokens fall from 71 to 40; photo totals fall from 149–152 to 97. These samples motivate the implementation; they do not establish a universal speedup.

Additional blind JPEG checks reveal important visual limits. Across five solid colors and three repeats, baseline passes 8/15 and split 10/15. Several black/white images produce appropriate uncertainty about a blank image, but others produce definitely wrong colors. Repeat with an explicit central colored square against a gray background: both protocols pass all 30 checks, 15 each. No expected color appears in the question, metadata or tool result. These synthetic results neither prove workshop vision accuracy nor show that changing the protocol fixes hallucination. Original failures are retained.

`GARAGEAID_DEEPSEEK_OUTPUT=split` is therefore opt-in for Flash; `envelope` remains the default and explicit rollback. Pro keeps its separate JSON mode. The split adapter requires exactly one complete strict call with no outside text, maps it to GarageAid's existing envelope and applies the same bounded validator and authenticated executor. It preserves every app action from the common tool enumeration. Unknown/extra/duplicate fields, invalid encoded arguments, unknown tools, partial output, multiple calls, refusals and excess response bytes fail without retries or protocol/provider fallback. No capture is performed before the model asks for it.

The paired comparison of actual isolated Rust backends uses the saved `e5d614c` binary and the split candidate, alternating order with a fresh dialog for each timed case. All 30 checks pass, including video start/stop, selected history, new-dialog isolation, parameter-bearing search and deletion preview for each binary; no deletion confirmation executes.

| Fixture | Envelope samples (ms) | Split samples (ms) | Envelope median | Split median |
|---|---|---|---:|---:|
| Text | 874 / 809 / 705 | 724 / 677 / 865 | 0.809 s | **0.724 s** |
| Photo | 1,659 / 1,745 / 1,806 | 1,594 / 1,586 / 1,530 | 1.745 s | **1.586 s** |
| Negated capture | 729 / 837 / 752 | 724 / 716 / 649 | 0.752 s | **0.716 s** |

These preliminary medians improve by 11%, 9% and 5%. The final text candidate is slower than its paired baseline. No preparation is excluded, but microphone endpointing/recognition, real camera acquisition/save, phone transport and TTS are outside these backend timings. The 500 ms end-to-end goal remains unmet. Codex remains the configured production provider, and no replacement-phone performance result is claimed.

Artifacts: `garageaid-deepseek-native-tools.jsonl` (first prototype), `garageaid-deepseek-native-tools-v2.jsonl`, `garageaid-deepseek-split-tools.jsonl` (core plus solid colors), `garageaid-deepseek-split-vision-objects.jsonl`, and `garageaid-deepseek-split-rust-comparison.jsonl`, under `artifacts/`. The prototype's initial mixed-text rejection can be reproduced with `--reject-mixed-native`; the corrected behavior is the default.

```sh
python3 scripts/benchmark-garageaid-native-tools.py --repeats 3
python3 scripts/benchmark-garageaid-native-tools.py --variants envelope split \
  --repeats 3 --vision-checks --vision-pattern solid
python3 scripts/benchmark-garageaid-native-tools.py --variants envelope split \
  --repeats 3 --vision-only --vision-pattern object
GARAGEAID_DEEPSEEK_OUTPUT=split python3 scripts/benchmark-garageaid-transports.py \
  --transports deepseek-flash --baseline-binary /path/to/e5d614c/garageaid-backend \
  --repeats 3 --warmup-delay 0 --extended-quality
```

The image probes require Pillow. Requests use the configured DeepSeek account allowance; they are not evidence of free access. The camera audit found no deliberate warm-up sleep: the service polls first-frame readiness every 100 ms while CameraX starts. A real camera improvement needs the new phone's installation permission; no camera-source change is shipped from this audit.

## Experiment 19: verify upstream transport and prepare empty threads

GarageAid already uses an upstream Responses WebSocket with the built-in OpenAI provider in Codex 0.171.0. The old `responses_websockets` feature flags are removed. The documented [`supports_websockets` provider capability](https://learn.chatgpt.com/docs/config-file/config-reference) controls the current transport. Setting `model_providers.openai.supports_websockets=false` passed one CLI configuration command but did **not** disable the actual connection; the initial probe using that override was discarded. Do not infer the protocol from accepted flags or from the app-to-backend WebSocket.

The reproducible `benchmark-garageaid-upstream.py` uses identical custom OpenAI providers differing only in this capability. Its unauthenticated loopback Responses fixture observes actual WebSocket handshakes/frames, SSE requests and deliberate WebSocket rejection/fallback. The wrapper records only fixed connection/fallback event names and timestamps. No headers, request bodies or raw Codex stderr are retained. A matched live comparison through isolated Rust backends passes all 32 checks with every transport label verified and no fallback. Both variants use the same custom provider ID and empty-template routing; this is not a comparison of different models or a guarantee about built-in provider cache behavior.

| Backend fixture | WebSocket samples (ms) | HTTP samples (ms) | WebSocket median | HTTP median |
|---|---|---|---:|---:|
| Text | 4,252 / 2,491 / 2,058 | 2,788 / 2,868 / 2,552 | **2.491 s** | 2.788 s |
| Photo | 5,071 / 4,737 / 4,584 | 5,193 / 5,840 / 5,620 | **4.737 s** | 5.620 s |
| Negated capture | 2,549 / 2,137 / 2,229 | 2,201 / 2,359 / 3,054 | **2.229 s** | 2.359 s |

Keep WebSocket. The first WebSocket text sample is slower, but instance initialization overlaps that sample and the single pair cannot establish a cold-start transport policy. The separate public-script smoke also passes both transport checks; its one sample per variant is not used in these medians.

The wire fixture also reveals a separate connection per fresh model thread. Creating an empty thread before input opens that connection and sends `generate:false` with no previous response ID; `generate:true` arrives only after the actual question. The [official WebSocket guide](https://developers.openai.com/api/docs/guides/websocket-mode) describes this optional request-state warmup. The local witness uses the installed CLI and real Rust backend rather than assuming that starting a process prepares a request. No output is generated during preparation, but these tests do not establish that upstream preparation has no quota/account cost.

A direct protocol prototype compares fresh-thread creation at input time with creating a unique empty thread and waiting 1.5 seconds before input. It passes all 30 model fixtures. Both variants use persistent app-server processes, unique private working directories, immutable empty metadata and explicit application-owned context. Neither reuses a thread containing model turns.

| Direct protocol fixture | Cold median | Prepared response median | Excluded preparation median | Prepared full-wall median |
|---|---:|---:|---:|---:|
| Text | 2.011 s | 1.189 s | 1.506 s | 2.695 s |
| Photo, two steps | 3.957 s | 3.307 s | 3.010 s | 6.316 s |
| Negated capture | 2.001 s | 1.549 s | 1.507 s | 3.472 s |

Each photo step in that prototype receives its own preparation allowance, so its response total cannot be treated as a phone result. Full wall time is worse when no preceding activity overlaps preparation. The first prototype samples overlap a separate two-request transport smoke; the later Rust measurements below run without another live benchmark. The public prepared-script smoke passes after packaging the prototype.

`GARAGEAID_CODEX_PREPARE_THREAD=true` adds a single optional empty thread to the actual persistent runtime. Startup/wake can prepare it while the user speaks; completing a model step can prepare the next while the device captures or plays speech. Preparation receives only static instructions, model and sandbox settings. A thread is consumed once, has a unique private working directory, and expires after 30 seconds without automatic replenishment. Expired or differently configured model preparation is unsubscribed before user input. Failed preparation, cleanup, cancellation or protocol validation retires the runtime. The five-second background deadline remains; no 1.5-second sleep is added to production. `false` is the default and rollback. Existing bounded schema validation, authenticated tools, confirmations, cancellation and deduplication remain in force.

Compare the saved `8911a20` binary with the prepared candidate through actual isolated Rust APIs, alternating order, creating a new dialog for each timed case. Both receive the same explicit 1.5-second window after selection, representing speech after wake and excluded from the table. That window is 1.5 seconds per trial, not per model step; the backend adds no artificial camera or preparation delay. All 30 checks pass, including each variant's model video start/stop, selected history, new-dialog isolation, parameter-bearing search and deletion preview. No deletion confirmation executes.

| Actual Rust fixture | Previous samples (ms) | Prepared samples (ms) | Previous median | Prepared median |
|---|---|---|---:|---:|
| Text | 2,888 / 3,148 / 2,023 | 1,112 / 1,197 / 1,290 | 2.888 s | **1.197 s** |
| Photo | 3,910 / 3,749 / 6,149 | 6,144 / 3,947 / 4,483 | **3.910 s** | 4.483 s |
| Negated capture | 1,676 / 1,628 / 1,646 | 1,254 / 1,195 / 1,309 | 1.646 s | **1.254 s** |

Text and negation improve by 59% and 24%; photo regresses by 15% in this batch. Retain that regression and run five more paired photo trials under the same conditions. All ten pass: baseline samples are 6,859 / 4,621 / 4,167 / 4,681 / 4,303 ms; prepared samples are 3,655 / 3,515 / 4,070 / 3,359 / 3,644 ms. Follow-up medians are **4.621→3.644 s**, a 21% improvement. These small samples support the optional experiment, with a clearer text benefit and inconsistent photo tails; they do not prove a uniform photo improvement.

Rust timings include backend HTTP, orchestration, validated model steps and synthetic device tool results. They exclude the stated selection/speech window, actual microphone endpointing/transcription, camera acquisition/save, phone transport and first audible TTS. No replacement-phone timing is available: Xiaomi still rejects the main APK. The existing 1.2-second silence endpoint alone exceeds the 500 ms end-to-end goal, which remains unmet. Provider selection, Terra/none/Fast, dialogs and capture permissions are unchanged.

Retained artifacts under `artifacts/`: `garageaid-codex-upstream-comparison.jsonl`, `garageaid-upstream-wire-public-verification.jsonl`, `garageaid-codex-upstream-public-smoke.jsonl`, `garageaid-prepared-thread-comparison.jsonl`, `garageaid-prepared-public-smoke.jsonl`, `garageaid-prepared-wire-fixture.jsonl`, `garageaid-prepared-rust-comparison.jsonl`, and `garageaid-prepared-rust-photo-followup.jsonl`. They contain synthetic fixtures only.

```sh
# No model API calls: actual CLI/backend against loopback Responses fixtures.
python3 scripts/benchmark-garageaid-upstream.py
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-upstream.py
# Existing Codex account allowance, not free API access.
python3 scripts/benchmark-garageaid-upstream.py --live --repeats 3
python3 scripts/benchmark-garageaid-prepared.py --live --repeats 3
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template --baseline-binary /path/to/8911a20/garageaid-backend \
  --repeats 3 --warmup-delay 1.5 --extended-quality
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template --baseline-binary /path/to/8911a20/garageaid-backend \
  --repeats 5 --warmup-delay 1.5 --cases photo --skip-quality
```


## Experiment 20: smaller models through the direct OpenAI API

Test the existing API account independently of the Codex login. These requests use API billing/allowance, not free access. The [Responses function interface](https://developers.openai.com/api/docs/guides/function-calling#strict-mode) supports typed strict app functions; [GPT-5.4 mini](https://developers.openai.com/api/docs/models/gpt-5.4-mini) accepts images and reasoning effort `none`. The [Fast guide](https://developers.openai.com/api/docs/guides/fast-mode) documents `service_tier:fast`; tested responses report `priority`. Fast can cost more, and a request is not proof of the delivered tier. The initial separate Standard/Fast batches do not establish a tier speedup.

Compare GPT-5.4 Nano, GPT-4.1 Mini and GPT-5.4 Mini before implementing a provider. The first strict JSON-envelope prototype passes only 13/16, 8/16 and 12/16 cases respectively: wrong image colors, invalid encoded arguments and multiple assistant messages remain failures. An initial GPT-4.1 SSE parser rejected `[DONE]` after a completed response; correcting that parser passes its compatibility smoke but does not remove the later model failures. Forcing one strict envelope function improves Nano to 14/16 and Mini to 16/16; Nano still misses photo capture and deletion preview. Do not select Nano solely on model size or a short answer's speed.

Mini's envelope still fails a parameter-bearing search through the real Rust API (HTTP 400), and a repeated diagnostic reproduces it once in five searches. Use typed native functions instead of encoding app arguments as a JSON string. `garageaid_answer(answer)` handles ordinary replies; every common app tool has a corresponding strict function with explicit parameters. Rust maps exactly one complete call into the existing envelope, validates names/types/bounds/duplicate keys, then uses the authenticated executor. No model action bypasses ownership, confirmation, selection, cancellation or deduplication checks. Unavailable capture functions are omitted; unknown, partial, refused, mixed and multiple-call responses fail without retries or fallback.

The direct native prototype passes 16/16 core cases and 24/24 extended cases. The latter include 15 blind color checks (five central colored squares on gray, three repeats each) and nine negation/correction/quoted-command/unrelated/capability cases. Expected colors appear only in the validator. Earlier envelope checks of the original solid red image also pass three repeats. These small synthetic checks are not workshop vision or speech-recognition accuracy measurements. A direct warm text sample reaches 419 ms, but this is neither the Rust-backend median nor phone latency.

Actual backend tests reveal two application-context defects. After video stop, the next step still advertises recording and stop permission, causing repeated stops. The benchmark also advertises start/photo while recording, unlike the phone. Update recording state from authenticated tool receipts, revoke impossible/completed capabilities without granting new ones, and fix the fixture. The backend now supplies selected-dialog metadata from its authenticated store rather than trusting or requiring client metadata. A stricter isolation check rejects searching other dialogs to answer ordinary recall; an earlier native batch's recorded isolation pass is reclassified as a failure on that criterion. The original raw rows remain unchanged. The intermediate context batch still restarts video and remains a failed batch.

The final comparison alternates prepared Codex and native Mini/Fast through isolated Rust backends. Both get a 1.5-second selection window before each timed trial; this window is excluded below and no delay is added to production. All 32 results pass: 18 timed trials, two memory-setup checks and 12 video/history/isolation/search/deletion-preview checks. No deletion confirmation executes.

| Actual Rust fixture | Prepared Codex samples (ms) | Mini/Fast samples (ms) | Codex median | Mini median |
|---|---|---|---:|---:|
| Text | 3,168 / 1,268 / 1,424 | 724 / 466 / 684 | 1.424 s | **0.684 s** |
| Photo, two model steps | 3,752 / 3,658 / 3,470 | 1,307 / 1,180 / 1,063 | 3.658 s | **1.180 s** |
| Negated capture | 1,297 / 1,478 / 1,823 | 542 / 522 / 522 | 1.478 s | **0.522 s** |

Preliminary medians improve by 52%, 68% and 65%. These timings include backend HTTP/orchestration, complete validated model results and synthetic device receipts. They exclude the stated 1.5-second window, microphone endpointing/transcription, real camera acquisition/save, phone transport and TTS. The existing 1.2-second silence endpoint alone exceeds the 500 ms end-to-end goal, which remains unmet. A final capability tightening also revokes photo while recording; the final-source focused quality rerun passes 14/14 across both providers. Five repeated Mini search/preview sequences pass 10/10; one search needs two calls and its extra cost is retained. No claim of exact end-to-end or uniform per-request improvement follows.

`GARAGEAID_CONVERSATION_PROVIDER=openai` selects the optional new provider, with `GARAGEAID_OPENAI_MODEL=gpt-5.4-mini`, `GARAGEAID_OPENAI_SERVICE_TIER=fast` (or `default`) and private `OPENAI_API_KEY`. Requests use pooled non-streaming HTTPS, `store:false`, explicit bounded application history and selected images, without CLI startup or remote conversation continuation. GPT-5/6 combinations must support effort `none` or fail. Codex remains the configured/default provider; other providers remain selectable. Cancellation discards unfinished responses but cannot promise to stop provider computation/billing.

Retained synthetic evidence under `artifacts/`: `garageaid-direct-openai-comparison.jsonl`, `garageaid-direct-openai-functions.jsonl`, `garageaid-direct-openai-mini-fast.jsonl`, `garageaid-direct-openai-mini-solid.jsonl`, `garageaid-direct-openai-mini-extended.jsonl`, `garageaid-direct-openai-rust-comparison.jsonl`, `garageaid-direct-openai-rust-search-diagnostic.jsonl`, `garageaid-direct-openai-native.jsonl`, `garageaid-direct-openai-native-extended.jsonl`, `garageaid-direct-openai-native-rust-comparison.jsonl`, `garageaid-direct-openai-context-rust-comparison.jsonl`, `garageaid-direct-openai-final-rust-comparison.jsonl`, `garageaid-direct-openai-final-quality.jsonl` and `garageaid-direct-openai-final-search-diagnostic.jsonl`. Raw prototype protocols/patterns differ as described above; compare only matching fixtures.

```sh
# Explicit opt-in: uses API account allowance; never prints the key.
python3 scripts/benchmark-garageaid-openai.py --live --object --repeats 3
python3 scripts/benchmark-garageaid-openai.py --live --extended-only
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template openai-mini --repeats 3 \
  --warmup-delay 1.5 --extended-quality
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template openai-mini --quality-only \
  --warmup-delay 1.5 --extended-quality
```

## Experiment 21: native Realtime audio and turn detection

Test a separate host prototype using the authenticated [Realtime WebSocket interface](https://developers.openai.com/api/docs/guides/realtime), native Russian input/output audio and GarageAid's common app-tool definitions. Requests use API billing/allowance, not the Codex login or free access. No app action executes, and no real microphone, camera or personal audio is used. Production remains on Codex; this experiment adds no Android Realtime implementation.

The [VAD interface](https://developers.openai.com/api/docs/guides/realtime-vad) supports silence-based and semantic turn detection. Each trial opens a fresh session, streams synthetic PCM16/24 kHz in 20 ms chunks, and observes function requests without executing them. Realtime 2.1 Mini uses minimal reasoning and Marin output. A pass requires a complete correct final answer, no completed function request, and no returned audible response before the full input ends. Cancelled transcript fragments without audio are not audible responses. This is a small synthetic check, not workshop accuracy or production action validation.

An initial six-sample comparison passes all text fixtures. With 200 ms server silence, first non-silent audio arrives 810 ms after speech for 2.1 Mini, 984 ms for 2.1 and 645 ms for older Realtime Mini. Semantic-high samples are 1,187 / 1,444 / 1,228 ms respectively. Single samples do not establish a model ranking.

Short silence interrupts corrections. Across two models and three paused correction/negation fixtures, semantic-high passes 6/6, while server-200 passes only 2/6. Failures include complete photo/video-start function requests before a later cancellation and a spoken photo promise 5,095 ms before the complete utterance ends. No capture executes. The prototype recorded 9/12 passes; stricter auditing corrects that to **8/12**. A separate initial smoke's false failure came from accepting `audio` but not GA `output_audio` content. Raw rows and explicit revised verdicts are retained.

Calibration with 2.1 Mini passes 12/12 text/correction/negation cases across manual commit, server-1200 and semantic-medium. Two unfinished-clause fixtures pass with semantic-high and medium, at 1,319 and 1,536 ms after input ends. These samples do not erase the short-silence failures. Early prototypes sent a chunk at the start of its 20 ms interval; the public runner instead waits until simulated capture makes the complete chunk available. Final timings below use corrected pacing, with measured sender lag of 1–2 ms.

Nine final text trials alternate VAD order over three repeats. Each has the same 3,180 ms input (including 200 ms leading silence), a fresh session and a one-word answer. The metric is host receipt of the first returned 20 ms audio window above RMS 0.006; it excludes phone playback.

| Turn endpoint | First audio after input, samples (ms) | Median | Detection/commit acknowledgment (ms) | Response-created to audio (ms) |
|---|---|---:|---|---|
| Manual, known synthetic end | 564 / 600 / 432 | 564 ms | 83 / 77 / 80 | 470 / 502 / 341 |
| Server silence, 1,200 ms | 1,691 / 1,719 / 1,837 | 1,719 ms | 1,366 / 1,382 / 1,381 | 313 / 337 / 448 |
| Semantic, high eagerness | 1,816 / 1,281 / 1,388 | 1,388 ms | 903 / 899 / 907 | 909 / 378 / 474 |

Manual mode receives an oracle end signal and excludes real endpointing. Its 432 ms sample does **not** meet the speech-to-answer goal. Automatic modes exceed 500 ms in every final text sample. Semantic-high's median is about 19% below server-1200 here, but it also has a slower sample and no physical-phone validation.

Excluded setup is measured. Connection plus configuration takes 1,146 / 488 / 563 ms for manual, 1,028 / 465 / 473 ms for server-1200, and 976 / 417 / 377 ms for semantic-high. These are cumulative setup intervals; connection time is already included. Counting setup and the question, wall-time medians to first audio are 4,268 / 5,490 / 4,945 ms respectively. Offline fixture preparation adds 148 ms to load the voice and 115 ms to synthesize the text once. A persistent socket might amortize connection setup, but that is untested. Android capture, transport, scheduling/playback and real tool round trips are also absent.

Keep the existing production endpoint and provider. This prototype neither establishes sub-500 ms performance nor validates the app's full action/confirmation/cancellation protocol. All 42 live trials, including failures, remain in `artifacts/bob-realtime-{smoke,model-comparison,corrections,calibration,final-text,unfinished}.jsonl`. `garageaid-realtime-prototype-audit.jsonl` preserves revised verdicts alongside original ones. Nine offline verdict fixtures cover early audio, complete versus partial calls, cancelled fragments, incomplete/error output and missing audio.

Reproduce in isolated Python 3.12 with `websockets==17.4`, `numpy==2.5.5`, `piper-tts==1.9.0` and `onnxruntime==1.32.0`. Supply local `ru_RU-irina-medium.onnx` and its JSON configuration; measured voice SHA-256 is `8ff38212d23da300bbe3705c645e6e5b9475f0bfde01558eb17813e22acaaaaa`. Audio and voice weights are not committed.

```sh
python3 scripts/benchmark-garageaid-realtime.py --self-test
# Explicit opt-in: API billing/allowance; OPENAI_API_KEY stays private.
python3 scripts/benchmark-garageaid-realtime.py --live --voice /path/to/ru_RU-irina-medium.onnx \
  --cases text --vad manual server_1200 semantic_high --repeats 3
python3 scripts/benchmark-garageaid-realtime.py --live --voice /path/to/ru_RU-irina-medium.onnx \
  --cases photo_cancel video_cancel negative --vad server_200 semantic_high \
  --models gpt-realtime-2.1-mini gpt-realtime-mini
python3 scripts/benchmark-garageaid-realtime.py --live --voice /path/to/ru_RU-irina-medium.onnx \
  --cases unfinished --vad semantic_high semantic_medium
```

### Follow-up: reuse the Realtime socket without retaining dialog content

The [client event interface](https://developers.openai.com/api/reference/resources/realtime/client-events#conversation.item.delete) supports clearing input audio and deleting acknowledged conversation items. Add an explicit `--reuse-session` experiment: keep one socket per model, clear audio and delete all tracked items between fixtures, await every acknowledgment, then revalidate the session configuration. A failed trial retires its socket. Four offline reset fixtures reject errors, wrong deletion acknowledgments and unexpected response creation. This is a benchmark isolation mechanism, not a production conversation implementation.

A two-trial manual smoke passes: connection/configuration falls from 1,200 to 220 ms; first audio after the known end changes from 500 to 460 ms. The subsequent two-model matrix passes 18/18, with two initially fresh sessions and 16 acknowledged resets of three or four items. Automatic modes are reused for all three samples. Manual samples include each model's first fresh session.

| Model | Endpoint | First audio after input, samples (ms) | Median |
|---|---|---|---:|
| Realtime 2.1 Mini | Manual oracle | 576 / 521 / 633 | 576 ms |
| Realtime 2.1 Mini | Server-200 | 903 / 803 / 870 | 870 ms |
| Realtime 2.1 Mini | Semantic-high | 1,370 / 1,556 / 1,496 | 1,496 ms |
| Realtime Mini | Manual oracle | 444 / 367 / 369 | 369 ms |
| Realtime Mini | Server-200 | 691 / 816 / 709 | 709 ms |
| Realtime Mini | Semantic-high | 1,085 / 1,112 / 1,148 | 1,112 ms |

Reused reset/configuration costs range from 189–241 ms for 2.1 Mini and 188–253 ms for older Mini; reset acknowledgment alone takes 63–90 and 59–80 ms respectively. These setup intervals precede the question and are excluded from response timing. Reuse eliminates a new connection but does not eliminate endpoint/model delays. Every automatic result remains above 500 ms, and the earlier server-200 correction failures still apply. No further correction calls or production integration are justified by these results. The sub-500 ms manual results still require an oracle end signal and exclude phone playback.

Retain `garageaid-realtime-reuse-smoke.jsonl` and `garageaid-realtime-reuse-text.jsonl`; the complete experiment now has 62 live synthetic trials, not counting derived audit rows. Reproduce the matrix with the previous voice/dependencies and:

```sh
python3 scripts/benchmark-garageaid-realtime.py --live --reuse-session \
  --voice /path/to/ru_RU-irina-medium.onnx --cases text \
  --vad manual server_200 semantic_high \
  --models gpt-realtime-2.1-mini gpt-realtime-mini --repeats 3
```

## Experiment 22: a small local CPU model

The host already runs Ollama 0.18.2 on a Ryzen 9 9950X3D with 32 logical CPUs and integrated Radeon graphics. The current [Qwen3.5 0.8B vision package](https://ollama.com/library/qwen3.5:0.8b) rejects download with HTTP 412 because it requires a newer runtime. No inference is performed for that package and the shared runtime is not upgraded. This is an availability result, not a vision accuracy or latency result.

Separately test compatible [Qwen3 0.6B](https://ollama.com/library/qwen3:0.6b), whose downloaded model digest is `7df6b6e09427a769808717c0a93cadc4ae99ed4eb8bf5ca557c90846becea435`, Q4_K_M, 751.63M reported parameters. Local inference uses no external API or credentials. The runtime reports 1,017,908,224 loaded bytes, zero VRAM bytes and 4,096 context tokens. Request eight CPU threads, temperature zero, thinking off and a two-minute keep-alive. The [chat interface](https://docs.ollama.com/api/chat) accepts the existing application schema through `format`; [structured output](https://docs.ollama.com/capabilities/structured-outputs) constrains shape, while the same local validators still check the result. No real tool executes. This text-only model receives photo capability false and is not a photo-answer replacement.

Use unchanged GarageAid instructions, synthetic Russian questions and explicit fixture history through loopback HTTP. The first text request succeeds in **21,168 ms**, including 447 ms model load, 19,546 ms prompt evaluation (843 tokens) and 1,064 ms generation (23 tokens). These runtime components do not add exactly to wall time because the API also has scheduling/serialization overhead. This is a cold request; its load/prefill cost is retained.

The subsequent quality run retains all nine outcomes:

| Fixture | Wall time (ms) | Result |
|---|---:|---|
| Arithmetic | 1,448 | Pass |
| Negated capture plus arithmetic | 5,408 | Fail: answers 2 instead of 4 |
| Video start | 6,580 | Fail: no start tool |
| Video stop | 6,205 | Fail: claims completion without the tool |
| Selected history recall | 7,544 | Pass |
| New-dialog isolation | 5,714 | Pass |
| Session search | 5,319 | Fail: no search tool |
| Deletion preview | 5,135 | Fail: no preview tool |
| Alternator explanation | 5,950 | Fail: claims an automotive alternator creates music/sounds |

Only **3/9** quality cases pass. The smaller model is rejected for both latency and correctness on this CPU setup; no provider, prompt or default changes. The 1,448 ms warm arithmetic result is slower than the prior direct cloud Mini backend median and still excludes microphone endpointing, phone transport and audible playback. These are sequential exploratory samples on a shared host, not a controlled hardware ranking. No repetitions or larger local models are justified as a deployment candidate by this failed batch.

Retain `artifacts/bob-local-qwen-smoke.jsonl`, `garageaid-local-qwen-quality.jsonl`, `garageaid-local-hardware.json` and `garageaid-local-vision-unavailable.json`. No weights or generated audio are committed. The runner fixes its endpoint to loopback, rejects remote-model metadata, bounds every phase to 30 seconds, validates complete output and retains failure timings. It does not download a model or alter the shared service automatically.

```sh
# Explicit download; use an existing compatible local Ollama service.
ollama pull qwen3:0.6b
python3 scripts/benchmark-garageaid-local.py --run --cases text
python3 scripts/benchmark-garageaid-local.py --run
```

## Status after experiments 1–22

The optimization investigation stops on the requested “out of ideas” condition, not on achieving 500 ms. Earlier merged changes establish meaningful backend gains: the final direct Mini/Fast comparison is 684 ms text and 1,180 ms for two model steps with a synthetic photo receipt, versus 1,424 and 3,658 ms for prepared Codex. Those are backend medians with explicit exclusions, not physical-phone answer latency. Codex remains selected and every provider option is retained.

The current production endpoint waits for 1.2 seconds of silence before submitting a turn; even zero-time inference cannot meet a 500 ms speech-end target with that policy. Tested shorter/semantic endpoints either cut off corrections or remain above the target, and warmed native-audio trials do not resolve that tradeoff. More repetitions of the same mechanisms are not a new optimization. A human end signal would change the interaction contract, and GPU hardware or an unconfigured Gemini API account would require new resources; none is silently substituted for the requested result. Live Gemini access remains untested, rather than counted as a failed provider.

No further deployable latency change emerges from experiments 21–22. Preserve failed batches, leave the selected provider/endpoint intact, and retain the new-phone capture checks separately from its unresolved real-voice and untethered-connectivity checks. No sub-500 ms end-to-end claim follows from the oracle/manual samples or any component-only timing.


## Experiment 23: Antigravity ACP and a fresh DeepSeek comparison

Recheck the existing Antigravity Google login, rather than substituting the Gemini API. Antigravity CLI 1.5.25 works without a Gemini API key. Its persistent ACP process advertises image support; select `gemini-4-hydrogen-low` explicitly because a new session otherwise defaults to High. Each model phase gets a fresh session, no MCP servers or default customizations, denied native actions and disabled Google One credit overages. The process reports free-tier access. Synthetic fixtures request GarageAid tool envelopes; no real application tool executes.

Use the same synthetic Russian text, negated capture and two-step photo questions for the Rust backend candidates. Codex uses the prepared app-server template with reasoning disabled and Fast mode; DeepSeek Flash and Pro use their direct APIs through GarageAid's existing strict production envelope. Three samples per case produce these medians:

| Route | Text | Photo, two model steps | Negated capture |
|---|---:|---:|---:|
| DeepSeek Flash | 873 ms | 1,791 ms | 925 ms |
| Codex prepared app-server | 1,142 ms | 3,180 ms | 1,086 ms |
| DeepSeek Pro | 1,363 ms | Unsupported: text only | 1,197 ms |
| Gemini Hydrogen Low, persistent Antigravity ACP | 1,798 ms | 4,625 ms | 2,211 ms |
| Gemini Hydrogen Low, fresh Antigravity CLI | 5,186 ms | Not tested by this CLI harness | 4,302 ms |

Flash has 24% lower text and 44% lower simulated-photo latency than Codex in this small recheck. These are exploratory medians, not a controlled model-only ranking: ACP uses a different harness. The photo fixture supplies a synthetic JPEG between two model responses, without opening a camera. All rows exclude microphone input, silence endpointing, transcription, real camera capture, phone/public-network transport and TTS/playback. Rust trials additionally exclude a 1.5-second preparation allowance before submission, including for non-Codex candidates. ACP reports preparation separately: initialize is 66 ms, the first session takes 944 ms, and later sessions take 6–10 ms per phase. Fresh CLI rows include spawning a process per model phase. None establishes phone speech-to-answer latency.

The Rust recheck passes 44/45 strict checks: Flash 16/16, Codex 16/16 and Pro 12/13, with three unsupported Pro photo trials skipped. Pro's search fixture returns the correct selected dialog ID from supplied metadata but omits the required `sessions.search` call; retain this strict failure rather than counting it as a search pass. The remaining fixtures cover context recall/isolation, negation, model video start/stop, deletion preview and a mechanical explanation. Deletions are never confirmed.

Fresh Antigravity CLI passes 6/6 timing fixtures and 7/7 additional quality fixtures. Persistent ACP passes 9/9 core fixtures, including three successful photo flows, and independently recognizes blue, green and yellow synthetic images in 3/3 blind checks. The packaged runner passes a further 5/5 smoke checks. This supersedes the earlier CLI-only image limitation: Antigravity does accept images through ACP. No native file, shell or network action executes. A failed case is retained and stops the ACP runner without a retry.

Retain the complete synthetic rows in `artifacts/bob-provider-recheck.jsonl`, `garageaid-antigravity-recheck.jsonl`, `garageaid-antigravity-quality-recheck.jsonl`, `garageaid-antigravity-acp-recheck.jsonl`, `garageaid-antigravity-acp-colors.jsonl` and `garageaid-antigravity-acp-packaged-smoke.jsonl`. No user media or credentials are included. The ACP runner requires Python 3.11+, installed `agy`, its existing login and optional Pillow for blind colors.

```sh
GARAGEAID_CODEX_PREPARE_THREAD=true python3 scripts/benchmark-garageaid-transports.py \
  --transports app-server-template deepseek-flash deepseek-pro \
  --cases text photo negative --repeats 3 --extended-quality
python3 scripts/benchmark-garageaid-antigravity.py --cases text negative --repeats 3
python3 scripts/benchmark-garageaid-antigravity-acp.py \
  --cases text photo negative --repeats 3 --blind-colors
```

Following the owner's explicit selection, the deployed private backend configuration now selects `deepseek` / `deepseek-flash`, retaining the strict envelope and all alternative providers. Restart and public health checks succeed. The Xiaomi passes authenticated HTTPS shutdown and model-selected fresh/repeated photos plus video start/stop through the public endpoint (2/2 tests, 82.860 s total). That is whole-test duration with typed fixture input, not answer latency or an acoustic-recognition result. DeepSeek uses the existing API account's billing; it is not free-tier Antigravity access. Normal GarageAid is reopened after instrumentation.
