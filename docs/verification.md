# Verification — 2026-12-05

GarageAid 0.8.0 uses a new Android package and English speech models. The dated Russian hardware measurements below describe earlier releases and do not validate English acoustic accuracy. See the 0.8.0 release notes for checks on the English build.


The implementation is built and installed. The live Rust backend runs as the enabled user service `garageaid-backend.service`, bound to this Linux machine's Tailscale IPv4 on port 18787. The phone's existing Tailscale connection is active. Secrets are in ignored private configuration; the OpenAI key is never compiled into Android.

Current installed artifact: Android **0.4.13**, `artifacts/bob-debug.apk`, SHA-256 `fdfccb10a908ccb23221692e580e5dbe0eabf1da0e227abb0d966dad6f43c427`. The phone installation matches the built APK. All 23 JVM tests, Android lint and debug/test builds pass. Three continuous-listening/service/headset cases pass on both an isolated API 35 emulator and the physical Xiaomi; an additional physical playback-echo check passes. Configured APKs contain a private bearer token and remain Git-ignored. Dated sections below distinguish recorded-input, emulator and physical-phone coverage.

## Android speech-recognition choice — 0.3.0

The saved selector offers Vosk, Android on-device recognition, and OpenAI. Vosk remains the default and wake detector in all modes. Android dictation requires Android 13+ so GarageAid can submit its existing PCM clip rather than lose the question while switching microphone owners. It uses `createOnDeviceSpeechRecognizer` and checks for an installed Russian model; there is no automatic network or paid fallback. Android 11/12 still support Vosk and OpenAI. Model downloads need internet access and may show a system confirmation dialog.

On the Samsung API 35 device, Android reported an installed English model and downloadable Russian support. After confirming its 47.31 MB Russian download, `AndroidSpeechDeviceTest` passed both tests: repeated fixture dictation retained «Боб смотри что это за деталь», silence returned Russian retry instructions, another request succeeded, and active recording configurations showed no extra microphone. Preference tests covered legacy Vosk/cloud migration, Android persistence, and unknown values falling back to Vosk. An initial download test timed out while waiting for the system confirmation; the retry passed after confirmation. These checks establish the tested provider’s clip support, not an accuracy comparison between engines.

The hands-free native-Android camera test also passed with `garageaidFixtureVoice=ru-ru-x-ruf-local` and `garageaidFixtureRate=0.85`: both wake phrases, full local questions, live Codex answers, Russian playback, activity recreation, automatic resumption, and Stop. At the default synthesized rate, the first acoustic run returned an answer but misrecognized «деталь» and failed the question-content assertion. The slower fixture passed both requests; this is an acoustic-fixture limitation, not evidence that Android recognition is more accurate than Vosk. The automated camera view was dark, so answers requested better lighting. Original speech/media volumes were restored. The final settings UI test passed saving all three providers, activity recreation, Cancel, and preference reloading; the Vosk dictation regression also passed. These checks used the historical 0.3.0 APK.

## Configurable local transcription — 0.2.0

Local Vosk transcription is the default. Stop GarageAid, open **Настройки → Распознавание речи**, choose **На телефоне (Vosk)** or **Через OpenAI (платно)**, Save, then Continue. Settings survive recreation/relaunch. No automatic paid fallback is implemented. Answers still require the Codex backend and a network connection.

| New check | Result and scope |
|---|---|
| Native full-vocabulary Russian dictation | Passed on Samsung: the recorded Russian sample retained the question's «деталь», finalized and final segments were joined, silence produced Russian retry instructions, and repeated decoders did not carry prior text |
| Settings UI and persistence | Passed: save cloud mode, recreate activity, cancel a local-mode draft without changing the saved mode, save local mode, and reload preferences |
| Actual HTTP payload boundary | Passed using Android BackendClient and a loopback HTTP server: local requests contain `transcript` and no `audio`; cloud requests contain `audio` and no `transcript`. Both include image, UUID, and source |
| Local microphone → live Codex → Russian playback | Passed on Samsung: both wake phrases, full local dictation with the same loaded model, two live camera requests without taps, activity recreation, playback completion, automatic resumption, and Stop. The camera was dark during automation; GarageAid asked for a better-lit view |
| Cloud regression on updated app/backend | Passed: a real acoustic camera request used OpenAI transcription, reached Codex and active Russian playback, then Stop released recording/playback. Original speech/media volumes were restored |
| Server bypass of paid transcription | Rust tests passed with an empty API key and failing transcription stub: local requests returned the exact supplied Russian transcript, zero server transcription time, and zero transcription-service calls across repeated requests. Cloud mode without a key returned clear Russian setup instructions |
| Local-input validation | Rust tests rejected empty, oversized, duplicate, invalid UTF-8, missing, and mixed audio/text input without contacting transcription |

The native/settings device tests passed individually, as did payload inspection and the final local E2E test. No new human accuracy benchmark, workshop-noise measurement, or additional language model is claimed for 0.2.0.

## Original prototype coverage

| Check | Result and scope |
|---|---|
| Rust integration suite | **8 passed** in the updated backend: original Russian audio multipart round trips, auth, bad/duplicate/oversized inputs, concurrency, repetition, upstream errors, agent exit/timeout, descendant termination, stalled-upload timeout and cleanup, plus local-text bypass/validation |
| Rust Clippy | Passed with warnings denied |
| Android JVM audio tests | **4 passed**: exact phrase boundaries and rejection, chronological 2-second pre-roll, question preservation/1.2-second silence, 20-second hard cap |
| Debug APK + Android lint | Passed; dependency-update/style warnings remain, with no lint errors or native alignment warnings |
| Human speech and real-part acceptance | **User-confirmed passed** on 2026-12-05. The user replied “worked” to the check using both naturally spoken wake phrases, then “Both requests worked” to the final well-lit-part check asking whether both answers were audible, about the visible part, and delivered without another tap |
| Samsung SM-G996B, Android 15 / API 35 | Native model and installed Russian TTS passed. Both wake phrases and four rejection phrases were checked with synthesized audio fed directly to Vosk and through the physical speaker/microphone |
| Physical microphone, one AudioRecord stream | **Passed**: «Боб, смотри» and «Боб, посмотри» each activated once and retained the following question. «смотри», «вот смотри», «посмотри», and «Боб не смотри» stayed inactive. Silence endpointing produced clips. GarageAid's actual Russian TTS spoke both wake phrases while detection was paused; neither activated it. Resuming accepted the next request |
| Phone CameraX lifecycle | Preview and microphone recording start. The camera/service survive activity recreation and backgrounding into Tailscale. Source choice survives preference reloading. Stop releases camera/recording and clears preview |
| Phone → Tailscale → live backend → OpenAI → Codex → Russian TTS | **Passed** using the real CameraX frame and the included prerecorded Russian sample. The phone used the production bearer token and Tailscale URL, with the local fixture server stopped and USB reverse removed. OpenAI returned «Боб, смотри, что это за деталь.»; Codex reported the camera view was almost black and asked for better lighting. Russian playback completed |
| Physical microphone → camera → live upstreams → playback | **Passed**: two acoustic requests, one for each wake phrase, with no tap between them. Both complete questions reached Russian transcription, Russian answers played, and listening resumed. The rear-camera view was black; GarageAid correctly reported no visible detail. Activity recreation retained capture; Stop released resources |
| Physical microphone → persistent phone screen sharing → live upstreams | **Passed**: Android consent, two acoustic requests, recreation, and rotation within the same sharing session. GarageAid described the red panel and English label `TEST SCREEN: RED PANEL` in Russian. The second image reflected landscape navigation placement. Playback completed and listening resumed without taps |
| Android ends sharing → fresh consent | **Passed** on the Samsung: starting another consented projection made Android end GarageAid's session. GarageAid stopped microphone capture, retained `screen` and listening intent, and showed Russian Resume instructions. Pressing Continue opened fresh Android consent and returned to listening with the same selected source. The replacement projection and final GarageAid projection were released |
| Physical camera interruption and permission revocation | **Passed**: denying GarageAid's camera app-op caused CameraX loss and a Russian recovery message, stopped capture, and retained the source. Restoring access and pressing Continue resumed the same camera. Revoking CAMERA killed the process; relaunch and denied consent showed Russian permission instructions with the same source retained. Permission/app-op restored and GarageAid relaunched successfully |
| Network failure and muted playback | **Passed**: Android BackendClient returns Russian network/retry instructions for a refused connection. RussianSpeaker refuses a muted speech stream with Russian volume instructions; the test restores the previous volume |
| Actual speech volume and hardware keys | **4 FailureDeviceTest tests passed**: network error, muted speech instructions, hardware volume-down changing the speech stream, and real assistant playback while music remained at zero. The Samsung maps assistant speech to stream 11, separately from music stream 3. GarageAid derives the mapping from AudioAttributes rather than assuming media volume |
| Stop during an answer | **Passed** on the phone with live upstreams: an acoustic wake request produced an answer and active assistant playback. Tapping the actual Stop control ended playback and microphone recording, cleared camera preview, cleared listening intent, and stayed stopped. Prior volume settings were restored |
| Failed request → next hands-free request | **Passed** on the phone: the first acoustic question reached a refused endpoint and displayed Russian retry instructions while the service and selected camera stayed active. Restoring the configured endpoint was followed by a second acoustic wake phrase, live Russian transcription/answer/playback, and return to listening without a tap |
| Persistent Linux service | Live audio/JPEG request passed after installation as a user systemd service. Sample server time approximately 5.7 seconds (varies with network/model load) |
| Android 16 / API 36, 16 KB emulator | **Screen capture passed**: real Android consent, red/blue JPEG content checks, repeated captures on the same ScreenSource/MediaProjection session, rotation to landscape with resized output, and callback/resource release after projection stop |
| Android 16, 16 KB native model | Passed: bundled model loads, native recognition runs, and silence does not activate GarageAid |
| Missing Russian TTS engine | Passed on disposable emulator with its TTS package temporarily disabled: Russian setup error, retained source, stopped service, no camera preview or active microphone. TTS package restored afterward |

## Reusing Android verification work

Android builds enable Gradle's local task-output and configuration caches. Repeat
the same verification command to reuse its task graph; clean rebuilds can restore
unchanged compilation, unit-test and lint outputs from the local build cache.
Changes to `garageaid.properties` invalidate the cached configuration, and
`-PgarageaidDistribution=true` still generates empty connection defaults. The model
presence check runs on every build, including when configuration is reused.

Use `--no-build-cache --no-configuration-cache` to compare an uncached build or
diagnose cache behavior. Device and live-provider checks remain separate from
JVM tests and lint.

## Automated checks

GitHub Actions runs [backend checks](../.github/workflows/backend.yml),
[Android checks](../.github/workflows/android.yml),
[diagnostic checks](../.github/workflows/diagnostics.yml) and
[tooling checks](../.github/workflows/tooling.yml) independently on pull requests
and pushes to `main`. Path filters run the affected suites; each workflow's own
changes trigger its checks. Diagnostic changes also run Rust checks because the
backend embeds diagnostic review data and tests its Python-generated catalogs.
Script changes run tooling tests without starting Rust or diagnostic checks.
Workflow changes always run tooling tests. Documentation-only changes skip the
checks. Manual workflow dispatch is also available. A newer run cancels an older
run for the same workflow and ref.

Diagnostic checks install the pinned fixture dependency and run all diagnostic
Python tests. Tooling checks run configuration and release Python tests once per
change. Signed releases call these same workflows and require both suites,
backend checks and Android checks before building release artifacts.

The backend job runs formatting, Clippy and all Rust unit/integration tests with
the lockfile and Rust 1.93.0. It installs bubblewrap and permits user namespaces
on the disposable runner so subprocess-isolation tests execute normally.
Cargo dependencies and dependency build outputs are cached together.

The Android job uses JDK 17, caches Gradle dependencies/task outputs and the
checksum-pinned Russian model, then builds both debug APKs, runs JVM tests and
checks lint in one Gradle invocation. It uses `garageaidDistribution=true` and no
private connection settings. Failure reports are retained for seven days.
Configuration-cache state is reused locally but is not uploaded by the Gradle
action without an encryption key. Fork pull requests only read the Gradle and
Rust caches; same-repository pull requests can populate their scoped caches.

These checks require no provider credentials, emulator or physical phone. They
compile device tests but do not execute device or live-provider checks. APK
distribution and backend deployment remain explicit local operations.

## Known limits

Acoustic fixtures are synthesized Russian speech played through the phone's speaker into its actual microphone, without injecting audio into VoiceEngine. The installed offline voice `ru-ru-x-ruf-local`, audible media volume, and padded PCM fixtures produced the passing microphone and service tests above. Earlier runs with media muted or the generic `ru-RU-language` pronunciation did not activate GarageAid. Two additional service-test runs also missed activation with «что видно на изображении?», despite earlier passes with that wording; the network-recovery test subsequently passed using «что это за деталь?». Acoustic coupling is sensitive to voice, phrasing, and device placement; these runs do not establish a field accuracy rate.

The user confirmed the natural-speech and well-lit-real-part checks after automation; this supplies the human acceptance evidence that the black automated camera view could not establish. It does not measure workshop-noise accuracy or validate unavailable external cameras. Physical USB-camera unplug/replug and an actual phone network outage were not performed. Camera access loss was tested with a real CameraX interruption instead of an external camera. Backend agent/transcription/request timeouts and cleanup are covered by the Rust suite; physical failed-request recovery used a refused endpoint without disrupting other phone apps.

Russian answers use Android's assistant audio usage. The active-playback Stop test exposed that this Samsung routes it to a separate stream: the previous fixed media-volume check/control was incorrect. GarageAid now uses `AudioAttributes.getVolumeControlStream()` for mute checks and hardware keys, verified by actual playback with music muted and by a physical volume-key event. The test also uses active playback configurations rather than assuming assistant speech counts as music. The phone's original volumes are restored after automation. With GarageAid open, use its hardware volume keys to adjust answers. Missing Russian voice data is checked before microphone startup.

## Reproduce focused device tests

Build/install both APKs, specify the device with `adb -s <serial>`, and use AndroidJUnitRunner:

- `DeviceTest,NativeModelDeviceTest`: installed Russian voice and bundled native wake model.
- `MicrophoneDeviceTest` with `-e garageaidAcousticMic true -e garageaidFixtureVoice ru-ru-x-ruf-local`: real acoustic wake/rejection tests, immediate question, pause for GarageAid's own speech, and resumption. Choose an installed voice on another device and set audible media volume first.
- `FailureDeviceTest`: refused network connection; add `-e garageaidMutedTts true` for the temporary speech mute/restore test and `-e garageaidVolumeKeys true` for hardware keys and speech with media muted. The latter playback test is skipped on phones where assistant and media share a stream.
- `CaptureDeviceTest`: opens Android screen-sharing consent and verifies real capture/rotation/revocation. Use an unlocked test device; this harness is debug-only and non-exported.
- `ScreenRecoveryDeviceTest` with `-e garageaidScreenRecovery true`: actual Android revocation by a second consented projection, Russian Resume UI, stopped microphone, retained source, and a new consent session returning to listening. Restores the prior source and listening intent; relaunch GarageAid afterward.
- `NetworkDeviceTest` with `-e garageaidLiveNetwork true`: applies `garageaid.properties` live URL/token to the test phone, captures an actual CameraX image, posts the prerecorded Russian sample through BackendClient, and speaks the answer. This makes paid upstream calls and needs Tailscale, camera/microphone/notification permissions, and a valid backend. It replaces retained localhost fixture settings with the build's live defaults.
- `RecoveryDeviceTest` with `-e garageaidNoTts true`: **disposable emulator only**, with its TTS engine temporarily disabled and permissions already granted. Restore the engine afterward.
- `ServiceDeviceTest#handsFreeCameraRoundTripAndRecreation` with `-e garageaidServiceE2E true -e garageaidLiveE2E true -e garageaidManualInput true`: waits for a person to speak both phrases; checks repeated requests, recreation, playback completion, return to listening, and Stop. Allow up to three minutes for each manual phrase. Without `garageaidLiveE2E`, it uses the loopback transcription fixture and real Codex; without `garageaidManualInput`, it attempts acoustic playback from the device speaker.
- `ServiceDeviceTest#screenSharingRoundTripsAndRotation` with `-e garageaidScreenE2E true -e garageaidLiveE2E true -e garageaidManualInput true`: the corresponding spoken screen-mode check with consent and rotation.
- `ServiceDeviceTest#failedRequestReturnsToHandsFreeListening` with `-e garageaidNetworkRecovery true -e garageaidLiveE2E true`: a refused first request followed by a live voice request, without restarting the service or choosing a source again. Add `garageaidManualInput` for human speech, or `garageaidFixtureVoice` for acoustic playback.
- `ServiceDeviceTest#stopDuringAnswerReleasesCaptureAndPlayback` with `-e garageaidStopE2E true -e garageaidLiveE2E true -e garageaidFixtureVoice ru-ru-x-ruf-local`: acoustic live request, actual assistant playback, then the UI Stop control. Checks playback/recording stop, cleared camera preview/listening intent, and no restart. Temporarily sets audible fixture/speech volumes and restores them afterward.
- `scripts/verify-device-recovery.py --serial <serial>`: opt-in camera interruption, permission revocation/process death, Russian recovery UI, source retention, and restored rights. Requires GarageAid already listening in camera mode on an unlocked test phone.

Opt-in network/recovery/service tests are skipped by ordinary device test runs. Do not count a skipped opt-in test as verified. The included WAV is synthesized test speech, not a recording of the user.

## 0.4 dialogs and local media — 2026-12-05

The 0.3 service flows above are historical. The current app starts asleep and opens camera/projection acquisition on demand. See [the current behavior and API](dialogs-and-media.md).

Verified during implementation:

- Rust session/turn tests and clippy with warnings denied. Coverage includes authenticated ownership, selected-dialog history and isolation, full-text search, stable IDs, exact deletion confirmation, selection invalidation, cancellation during Codex, six-tool bounds, explicit media staging, and text/cloud-transcription separation. The `/v1/ask` compatibility suite still passes.
- Android JVM tests and lint. Tests cover wake/control rejection, PCM endpointing, selection/confirmation invalidation, sample-preserving muting, and controls split across recognition endpoints.
- Connected Samsung SM-G996B: `InteractionDeviceTest` with an unreachable backend and OpenAI selected for conversational transcription. Local wake, photo, and camera video with one microphone work without a transcription/backend request. H.264 and AAC tracks survive finalization; earlier narration remains, the command tail is silent, and Vosk finds none of the stop-command words in cleaned audio. A second clip separates «GarageAid» from «останови запись» by 2.4 seconds and passes the same check. Private intermediates disappear after cleanup; recovery rejects and removes a simulated interrupted recording. Test volume and settings are restored.
- Eight connected provider/settings tests: native Russian wake confirmation/rejections, Vosk dictation and segment isolation, settings save/cancel/recreation, actual local/cloud multipart bytes for the compatibility API, native-model silence, Android model availability, repeated on-device recognition, silence recovery, and no second microphone in Android recognition.
- `DialogDeviceTest` against live Codex: wake-plus-text, follow-up context, new-dialog isolation, search/switch/close/reopen, configuration isolation and speech-rate application, explicit saved-photo and cleaned-video sending, timestamped video-frame/transcript preparation, activity recreation, and removal of fixture dialogs/media.
- Live backend probe: structured Codex output, conversational follow-up context, isolated new dialog, and exact confirmed deletion.

A repeated slow-stop test exposed a one-word name decoding as «гоп». Recording control tracking now retains the sample interval of an uncertain isolated prefix until a complete control follows, so cleanup includes that prefix without using it to trigger recording actions. The regression has a JVM test and the acoustic recording test was rerun.

The phone's CameraX Preview encoder uses monotonic timestamps while AudioRecord reports boot time. The recorder converts the camera clock using the acquisition-time offset and retains elapsed frame spacing. Recognition decoding runs off the microphone reader so recording PCM continues during Vosk work.

These checks do not establish workshop-noise accuracy, support for every USB camera/codec, acoustic synchronization accuracy on other phones, or a physical screen-capture consent run for the new on-demand UI. The existing direct ScreenSource tests remain separate from the new service flow. Full Stop interrupts unfinished recordings; they remain unavailable and are marked failed on recovery.

## 0.4.1 model-controlled capture — 2026-12-05

The model now has `capture.photo`, `capture.video_start`, and `capture.video_stop` tools. A fresh-photo result returns to the same running turn as a validated image before Codex answers. Video tools return recording/save status; video analysis still requires explicit sending. The original offline local commands remain available.

Verified:

- All 19 Rust tests pass; clippy passes with warnings denied. New coverage includes model-requested photo delivery and continuation with an image, video start/stop results, capture failures, invalid image rejection, authenticated ownership, expired/stale result rejection, cancellation, and duplicate-turn recovery.
- All 11 Android JVM tests, lint, and debug/test APK builds pass.
- `ModelCaptureDeviceTest` passes on the connected Samsung SM-G996B against live Codex. Synthesized Russian speech goes through the physical speaker/microphone: asleep look requests do nothing; wake followed by «Посмотри на что я показываю. Что видно перед камерой?» reaches the model without a local capture match. The model requests a fresh photo, receives it, and answers. The test also verifies model-selected video start/stop, H.264/AAC tracks, one shared microphone, and local spoken stop of another model-started recording. Earlier narration remains in decoded audio and none of «Боб, останови запись» remains. Fixture dialogs/media are removed and settings/volume restored.

A first run exposed a recognition reset when the model completed its recording-start reply while a local stop utterance was in flight. Finishing model work now preserves recognition while filming; a second conversational turn waits for the current model result. The final acoustic regression passes. A separate fixture run missed the short wake name, and a silence-only cleaned clip could not be transcribed; the final fixture warms speaker output while asleep and records narration before the stop check. These are controlled hardware checks, not a field recognition accuracy measurement. The photographed test view was dark and blurred; the model described that limitation rather than identifying a part.

## Persistent model runtime — backend transport

The optional `GARAGEAID_CODEX_TRANSPORT=app-server` path passes eight new process/protocol tests plus all 23 existing integration tests, formatting, clippy and the release build. Live fixture backends exercised real Codex with authenticated sessions, a model-requested synthetic photo returned to the same turn, negation rejection, model-selected video status requests, follow-up history recall and new-dialog isolation. These tests used isolated loopback credentials/databases and did not alter production conversations. The video statuses are simulated; no new physical-recording claim is made.

The Samsung was no longer connected to ADB when fresh phone timing was attempted. Installation stopped before replacing its APK. The temporary profiler sources were restored, and the existing configured 0.4.5 artifact above is unchanged. See [latency experiment 7](latency.md#experiment-7-persistent-isolated-codex-runtime) for measured backend improvements and the remaining end-to-end verification gap.

## Empty-template cache routing and reconnected phone

The optional `GARAGEAID_CODEX_CACHE_ROUTING=template` path passes all 35 Rust tests, formatting, clippy with warnings denied and the release build. New tests verify that every child is fresh, the empty source is read-only and contains no conversation data, cancellation destroys the old template/runtime, and unsupported or non-ephemeral forks fail before dispatching user input. A local unauthenticated Responses fixture verified shared cache routing with no previous question/answer in the next child's model input. The actual Rust API comparison passed 22 live synthetic action/context results.

The Samsung reconnected. Six acoustic speech/photo trials per variant measured speech end through first audible answer, including microphone, camera, network and TTS. Template medians improved text 5.009→4.440 seconds and photo 10.480→8.570 seconds. An initial baseline attempt failed on local transcription and was preserved before an unchanged repeat. See [experiment 10](latency.md#experiment-10-share-cache-routing-without-sharing-dialogs) for stages, excluded costs, methodology and limits. These results supersede the missing-phone timing gap above; they do not establish the 500 ms goal.

Temporary profiling hooks were removed, the normal 0.4.5 debug/test APKs rebuilt and installed, and `ModelCaptureDeviceTest` passed against the deployed template runtime in 71.369 seconds. It checks asleep rejection, a spoken visual question reaching the model, a fresh photo returned to that turn, model-selected video start/stop with H.264/AAC and one microphone, and offline spoken stop with earlier narration retained and the control command absent. Test duration is not per-answer latency. Fixture data/settings/volume were cleaned/restored. No configured APK or credentials are committed.

The live `garageaid-backend.service` deployment enables `app-server` in private configuration. A production smoke using its own fixture device/dialog answered text in 3.342 seconds, returned the identical stored result for a duplicate request, and confirmed deletion of that exact fixture dialog. The service remains active with one bwrap process and one Codex process retained after the request. This verifies deployment and deduplication, not microphone-to-audio latency; the physical-phone gap above remains.

## Direct provider and tool-profile validation

All 43 Rust tests, formatting, clippy with warnings denied and the release build pass. New coverage checks immutable catalog snapshots and failure without fallback, complete strict DeepSeek envelopes, selected history, capture capabilities/results, invented confirmation rejection, cancellation/deduplication, timeout, oversized/truncated responses, no retries and revalidation of configuration proposals after a provider change. Dummy provider secrets in earlier parent-environment tests did not enter either Codex subprocess path.

The paired live Rust API comparison passes all 26 results, including photo/video actions and dialog context/isolation for both providers. DeepSeek Flash medians are 0.848 s text / 1.847 s simulated photo flow, versus Codex template 2.446 / 4.450 s. Actual Samsung acoustic trials pass six cases per variant: Codex text/photo medians 4.690 / 7.860 s, DeepSeek 2.800 / 5.269 s, and the optional app-tools catalog 4.651 / 7.478 s. The catalog remains disabled. Initial phone ASR failures were traced to Bluetooth output; stale cached rows were excluded. See [experiment 14](latency.md#experiment-14-deepseek-through-the-same-backend-orchestration) for samples, stages and excluded costs.

Temporary profiler sources were removed. The normal APK was rebuilt/reinstalled and verified to lack the new timing hooks; the backend binary also lacks its timing marker. Against DeepSeek, the physical `ModelCaptureDeviceTest` passes in 119.799 s: asleep rejection, acoustic model-selected photo, same-turn image answer, model video start/stop, one microphone, H.264/AAC tracks and offline spoken-stop cleanup retaining narration. This duration is not answer latency. Bluetooth and the prior active provider were restored afterward; credentials and configured APKs remain outside Git. Broader backend model/provider choices are the next implementation step, following the user's selection requirement.


## Selectable Gemini, Claude and DeepSeek models

All 51 Rust tests pass (17 unit, 34 integration), with formatting, Clippy warnings denied, the release build and Python compilation. The new Gemini HTTP contract verifies API revision/authentication, explicit history/images, no remote continuation/tools, complete output, cancellation/deduplication and no retries on failure. Its live API key is absent, so this is not a live Gemini verification. Claude tests verify restricted CLI arguments, private working directories, selected-history isolation, stdin images, complete terminal results, timeout/cancellation and descendant cleanup. DeepSeek Pro rejects images and masks AI photo capture while preserving local capture.

The live Rust provider fixtures retain earlier format/quality failures and establish the final selected protocols. Flash strict-function and Claude Haiku each pass 13/13 full checks; Pro forced-function responses are unreliable and that protocol is not used for Pro. Pro JSON output with the unchanged local validator passes 10/10 supported checks, with three explicit image skips. An extended run passes all 21 text/video/history/search/deletion-preview checks across the three providers, without confirming deletion. An isolated Codex template smoke passes text, model-selected photo and negated capture. See [latency experiment 15](latency.md#experiment-15-selectable-providers-and-model-quality-limits) for samples, rejected alternatives and excluded costs. Codex remains the production default; neither these API fixtures nor the prior Samsung timings establish replacement-phone latency.

The replacement Xiaomi 24116RACCG runs Android 16 and is visible to ADB. Its test package installed, but the main app installation is rejected with `INSTALL_FAILED_USER_RESTRICTED`. A test-only `garageaidTestServerUrl` override compiles into the instrumentation APK for a future USB loopback run. No new-phone microphone, TTS, capture, recording or network round trip has passed yet. Old-phone tests/settings were left alone, and no configured APKs or credentials are committed.

The offline Smart Turn 3.2 experiment completes 47 host probes across seven deterministic synthetic Russian fixtures. Its roughly 21 ms inference/preprocessing time does not compensate for early completion before a trailing video cancellation and an unfinished clause. It is rejected for production; GarageAid's endpointing is unchanged. The pinned, local-only runner and limitations are in [experiment 16](latency.md#experiment-16-local-semantic-turn-completion).

## Claude terminal-result shutdown

All 52 Rust tests pass (17 unit, 35 integration), plus formatting, Clippy with warnings denied, the release build and compilation of the two benchmark scripts. A complete successful Claude result now ends its single-use process group before graceful shutdown; already-written output is drained and the child reaped before any app action. The new fixture keeps the parent and an inherited-stdout descendant alive for 30 seconds after a terminal result; GarageAid still succeeds within the fixture's 500 ms deadline and leaves neither running. Existing timeout/cancellation, history/photo, duplicate-result and partial/error tests pass, with additional malformed trailing-output rejection.

The live paired Rust comparison passes all 30 checks: text/photo/negation trials, video start/stop, history/isolation, search and deletion preview for both previous and candidate binaries. Preliminary medians improve 1.917→1.586 s text and 5.440→4.214 s simulated photo, including fresh CLI startup and backend orchestration. The separate four-variant startup/schema probe passes 64 fixtures and reports preparation separately from response time; its long outliers are retained. It does not change production schema output or add a prepared process pool. See [experiment 17](latency.md#experiment-17-separate-claude-startup-output-protocol-and-shutdown). These results exclude phone costs; the replacement Xiaomi still has no successful main-app installation or functional test.

## Optional smaller DeepSeek output functions

All 54 Rust tests pass (18 unit, 36 integration), with formatting, Clippy warnings denied, release build and Python compilation. The split protocol preserves the common action enumeration and rejects unknown/extra/duplicate fields, incomplete or mixed results, multiple calls and invalid encoded arguments. Existing history/isolation, capture validation, confirmations, cancellation, timeout, response bounds, deduplication and no-retry HTTP fixtures run against split output. A separate fixture preserves envelope compatibility, while Pro still uses JSON when split is configured.

All 30 live paired Rust checks pass. Envelope→split medians improve 0.809→0.724 s text, 1.745→1.586 s simulated photo and 0.752→0.716 s negation. The split option remains disabled by default. Earlier full-native prototypes and extra image checks retain wrong-color answers and a mistaken baseline close request; explicit colored objects pass 30/30, while blank solid images do not. See [experiment 18](latency.md#experiment-18-shorter-deepseek-function-results) for samples, scope, failures and excluded phone costs. No physical-camera optimization or new-phone speed result is claimed.

## Empty Codex thread preparation and verified upstream transport

All 60 Rust tests pass (24 unit, 36 integration), with formatting, Clippy warnings denied and the release build. New fixtures verify empty single-use preparation, no input during warming, unique private working directories, replenishment without native conversation history, duplicate-wake reuse, model mismatch/expiry retirement, idle expiry without a model turn/replenishment, cleanup failure before user input, and cancellation killing the runtime and descendants during either preparation or a prepared turn. Defaults retain preparation off.

Actual CLI/backend loopback wire fixtures pass WebSocket, HTTP and deliberate fallback cases, including proof that prepared `generate:false` arrives before the first input and no `generate:true` is sent early. Live transport checks pass 32/32 with verified labels. Preparation passes 30 direct protocol fixtures, 30 paired Rust checks and ten follow-up photo checks. The packaged scripts pass Python compilation and their two-variant live smokes. Original timing regressions and excluded preparation costs remain in [experiment 19](latency.md#experiment-19-verify-upstream-transport-and-prepare-empty-threads). No new Android code or configured APK is committed. Xiaomi main-app installation still fails with `INSTALL_FAILED_USER_RESTRICTED`; functional testing on that phone remains unverified.


## Optional direct OpenAI provider and authoritative device context

All 67 Rust tests pass (27 unit, 40 integration), with formatting, Clippy warnings denied, release build and Python compilation. New fixtures verify strict typed function coverage, capture masking, complete-call/argument validation, malformed/duplicate/unknown/refused/multiple/partial output rejection, bounded responses, explicit history/images, authenticated selected-dialog metadata overriding forged client metadata, cancellation, deduplication, timeout and no retries/CLI startup. Video receipt tests verify current recording state, revocation of completed/impossible capabilities and no newly granted capability. The process-timeout regression now allows a bounded 500 ms for a SIGKILLed descendant to exit its scheduling slice; it still rejects a running child after that bound.

The final live paired Rust comparison passes 32/32 synthetic results, followed by 14/14 focused quality checks on the final capture mask and 10/10 repeated Mini search/deletion-preview checks. Typed native Mini core and extended probes pass 16/16 and 24/24 respectively. Earlier model/protocol/context failures remain recorded, including a previously too-permissive isolation verdict. See [experiment 20](latency.md#experiment-20-smaller-models-through-the-direct-openai-api) for exact medians, raw artifacts, protocol distinctions, excluded costs and billing limits. Codex remains selected; these backend fixtures do not establish replacement-phone functionality or the 500 ms end-to-end goal.

## Realtime audio research

The opt-in host runner completes 42 synthetic Russian API trials. A strict audit retains eight passes out of 12 correction/negation cases: semantic-high passes 6/6, while server-200 passes 2/6 and sometimes requests capture or speaks before a later correction. No app action executes. Final paced text trials pass 9/9, with first non-silent audio medians of 1,719 ms for server-1200, 1,388 ms for semantic-high and 564 ms for oracle manual commit. Manual commit excludes actual endpoint detection. Separate calibration and unfinished-clause checks pass 12/12 and 2/2. Original parser/verdict mistakes and timing exclusions remain explicit in [experiment 21](latency.md#experiment-21-native-realtime-audio-and-turn-detection).

Nine offline verdict fixtures and Python compilation pass. This is a research runner and retained synthetic evidence, not a production provider, phone playback measurement or full app-tool protocol implementation. Codex and the 1.2-second production endpoint remain unchanged; the 500 ms end-to-end goal remains unmet.

The persistent-socket follow-up passes two manual smoke trials and 18 text trials across two models. It acknowledges audio clearing and deletion of all three or four prior items before each reuse; four offline fixtures cover reset acceptance/rejection. Automatic-mode medians remain 709–1,496 ms; the older model's 369 ms manual median excludes real endpoint detection. Connection reuse reduces setup, without meeting the end-to-end goal or removing the earlier short-silence correction failures. The experiment retains 62 live trials in total, and no production integration is deployed.

## Local CPU model research

The loopback-only Ollama probe uses unchanged GarageAid rules/schema, synthetic Russian fixtures, thinking disabled and an explicitly unavailable photo capability. Qwen3 0.6B passes a cold text smoke but takes 21,168 ms including load/prefill. Its subsequent quality suite passes only 3/9: video/search/deletion-preview actions and the alternator explanation fail, and warm arithmetic takes 1,448 ms. The model is rejected. The current Qwen3.5 vision package cannot be downloaded by installed Ollama 0.18.2 (HTTP 412 requiring a newer runtime); no vision inference is claimed and the shared runtime is unchanged. See [experiment 22](latency.md#experiment-22-a-small-local-cpu-model). Python compilation and Ruff checks pass; no production provider is added.

## Replacement Xiaomi: installation and capture compatibility

The owner installs GarageAid from Downloads after repeated Xiaomi USB-install denials. Subsequent ADB updates of both APKs succeed. Xiaomi 24116RACCG runs Android 16/API 36; the experimental APK is 0.4.6 (code 10). The unverified wake changes are then reverted and the committed 0.4.5 (code 9) APK restored through a successful debug downgrade. Microphone/camera/notification permissions are granted. No credentials, configured APKs, audio or camera images are committed.

The explicit typed-input variant of `ModelCaptureDeviceTest` passes in 37.566 s against deployed Codex through USB loopback. It verifies model-selected real photo capture, attachment on the same message, a nonempty image answer, model video start/stop, one shared microphone, and ready MP4 tracks containing H.264 and AAC. Sleep and fixture-only local/backend cleanup complete. Typed input isolates capture compatibility: it does not verify acoustic wake, dictation, offline spoken stop or command-audio removal. This duration covers the entire test, not answer latency.

Acoustic fixtures remain unsuccessful. The keyword decoder hears the wake verb and sometimes the name; full recognition returns empty or drops initial words. Bounded synthetic-fixture PCM is inspected in memory without saving or sending it. Re-decoding complete microphone input also loses initial wake words, so this does not establish a streaming-decoder defect. File-based Russian TTS/Vosk and streaming/batch equivalence checks pass (three instrumentation tests, 30.026 s). A real-voice probe times out without confirmed wake; the owner has not confirmed attempting it, so this is not a measured human-speech failure. Wake changes are rejected and reverted; full hands-free photo/video acceptance is incomplete.

The experimental build passes 12 JVM tests. The restored production source passes its 11 JVM tests, build and Android lint. Its combined phone run passes all four tests in 74.306 s: settings persistence, Russian TTS/wake grammar, streaming/batch decoding and typed model-controlled photo/video. The original default acoustic fixture playback is retained; the typed mode bypasses only fixture input and explicitly skips spoken-stop verification. Untethered backend connectivity is unverified: the tested phone uses `adb reverse` and the host USB proxy, with no Tailscale installed. The old Samsung and its settings are untouched.

```sh
# Capture compatibility only; does not substitute for the default acoustic test.
adb shell am instrument -w -r \
  -e class com.bluegrain.garageaid.ModelCaptureDeviceTest \
  -e garageaidModelCaptureE2E true -e garageaidModelCaptureTyped true \
  -e garageaidTestServerUrl http://100.64.0.1:18787 \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
# Real voice: say the wake phrase near the phone within four minutes.
adb shell am instrument -w -r \
  -e class com.bluegrain.garageaid.MicrophoneDeviceTest \
  -e garageaidAcousticMic true -e garageaidHumanWake true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
```

### Follow-up: real voice and wireless operation

The owner repeats the phrase while the real-voice probe is live. It passes (one test, 161.636 s including waiting for the owner); this proves acceptance of a human wake phrase, not full question preservation, answer latency or an acoustic camera round trip. No audio is saved or sent. The app closes at test completion because Android finishes instrumentation: the recorded exit is `USER REQUESTED / FORCE STOP`, description `finished inst`, status 0. This is test teardown rather than an application crash.

The owner enables Android's [paired wireless debugging](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi). TLS pairing, reinstalling GarageAid's main APK and screen control all succeed through the explicit wireless transport. A separate reverse mapping (phone loopback port 18790 to the existing host proxy on 18789) returns backend health HTTP 200 over Wi-Fi. GarageAid's settings now use that wireless-only loopback port, the rear camera and its retained credential; ordinary GarageAid runs as a foreground service in asleep mode after testing. USB is no longer required for this local setup. The workstation and wireless ADB connection are still required for the backend proxy; direct phone-to-backend connectivity through Tailscale remains unconfigured. Pairing codes, credentials and configured APKs are not committed.

### Prepared photos and repeated visual questions (0.4.6)

A real first photo was heavily overexposed. The next request, «Посмотри ещё раз», received a historical capture receipt without an image and produced no new capture. Photo capture now uses CameraX `ImageCapture` with `CAPTURE_MODE_MAXIMIZE_QUALITY` and flash off, rather than the first available preview frame. It runs still-capture AF/AE/AWB preparation, keeps rotation handling, bounds capture at eight seconds and closes the use cases on cancellation/completion. The service does not repeat this bounded still capture in its screen-frame polling loop.

The backend supplies historical results separately as `previous_tool_results` with their originating turn IDs; only completed turns contribute. `tool_results` starts empty for each new question. Instructions identify old receipts as metadata without images and ask the model to acquire a new photo when the user requests another look. This remains a model-selected tool, with the existing capability and cancellation checks. Application history, saved media and explicit attachment behavior remain separate.

The owner aims the Xiaomi at the bright scene for a three-cold-open check. Clipped white pixels in the first preview versus prepared still are 22.38→15.97%, 3.68→3.29% and 6.78→3.29%. Capture takes 2.185/1.157/1.139 s including camera startup/preparation; this is not full answer latency. Bright light can still clip highlights. These are paired observations of a real scene, not a calibrated exposure guarantee. [Numeric evidence](../artifacts/bob-photo-readiness.json) includes all three samples and encoding measurements; no personal photo is retained in Git.

Camera photos sent for analysis now use a derived copy with maximum edge 960 and JPEG quality 75, selecting it only when smaller. The local original is unchanged; screen photos keep their original text/detail resolution. Actual scene payloads shrink about 15–16% with roughly 9 ms of encoding. The separate [synthetic printed-label probe](../artifacts/bob-photo-size-probe.json) preserves part codes, voltage, current and serial values in 6/6 original/smaller checks. Payload medians are 33,147→18,274 bytes; host-to-live-backend medians are 2.128→1.770 s across only three samples per variant. Alternating order and fresh dialogs reduce context effects, but this small probe does not establish an end-to-end speed improvement; it excludes camera, phone transport, speech and TTS.

Rust passes 41 integration tests, including two consecutive photo turns requiring distinct device images and separating historical/current receipts. All 27 unit tests pass in a serialized run; an initial parallel run timed out in the unchanged unused-thread-expiration test, which also passes alone. Formatting, Clippy with warnings denied and the release build pass. Android debug/test builds, 11 JVM tests and lint pass. The first updated Xiaomi model-capture test passes in 48.067 s, verifying two model-selected photos with different IDs, each attached to its own question, followed by model video start/stop, one shared microphone and H.264/AAC output. Typed fixture input does not verify acoustic recognition or spoken-stop cleanup. The standalone cold-camera check passes in 8.160 s.

The final 0.4.6 APK (version code 10, SHA-256 `bcb0d6207aa1811748952bb709fc0ec5cf88eb5251002b646c7fe3245dab5e59`) is installed over paired Wi-Fi. The final two-test phone run passes in 57.653 s: actual attachment encoding preserves the original file and screen JPEG, emits matching dimensions and rejects processing media; model-selected fresh/repeated photos and video checks also pass using the reduced-upload code. This is whole-test duration, not per-answer latency. The backend deployment includes the new prompt/context handling. Normal GarageAid is reopened after instrumentation teardown; credentials, configured APKs and personal media remain outside Git.


### Public HTTPS endpoint and DeepSeek Flash (0.4.7)

Deploy the authenticated backend at its configured public path (redacted here as `https://example.com/bob`) through an additional persistent Tailscale Funnel path. Existing public routes remain unchanged. Health returns 200 and unauthenticated session access returns 401 through a public ingress IP, avoiding the workstation's private MagicDNS shortcut. Authenticated HTTPS and WSS complete a synthetic arithmetic turn; its fixture dialog is removed through the normal exact-target confirmation flow. The phone no longer needs Tailscale or an ADB reverse proxy to reach GarageAid. Wireless ADB remains available for deployment and testing.

Version 0.4.7 (code 11) accepts HTTPS base paths in settings. Deployment-declared old URLs migrate once to the configured public URL, preserving the original account namespace for local media/history/drafts; arbitrary server or credential changes remain isolated. Before and after upgrading the Xiaomi, the index contains the same one dialog, 16 messages and six media entries. Credential hash, selected dialog, source, drafts and service preference are unchanged. The configuration script preserves an existing public URL on rerun and can explicitly set a new `--server-url`; only aliases for the same backend should be listed.

The first public-endpoint device run exposes a real HTTPS teardown crash: closing a pooled TLS socket on the main thread can write `close_notify` and raise `NetworkOnMainThreadException`. Backend shutdown now cancels immediately and evicts pooled connections on an independent IO coroutine. An opt-in device regression test leaves a real HTTPS connection in the pool before calling close on the main thread.

Android debug/test builds, lint and all 13 JVM tests pass. Isolated configuration-script checks cover defaults, public URL selection, rerun preservation and three invalid URLs without modifying the environment. Python compilation passes. The final Codex-backed public run passes 4/4 tests in 54.382 s: two migration fixtures, HTTPS shutdown and typed model-controlled photo/video. The phone has no ADB reverse mappings. The installed APK SHA-256 is `4328b513bc529cd9419d52387183f05c1e1309993931150cf3030319e9e0fb51`; no configured APK or private configuration is committed.

After the fresh [provider comparison](latency.md#experiment-23-antigravity-acp-and-a-fresh-deepseek-comparison), the owner selects DeepSeek Flash. The private environment is updated to `GARAGEAID_CONVERSATION_PROVIDER=deepseek` and `GARAGEAID_DEEPSEEK_MODEL=deepseek-flash`, with all provider credentials/options retained and no per-user model override. The restarted process confirms those settings and public health succeeds. Both HTTPS shutdown and typed model-controlled capture pass against DeepSeek (2/2, 82.860 s total). Capture checks require two distinct photos attached to their own messages, model video start/stop, one shared microphone and H.264/AAC output. Whole-test duration is not response latency; acoustic recognition and spoken-stop cleanup are not exercised by typed input. Normal GarageAid is reopened after instrumentation teardown.

The new persistent Antigravity ACP benchmark passes Python compilation, Ruff lint/format and 5/5 packaged smoke fixtures. Core timing and blind-image results are retained separately. No application provider for Antigravity is silently added; it remains a research route using the existing Google login.


### Reported errors after switching to DeepSeek Flash

Inspect the actual Xiaomi before restarting it: GarageAid is awake and shows «Не расслышал вопрос на телефоне. Повторите его или выберите OpenAI в настройках». This is the local Vosk empty-transcript error, raised before submitting a model request. The deployed backend is active, with no upstream error in the inspected journal or failed stored turns. This identifies the observed error, not every possible cause of the owner's report.

The default acoustic model-capture test fails in 33.932 s. The constrained wake detector hears «Боб, проснись», but full recognition produces empty text and GarageAid remains asleep; wake waiting expires after 20 s. This uses the phone's speaker as input and cannot establish a human-speech failure by itself. Retain the failure rather than counting typed capture success as voice acceptance.

The separate typed model-capture plus streaming-decoder run passes 2/2 in 96.314 s through the public endpoint with DeepSeek Flash. It requires two distinct photos attached to their own messages, video start/stop, a shared microphone and ready H.264/AAC. Streaming matches batch recognition; batch decoding takes 1,230/1,198/1,220 ms versus 109/112/112 ms after the streaming endpoint. A fresh decoder recognizes speech after the silence-failure fixture.

Add an explicit `garageaidModelCaptureHuman=true` variant, mutually exclusive with typed input. It waits up to three minutes for the owner instead of playing the wake/question through the phone speaker. The owner confirms speaking while this test is live. The full test passes 1/1 in 100.667 s: actual acoustic wake and question, model-requested photo and answer, then typed repeated-photo and video controls. Wake/question decoding tails are 57/59 ms. These are decoder tails and whole-test duration, not end-to-end response latency. The local empty-transcript error also appears after a completed answer during this run. Recognition remains an intermittent limitation; no production speech setting or provider is changed and no fix to that recognition failure is claimed.

Retain [the numeric report](../artifacts/bob-reported-unresponsive-check.json), without microphone audio or personal images. Fixtures remove only their own dialogs/media and restore settings/selection. Reopen normal GarageAid after instrumentation. The human variant does not exercise acoustic video stop or command-audio cleanup.

```sh
adb -s PHONE shell am instrument -w -r \
  -e class com.bluegrain.garageaid.ModelCaptureDeviceTest \
  -e garageaidModelCaptureE2E true -e garageaidModelCaptureHuman true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
# While HUMAN READY is logged, say the wake phrase and a visual question.
```

### Deleted selection reported after a Wi-Fi change (0.4.8)

Inspect the Xiaomi before restarting GarageAid. Its selected dialog is marked synchronized locally but absent from the authenticated backend. The backend's retained event audit records the live model-capture fixture deleting that exact dialog at 22:59:13 local time. This establishes a stale deleted selection; the Wi-Fi change itself does not establish the cause. The generic `state_conflict` error concealed the missing dialog.

Selection events and turns now report `session_not_found` explicitly. GarageAid archives the local dialog, preserves its history and drafts, clears its selection and explains that the next explicit question starts a new dialog. It does not resurrect the deleted ID or replay the failed question. Errors invalidate cached selection synchronization. Recovery checks the request revision before changing the current selection. Model-capture and dialog fixture cleanup now stops the service before remote deletion, uses a newer cleanup revision, and avoids restoring a removed local selection. Offline interaction fixture teardown also preserves monotonically increasing revisions.

The first live repair passes 1/1 in 9.315 s: the unavailable selection clears, all existing messages remain and a new dialog receives a live arithmetic answer. The final installed 0.4.8 build passes 8/8 device checks in 27.439 s, including wake-time HTTP recovery, cached-selection socket recovery, draft/history preservation, another live answer, socket reuse, cancellation, disconnect/reconnect and upload routing. An initial combined run had a separate settings-write failure in the socket test fixture; its isolated preferences now use the target UID's context, and the final rerun passes. Rust's 41 integration tests, Android's 13 JVM tests, lint, Clippy with warnings denied and release/debug builds pass. Normal GarageAid is reopened after instrumentation. These checks do not exercise switching between two different Wi-Fi networks or change speech recognition. See [the numeric report](../artifacts/bob-selection-recovery.json).


### E12 Bluetooth photos and disabled headset video (0.4.9)

Install official GlassX, bind the already paired E12, then close GlassX so GarageAid can connect directly. The camera protocol and native Wi-Fi import are verified on the owner's Xiaomi. Earlier native capture produced a real 3200×2400 photo and preserved all pre-existing headset originals. Headset video support is subsequently removed at the owner's request: the UI disables video, local commands reject it, and AI receives no video-start capability for that source. Phone-camera video remains available.

The requested 640×480 Bluetooth target is not achieved. The resolution diagnostic passes its baseline check in 35.867 s but records only a 320×180 JPEG from `22/31`; stored-image retrieval and the adjacent alternate photo mode time out without an image. This passing diagnostic is not evidence of 640×480 support. Production saves actual dimensions and does not upscale. All normal headset photos now use Bluetooth, including direct local photo commands; no Wi-Fi request or transfer occurs in those paths. Native Wi-Fi import remains an explicit opt-in diagnostic.

The final installed 0.4.9 APK passes the typed live headset model-capture test in 49.387 s: two distinct fresh photos attach to their respective questions before Codex Terra Fast answers, a third local photo saves, headset video-start is rejected, and the active Android network is unchanged. The phone's Wi-Fi network ID is 8 before and after. Every captured image is 320×180. This checks typed AI operation, not acoustic wake/speech recognition. Fixture settings, volume and selection are restored, and only fixture dialogs/media are removed. Normal GarageAid is reopened with the headset selected and asleep.

All 18 JVM tests, Android lint, debug/test builds, 28 Rust unit tests, 41 Rust integration tests and Clippy with warnings denied pass. Temporary Wi-Fi logging and legacy TCP debugging are removed after verification. See [the metadata-only report](../artifacts/bob-headset-photo.json); no photos, headset addresses, Wi-Fi names or credentials are committed.

### Separate photo and video configuration (0.4.10)

The persistent **«Конфигурация»** button opens separate photo and video selectors while GarageAid is running or stopped. Photo selection also controls fresh AI-requested images. Video accepts a phone/external camera or disabled; E12 and screen recording remain unavailable. Existing installations preserve their photo source and migrate a previous camera selection to the video setting once. Later source changes remain independent. Capture settings are applied together and the service rejects changes during an active action or recording.

All 18 JVM tests, Android lint and debug/test builds pass. Four device tests pass together in 27.299 s on the Xiaomi. They check migration/persistence, rejected unsupported video choices without partial preference changes, real selector interaction and activity recreation, a front-camera photo (`camera:1`, 720×960), a rear-camera video (`camera:0`) with video and audio tracks, refusal to change sources while recording, and refusal to record after video is disabled. The fixtures use local commands with an unavailable loopback backend; this run does not retest AI answers or acoustic command recognition. Only fixture media/dialogs are deleted and original preferences are restored.

Version 0.4.10 (code 14) is installed and its APK hash matches the built artifact: `a0a666899009c2523445755cdb97e82a5a8b231a35f9afe96c59da6fda86f793`. The configured APK remains private and Git-ignored. No Wi-Fi setting is changed. Normal GarageAid is reopened on the configuration page. See [the metadata-only verification report](../artifacts/bob-capture-source-settings.json). Reproduce with `CaptureSourceSettingsDeviceTest` and `-e garageaidCaptureSourcesE2E true`; it requires an unlocked phone with two cameras and granted camera/microphone permissions.


## Photo follow-ups and parked headset (2026-12-06, 0.4.12)

Follow-up turns previously retained attachment metadata without image bytes and could only request a fresh capture. In addition, the local «Боб, смотри / посмотри…» prefix captured before the model decided whether a new view was needed. Photo questions now reach the model and can use `media.view_photo(id)` to reopen the relevant ready photo in the current dialog. Explicitly attached/staged photos are also eligible; unrelated other-dialog photos, failed items and videos are excluded. The server checks capability, inventory eligibility and the returned image ID. Historical capture receipts alone do not supply pixels. Fresh capture remains available for requested/implied new views. A missing saved photo returns an error without substituting a new shot.

All 72 Rust tests and 19 JVM tests pass, as do formatting, clippy, the release backend build, Android lint and debug/test APK builds. New integration fixtures exercise repeated reads of the same photo, rejection of a mismatched returned image ID, disabled/unlisted/unreadable photo requests and a missing-file error without replacement capture. Native provider tool filtering distinguishes reading a saved photo from fresh capture.

On the Xiaomi, the live configured AI receives a local phone-camera photo for three follow-up questions, including «Боб, посмотри ещё раз на это фото». All three attach the same ID, preserve the original file hash and save zero additional photos. A subsequent explicit new-shot request captures and attaches a second image. The active network is unchanged. This is a typed-input fixture with microphone muting restored in cleanup; it does not retest acoustic recognition. Only fixture dialogs/media are removed. The metadata-only report is [garageaid-photo-reuse.json](../artifacts/bob-photo-reuse.json).

Headset support is parked at the user's request. `BuildConfig.HEADSET_ENABLED=false` blocks device discovery, source selection, Bluetooth capture and native Wi-Fi import. Discovery/pairing controls are hidden. Headset-specific manifest permissions and the connected-device service declaration are retained outside the active build in `android/parked/headset/AndroidManifest.xml`. Implementation, diagnostics, protocol tests and research artifacts remain available in source. Existing headset choices migrate to `camera:0`, with the previous choice archived privately; separate video settings remain independent. App settings and AI cannot enable the feature. Previously saved headset photos can still be analyzed as ordinary saved images.

Eight device cases pass across the scoped runs: preference migration/independence, atomic rejection of invalid selections, inability to reselect a parked headset, direct Bluetooth/Wi-Fi entry-point rejection, absence of headset permissions, current-dialog photo eligibility, live photo reuse/fresh capture, and the source-selector photo/video fixture. The initial combined run passed seven cases and failed the selector fixture in landscape because it could not reach off-screen controls. The selector fixture passes in portrait in 25.489 s, including front-camera photo, rear-camera video/audio, activity recreation, rejection of changes while recording and disabled-video rejection. No landscape selector coverage is claimed. Original orientation settings are restored. The installed APK hash matches the built artifact; the normal app uses the phone camera with video disabled. No Wi-Fi setting is changed. See [garageaid-headset-disabled.json](../artifacts/bob-headset-disabled.json).


## Continuous Vosk and immediate ask submission (2026-12-06, 0.4.13)

Vosk remains active during replies, model/photo work and video recording. Completed ordinary utterances while awake use the same submission path as idle asks; no extra «GarageAid» prefix is required. New asks cancel an active AI/reply turn, retain its draft/history, wait for cancelled resource cleanup and start the replacement. Successive replacements retain that cleanup barrier. Typed asks use the same path and remain enabled during replies/capture. Video continues while asks are sent, with answers on screen during recording. Video finalization is protected from interruption so a new ask cannot discard the clip being saved. Sleep/local stop controls retain their existing behavior.

The shared microphone adapter requests `VOICE_COMMUNICATION` and Android acoustic echo cancellation when the effect is available, otherwise it uses `VOICE_RECOGNITION`. One input still feeds recognition and video PCM. The effect is released with the recorder. A reply-text echo guard filters normalized copies/fragments of active/recent output and retains a reference for an utterance that spans reply completion; corrections, negation and distinct commands remain eligible. Repeating awake/resume state does not reset a partial question. TTS uses unique utterance IDs and a single completion guard so delayed callbacks from an interrupted reply cannot complete/stop the next reply. See [Android's echo-canceler API](https://developer.android.com/reference/android/media/audiofx/AcousticEchoCanceler) for the platform effect; availability is not proof of acoustic effectiveness.

All 23 JVM tests pass, including four echo-guard cases. Android lint and debug/test APK builds pass. `ContinuousVoiceDeviceTest` passes using real streaming Vosk and the production endpointing/PCM loop with recorded Russian speech: it checks delivery during playback/video mode, uninterrupted PCM delivery, reply-echo filtering, a full utterance spanning reply completion, and one microphone instance. Its first successful isolated run took 11.048 s.

`ContinuousAskDeviceTest` passes against local WebSocket model fixtures using the real service, Android TTS callbacks, CameraX and MediaCodec. It checks three questions interrupting long replies, a question during photo acquisition, subsequent usable video capture, an AI request with `recording=true`, safe finalization when another question arrives, and a saved MP4 with both audio/video tracks. Its first successful isolated run took 10.290 s. The empty emulator uses a silent test-APK TTS engine, not a natural Russian voice. Emulator setup requires microphone/camera/notification permissions and launching/selecting the test engine once. The standalone engine uses Java and default-category registration; the fixture enumerates camera IDs. The three final cases pass together in 20.770 s, including the parked-headset entry-point/permission check.

These fixtures verify recognition delivery and submission/lifecycle behavior, not live human double-talk or physical echo cancellation. The phone's mDNS entry still advertises 192.168.0.7:45633, but that endpoint refuses connections and a bounded debugging-port scan found no open port. No phone network/Bluetooth setting was changed. Headset support remains parked/disabled. Phone installation and acoustic acceptance remain pending wireless-debugging reconnection. The APK and [metadata-only report](../artifacts/bob-continuous-voice.json) are ready for that step.


## Physical continuous-listening installation (2026-12-06, 0.4.13)

The phone reappeared over USB. Installed 0.4.13 and verified its APK SHA-256 against the built artifact. The three continuous-listening, real-service/camera/video and parked-headset cases pass together on Xiaomi 24116RACCG (API 36) in 24.021 s. This uses the phone's normal Russian TTS engine and real camera/microphone; the recorded-input Vosk case still supplies its speech PCM through the test microphone interface.

An additional `ContinuousAskDeviceTest` run with `garageaidPlaybackEchoCheck=true` passes in 32.473 s. The phone speaks a full multi-sentence response, then the test waits for recognition's tail and confirms that no extra AI request or user message was created by playback. Android reports acoustic echo cancellation available and enabled. The same run verifies reply/photo interruption, AI submission while video remains recording and a saved audio/video MP4 when an ask arrives during finalization. These are local model-response fixtures, not a live-human overlap acceptance test.

Preferences are restored, headset support stays disabled, and no Wi-Fi/Bluetooth setting is changed. The test APK is removed and normal GarageAid is reopened asleep. The previous debugging-port failure is resolved by the USB connection; phone installation is complete. [The report](../artifacts/bob-continuous-voice.json) now records physical installation, the playback check and remaining human-overlap coverage limits.


## Direct USB camera capture — 2026-12-06

GarageAid 0.4.14 (code 18) adds direct UVC capture through UVCAndroid 1.0.13. The connected Xiaomi 24116RACCG (Android 16/API 36) sees a Generic HD camera, USB vendor/product 13468:1041, with VideoControl and VideoStreaming interfaces. Android does not expose it as a CameraX camera. It now appears as `USB: HD camera (13468:1041)` in both selectors, using the retained source ID `usb:13468:1041`. Android camera permission and per-device USB consent are required. Identical vendor/product models are intentionally rejected when connected together rather than choosing a device ambiguously.

The installed APK passes `UsbCameraDeviceTest#usbPhotosAndVideoUseTheConnectedCamera`: two consecutive local JPEG captures, a short H.264/AAC MP4 through the real GarageAid service and phone microphone, then another JPEG after recording closes. The final run also backgrounds and resumes the activity while video continues, and confirms exactly one active microphone. This camera negotiates 640×480. Fixture media and dialogs use an isolated local account and are deleted afterward; normal settings are restored. GarageAid is reopened with this USB camera selected for both photo and video.

The final combined run passes the USB test and four source-settings persistence/validation cases in 16.5 s; the separate opt-in two-phone-camera UI case is skipped. An initial USB service run timed out while ambient speech was reaching the recognizer; subsequent runs with retained state diagnostics passed (14.814 s and 16.5 s combined). Typed capture commands verify the actual service path but do not establish acoustic recognition quality or spoken-stop audio removal. Physical unplug/replug, different camera models and other resolutions are unverified.

Android debug/test APK builds, all 25 JVM tests and lint pass. The backend passes 29 unit tests and 44 integration tests; the additional USB validation test also checks a real JPEG and rejects malformed/out-of-range USB identifiers. Rust formatting, Clippy with warnings denied and the release build pass. The running backend is updated and its configured health endpoint returns HTTP 200. USB-photo AI analysis uses the existing image attachment pipeline; no live model question is part of this local hardware run.

To repeat with a connected and consented UVC camera:

```sh
adb -s PHONE shell am instrument -w -r \
  -e class com.bluegrain.garageaid.UsbCameraDeviceTest \
  -e garageaidUsbE2E true \
  com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
```

Build artifacts and phone evidence remain private under ignored `artifacts/`; no configured APK, credentials or camera images are committed.


## Native На ходу redesign — 2026-12-06, 0.5.0

Version 0.5.0 (code 19) implements the approved conversation-first design in native Compose. The horizontally snapping action strip centers an 88 dp action among 56 dp neighbors and shows its short Russian voice phrase. Moving focus does not execute an action. Configuration, Dialogs, Media, file details and Devices use the same light/dark system; keyboard entry, Back, rotation, local thumbnails, playback, explicit attachment/sending and exact-item confirmations use real application paths. Photo and video sources remain independent. OBD-II is clearly marked unavailable; no adapter integration is claimed.

The final debug/test APK builds, all 27 JVM tests and Android lint pass (zero lint errors; existing warnings remain). Seven physical-phone cases pass together in 85.877 s on Xiaomi 24116RACCG, Android 16/API 36. They cover the native interaction fixture, source preference/migration/atomic validation cases, a front-camera photo, a rear-camera H.264/AAC recording, and connected USB-camera JPEG/video captures. Source changes during recording and disabled-video capture are rejected. The later design-only acceptance passes in 48.331 s and verifies that applying speech settings cannot interrupt recording. Final category-scoped settings validation is compiled and lint-checked after that run.

All five page captures pass separately at the phone's normal scale, system dark mode and 130% font scale. The resulting actual-device screenshots and photo detail capture were visually inspected. The test records, dialog text and generated sample image are synthetic fixtures, never production seed content. Tests restore the original account/preferences and remove fixture media. Phone night mode, font scale and heads-up notification settings are restored after screenshots. The configured APK remains in ignored private artifacts.

Short-command unit checks cover exact matching, asleep/negation guards and a split «Боб, стоп видео» audio boundary. Hardware acceptance submits typed local commands; it does not establish live-human acoustic recognition, spoken-stop audio removal, tablet layouts, other camera compatibility or physical unplug/replug recovery. Bluetooth headset support remains parked. No network or Bluetooth setting is changed. Metadata-only evidence is in [garageaid-native-design.json](../artifacts/bob-native-design.json).


### Faster action-strip switching (0.5.0 refinement)

The bottom strip now updates focus and its short caption while moving. Neighbor taps and release snaps use a 140 ms decelerating tween without an inertial approach; circle resizing uses 100 ms. A moving strip cannot activate an action. Android Remove animations selects zero-duration transitions. Native debug/test builds and lint pass. Physical-phone motion fixtures pass with animations enabled (12.876 s) and disabled (11.803 s). Captured normal/reduced frame sequences verify the neighboring voice-to-keyboard focus transition. The fixture also swipes and checks that the conversation stays open; its semantic swipe-caption assertion was removed because UIAutomator returned a cached caption while the native recording showed the new one. No display frame-rate guarantee is claimed. Preferences, animator scale and orientation control are restored; normal GarageAid is reopened. A later review caught and corrected a one-frame size mismatch with animations disabled: reduced mode now uses direct dp targets and scrollBy. Android rejected the test-helper reinstall (`INSTALL_FAILED_USER_RESTRICTED`), so final normal/reduced evidence comes from direct focus taps in the installed app. Only the action strip is exported; full recordings stay private. The final build and lint pass, and the installed APK hash matches; see [garageaid-rail-speed.json](../artifacts/bob-rail-speed.json).


### Phone orientation and 0.5.0 release

Phones now request portrait in MainActivity before the Compose UI is shown; the sw600dp resource leaves large-screen orientation unspecified. The installed Xiaomi stays at 1080×2400 for display rotation requests 0, 1 and 3. The phone rotation policy is restored afterward. This checks fullscreen phone behavior, not Android multi-window or tablets. Android build, lint and 27 JVM tests pass. The release verification also passes all 73 Rust tests, formatting and Clippy with warnings denied.

`scripts/build-distribution-apk.sh` creates a debug-signed preview with empty server/token/previous-endpoint defaults, even if private garageaid.properties exists. The script verifies the generated constants and scans APK DEX files for the configured private connection values before copying the asset. The configured APK and phone evidence remain private and ignored. Release users enter their own server and token.

### Dialog keyboard positioning — 2026-12-09

On the Xiaomi 24116RACCG with 0.10.2, opening keyboard mode reproduced a
754 px gap between the composer's send button and the keyboard. Android had
selected `adjustPan` while Compose also applied IME padding, displacing the
conversation. MainActivity now explicitly requests `adjustResize`.

The opt-in `KeyboardDialogDeviceTest`, enabled with `garageaidKeyboardE2E=true`,
fails against the original installed app and passes against the signed local
update (1 test, 15.06 s). It checks the real IME and composer bounds on entry,
after hiding and reopening the keyboard, and after activity recreation. It sends
no questions and does not edit drafts. The release build, 226 JVM tests and
Android lint pass. The signed update is installed on the phone; before/after
screenshots and logs remain private under ignored `artifacts/keyboard-mode/`.
The temporary instrumentation helper is removed after verification.

### Compact car cards — 2026-12-09

Cars uses expandable native cards with profile and knowledge controls inside the
car. Opening a card does not change selection. Sync discloses the profile data
before sending, and download removal confirms the exact car.

The 0.10.3 debug/test and release builds, 226 JVM tests, debug lint and 11 release
tool tests pass. Five API 36 emulator scenarios pass in 128.88 s: profile editing
and selection without relabeling evidence, optional-car OBD setup, VIN review and
cancellation, card recreation and sync cancellation, and offline knowledge reuse,
reviewed package reports and confirmed removal. The card scenario also passes
at 130% text in dark mode (26.678 s) and a 1600×2560 tablet viewport (14.01 s).
Native screenshots of the list, expanded card, editor, empty state, sync consent
and package report were visually inspected. Cars and package data in these
captures are isolated synthetic fixtures, removed after the tests; these checks
do not establish physical dongle or acoustic recognition coverage.

## Dialog transcript cleanup — 2026-12-09

Conversation entries now require text or attachments. Blank and whitespace-only
requests, including retained draft, interrupted, retryable, sending and sent rows,
do not produce bubbles or associated request recovery cards. Text remains visible
regardless of request status; attachment-only entries keep their attachment label.
Draft-completion warnings, request-status/retry buttons and voice-request review
controls are absent. Stored requests and payloads are retained without replay.

All 226 JVM tests, debug/release and instrumentation APK builds, and Android lint
pass. The three opt-in `ConversationHistoryDeviceTest` scenarios pass on API 36
at a phone viewport, dark phone with 130% text, and tablet viewport (nine native
checks). They cover old blank history, empty in-flight audio, ordinary unfinished
text, attachment-only messages, transcript arrival and selection changes. Native
screenshots were inspected. A production-signed update is installed on the Xiaomi;
its existing conversation shows text without blank bubbles or request controls.
These checks exercise display, not workshop-noise recognition or live AI answers.
