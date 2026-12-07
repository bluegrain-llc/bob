# Боб — русский голосовой помощник с камерой и экраном

Android 11+ (Kotlin / Compose / CameraX / foreground service) and a Rust backend (Axum / Tokio / SQLite). After setup Bob starts **Спит**, with local wake detection and closed capture resources. Say **«Боб, проснись»**, then ask follow-up questions without repeating his name. **«Боб, спи»** cancels conversational work and preserves the selected dialog. **Остановить** shuts down the microphone and service. While awake, Vosk also listens during replies, photo capture and video recording. Each completed ask uses the normal AI pipeline and can interrupt a spoken reply. Video keeps recording; its AI replies stay on screen.

Waking prepares dialog synchronization and the WebSocket in the background while you speak. Local commands stay available when the backend is slow or offline. Preparation expires after five seconds and is cancelled when the dialog changes or work is cancelled.

Dialogs and messages persist. Photos and camera videos with microphone audio are saved in a private local library; direct local capture uploads nothing. Say **«Боб, сделай фото»**, **«Боб, начни запись видео»**, or **«Боб, останови запись»**. Local Vosk routes these commands before the selected conversational transcriber, even without a backend connection. Saved files can be sent explicitly: **«Отправь последнее фото и объясни, что это»**. Questions about a photo in the current dialog let the model reopen that same image with `media.view_photo`, without another capture. While awake, the model can use `capture.photo` when the request needs a fresh view: **«Посмотри, на что я показываю»** causes a fresh photo to be captured and returned to the model before it answers. Model tools `capture.video_start` and `capture.video_stop` control local recording too. **«Боб, смотри, что это за деталь?»** also goes through the model so it can choose an existing photo or a fresh view.

See [dialogs, media, configuration, and API details](docs/dialogs-and-media.md) and [verification](docs/verification.md).

Source: [bluegrain-llc/bob](https://github.com/bluegrain-llc/bob).

## Run the backend

Requires Rust, a logged-in Codex CLI supporting `--ignore-user-config` and `--ephemeral`, and Tailscale on the server. The phone needs Tailscale for a private tailnet address; it can use a public HTTPS endpoint without Tailscale or ADB forwarding. An OpenAI API key is optional for cloud transcription (`gpt-transcribe`) or the direct OpenAI conversational provider. Codex is authenticated independently from transcription. The API key stays on Linux.

Conversational turns also require `--strict-config`, `model_instructions_file` and the settings in [Bob's invocation profile](backend/src/codex_profile.txt). Codex 0.171.0 was verified with this profile. Unsupported settings fail the request; they do not silently restore the coding-agent prompt. The [latency notes](docs/latency.md) include phone measurements and opt-in provider comparisons.

The conversation profile explicitly selects `gpt-6.1-terra`, reasoning effort `none`, and service tier `fast`. Pinning the tested model prevents CLI upgrades from selecting a default incompatible with `none`. Fast mode uses the premium processing tier and requires model/account support. Transcription and credentials are unchanged.

Set `BOB_CODEX_TRANSPORT=app-server` in private `backend/.env` to reuse a persistent Codex runtime for conversational turns. This Linux path requires `bwrap`, usable user namespaces, Codex 0.171.0's app-server protocol, and an existing readable `$CODEX_HOME/config.toml` (normally `~/.codex/config.toml`). It mounts an auth-only configuration and hides user rules/skills/instructions without editing them. Each model step still receives a fresh ephemeral thread and bounded application-owned history. Backend startup and wake synchronization can initialize the runtime in the background with a five-second deadline; initialization starts no model turn. Cancellation or a failed protocol exchange kills the runtime and its descendants; a later explicit request can start a new one. There is no automatic model-request retry. `BOB_CODEX_TRANSPORT=exec`, the default, retains the previous subprocess implementation. `/v1/ask` always uses that compatibility path. See [the live transport comparison](docs/latency.md#experiment-7-persistent-isolated-codex-runtime).

With that transport, `BOB_CODEX_CACHE_ROUTING=template` optionally forks each fresh ephemeral thread from one immutable, empty metadata template. The template contains Bob's static instructions and no conversation content; SQLite remains the source of selected history. This gives Codex 0.171.0 a stable cache-routing key across model steps. The path-based fork/rollout format is version-sensitive and fails closed on an unsupported or non-ephemeral response. The default `thread` setting retains independent thread creation. Set it back to `thread` and restart the backend to roll back without changing dialogs. See [the backend and physical-phone measurements](docs/latency.md#experiment-10-share-cache-routing-without-sharing-dialogs).

`BOB_CODEX_PREPARE_THREAD=true` optionally prepares one empty ephemeral thread at startup/wake and after each completed model step. Codex can establish its upstream WebSocket and prewarm static instructions before the next question arrives. The thread has a private working directory, contains no dialog data, is consumed once, and expires after 30 seconds without generating an answer. A model change discards mismatched preparation. Preparation has the same five-second background bound; cancellation or invalid RPC output retires the process. No artificial wait is added before returning an answer. The default is `false`; unset it or set `false` and restart to roll back. See [transport verification and measured preparation costs](docs/latency.md#experiment-19-verify-upstream-transport-and-prepare-empty-threads).

`BOB_CODEX_MODEL_CATALOG=/absolute/path/to/backend/bob-models.json` optionally loads the included Terra metadata profile for Codex 0.171.0. It removes native coding tools from model requests while preserving Bob's structured photo/video, dialog, configuration and media tools. The backend snapshots the deployment-owned JSON into its private runtime, mounts it read-only and disables unused collaboration/skill instructions. Bob's instructions, model choice, Fast/none settings, sandbox, authentication and tool validation still apply. Include accurate metadata for additional models when maintaining a custom catalog; the example covers Terra. A missing, invalid or oversized catalog fails without falling back to another profile. Restart after changes; unset this variable and restart to restore the bundled Codex catalog. Conversational configuration cannot change the catalog path or contents. The exec and `/v1/ask` paths do not use it.

`BOB_CONVERSATION_PROVIDER=openai` optionally uses the direct OpenAI Responses API with `OPENAI_API_KEY` in private `backend/.env`, independently of the Codex login. `BOB_OPENAI_MODEL=gpt-5.4-mini` is the tested default; `BOB_OPENAI_SERVICE_TIER=fast` requests Fast processing (`default` is also allowed). GPT-5/6 models must accept reasoning effort `none`; unsupported combinations fail without fallback. Typed strict app functions and `bob_answer` map into the common envelope. Rust requires one complete call, validates parameter names/types and duplicate keys, and runs the existing authenticated app tools. Unavailable capture functions are omitted. Requests are stateless (`store:false`, explicit bounded history and selected images, no remote conversation/previous response); the backend reuses HTTPS connections and launches no CLI. Partial, refused, mixed, multiple-function and invalid outputs fail without retries. Cancellation discards unfinished results; provider-side computation/billing may continue. `BOB_ALLOWED_OPENAI_MODELS` permits additional user model choices; revalidate their tools/vision, as Nano and older Mini tests retained failures. API usage follows the API account's billing. Codex remains the default, and switching back requires no dialog migration. See [the direct API comparison and its limits](docs/latency.md#experiment-20-smaller-models-through-the-direct-openai-api).

`BOB_CONVERSATION_PROVIDER=deepseek` optionally sends conversational turns directly to DeepSeek Flash with `DEEPSEEK_API_KEY` in private `backend/.env`. Thinking is disabled. The backend reuses its HTTPS connection pool and sends only Bob's explicit bounded history, instructions and selected images/video frames; it starts no Codex process for these turns. A forced strict function returns the existing Bob answer/action envelope. Rust checks the complete response before using the same authenticated tool executor, confirmations and cancellation guards. Truncated or invalid responses fail without retries or provider fallback. Cancelling stops waiting and discards the answer; it does not promise to stop provider-side billing/computation. Direct local capture remains offline. The default provider is `codex`; `/v1/ask` always retains Codex. Change the provider and restart to roll back without migrating dialogs.

For Flash, `BOB_DEEPSEEK_OUTPUT=split` optionally uses separate strict `bob_answer(answer)` and `bob_action(tool,arguments)` functions to generate fewer output tokens. The backend requires one complete call, converts it to the same validated envelope and executes app actions through the existing guards. `envelope` remains the default and explicit rollback; there is no automatic protocol fallback. Pro always uses its JSON protocol. See [the paired API measurements and visual limits](docs/latency.md#experiment-18-shorter-deepseek-function-results).

`BOB_DEEPSEEK_MODEL` selects `deepseek-flash` (default, text/images) or `deepseek-v4-pro` (text only). Pro can answer text and control video recording, but cannot analyze photos/video frames. Pro uses explicit JSON output with complete local validation, after its forced-function mode proved unreliable. Invalid responses are rejected without retries. See [model quality limits](docs/latency.md#experiment-15-selectable-providers-and-model-quality-limits). Image sends fail clearly before contacting Pro, and model-requested photo capture is disabled; there is no hidden switch to Flash. Direct local capture still works. `BOB_ALLOWED_MODELS` applies to Codex. `/v1/configuration` reports `provider`, `effective_model`, and any `inactive_model_override`. An incompatible saved model is preserved for rollback and excluded from active settings. Proposals are revalidated at application time. Provider choice, endpoints and credentials remain deployment settings outside conversational configuration. API use follows the configured account's billing; a CLI Google login does not supply a Gemini API key. See [paired provider timings](docs/latency.md#experiment-14-deepseek-through-the-same-backend-orchestration).

Backend provider/model choices are explicit and never fall back to a different account:

| `BOB_CONVERSATION_PROVIDER` | Model setting/default | Authentication | Image/video-frame answers |
|---|---|---|---|
| `codex` | `BOB_CODEX_MODEL` / conversational profile | Existing Codex login | Yes |
| `openai` | `BOB_OPENAI_MODEL` / `gpt-5.4-mini` | `OPENAI_API_KEY` | Yes for the tested model |
| `deepseek` | `BOB_DEEPSEEK_MODEL=deepseek-flash` or `deepseek-v4-pro` | `DEEPSEEK_API_KEY` | Flash only |
| `gemini` | `BOB_GEMINI_MODEL=gemini-3.5-flash-lite`; e.g. `gemini-3.6-flash` | `GEMINI_API_KEY` | Yes |
| `claude` | `BOB_CLAUDE_MODEL=claude-haiku-5-5` | Existing local Claude CLI login | Yes |

Gemini uses the [Interactions API](https://aistudio.google.com/api-reference/interactions-api/create-interaction), an explicit output schema, `store:false`, and Minimal effort for Flash Lite/3.6 Flash or Low for other selected models. It sends the same bounded history and validated images through a pooled HTTPS connection. It supplies no remote agent, native tools or continuation ID. Set `BOB_ALLOWED_GEMINI_MODELS` to a comma-separated list to permit additional per-user model overrides. The adapter is covered by mock request-contract, photo, cancellation and failure tests; live Gemini API verification requires a separate API key. Antigravity's consumer Google login remains available to the comparison script and does not authenticate this API path.

Claude uses `BOB_CLAUDE_BIN` (default `claude`), Low effort, a private temporary working directory and one new CLI process per model step. Native tools, MCP, hooks, slash commands, user settings and native session persistence are disabled. Explicit images travel on stdin with the question. After validating a successful terminal structured result, Bob terminates the single-use process group, drains already-written output and reaps the child before using the existing app tool executor. This avoids the CLI's graceful shutdown delay while still rejecting malformed or duplicate trailing output. Cancellation/timeout kills the process group and discards unfinished output. Native CLI startup and any internal retries remain inside the 90-second step / 150-second turn deadlines. Set `BOB_ALLOWED_CLAUDE_MODELS` to permit additional per-user choices. The API keys for other providers are removed from the child environment; an Anthropic API key is not used as a fallback.

```sh
python3 scripts/configure.py
# Optional cloud transcription: set OPENAI_API_KEY in backend/.env, never in the APK.
codex login status
cargo build --locked --release --manifest-path backend/Cargo.toml
cd backend
./target/release/bob-backend
```

Configuration generates a random shared bearer token in ignored, private `backend/.env` and copies only that token and the phone-facing endpoint into ignored `android/bob.properties`. The default port is **18787**. The backend binds to the specific Tailscale IP, not all interfaces. Existing keys/tokens and the configured phone URL are preserved by the configuration script. Use `python3 scripts/configure.py --server-url https://your-host.your-tailnet.ts.net/bob` to target a public HTTPS base path after publishing it with [Tailscale Funnel](https://tailscale.com/docs/reference/tailscale-cli/funnel). HTTP and WebSocket requests retain that base path and the bearer token. `BOB_CODEX_MODEL` optionally overrides the conversational profile's model; an override must support the profile's reasoning and tier settings. The legacy `/v1/ask` path retains its CLI-default behavior.

When changing only the address of the same backend, `previousServerUrls` in private `android/bob.properties` declares the old saved addresses to migrate once on upgrade. The app preserves the original local account namespace, selected dialog, drafts and media rather than opening an empty library for the new URL. `configure.py --server-url` retains the previous configured default in that list; add any device-specific loopback address explicitly. Unlisted custom servers stay unchanged, and different tokens retain separate namespaces. Declare aliases only for the same authenticated backend.

For persistent operation, adapt [the user systemd service](docs/bob-backend.service.example), place it in `~/.config/systemd/user/`, then enable it with `systemctl --user enable --now bob-backend`. Use a dedicated OS account for a broader deployment: Codex's read-only sandbox prevents writes, but does not isolate the account's readable files. Bob excludes user runtime configuration/rules and gives each model step a private directory and ephemeral context. The application's selected SQLite dialog supplies bounded history; Codex sessions are not the history store. Set `BOB_DB_PATH` to a private durable SQLite path. The default is beside `BOB_WORK_ROOT`, whose default is `$XDG_DATA_HOME/bob/requests` or `~/.local/share/bob/requests`.

## Build and install

Requires JDK 17, Android SDK Platform 36, Build Tools 35/36, and `adb`. Set `ANDROID_HOME` or `android/local.properties` to your SDK. The build script prefers the installed Ubuntu JDK 17; set `BOB_JAVA_HOME` to choose another JDK 17 installation. `scripts/build-apk.sh` downloads and verifies `vosk-model-small-ru-0.22` and bundles it in the APK; it is never downloaded on the phone.

```sh
scripts/build-apk.sh
adb install -r artifacts/bob-debug.apk
adb shell am start -n dev.bob.assistant/.MainActivity
```

For a shareable preview APK, run `scripts/build-distribution-apk.sh`. It ignores
private connection defaults even when `android/bob.properties` exists, checks
the packaged code for those private values, and writes a debug-signed APK under
`artifacts/releases/`. Recipients enter their own server URL and token in
**Конфигурация → Сервер**. The configured `artifacts/bob-debug.apk` stays private.

On phones, Bob stays in portrait when the device is turned. Large screens
(`sw600dp` and above) retain normal orientation behavior.

Open Bob with the phone unlocked. Choose **Экран** or a listed camera and grant microphone access. Headset support is parked and disabled in this build: its implementation is retained, its source and pairing controls are hidden, and Bluetooth/headset Wi-Fi permissions are absent. Upgrading from a headset source selects the phone camera and preserves the old choice privately; the separate video setting stays unchanged. Camera permission and fresh screen-sharing consent are requested when capture needs them. Phone camera IDs come from CameraX. UVC USB cameras are also listed directly, including on phones that do not expose them through CameraX. In **Конфигурация**, press **Найти камеры**, select **USB: …** independently for photo and video, save, then press **Доступ к USB-камере** and accept Android’s prompt. USB video uses the phone microphone and a supported camera resolution up to 1280×720. Reconnecting may require granting USB access again. With multiple identical USB camera models, connect one at a time. Direct UVC support uses [UVCAndroid](https://github.com/shiyinghan/UVCAndroid). The selected source persists across activity recreation, backgrounding, and process recovery. Capture resources open on demand and close after a photo; the foreground service keeps a camera recording alive when the activity leaves the foreground.

To choose transcription, open **Конфигурация → Распознавание речи** from the main menu. Saving stops Bob explicitly; finish any video first. **На телефоне (Vosk)** is the default: the full Russian question is recognized locally, without audio uploads or transcription API charges. **Android (на устройстве)** uses Android’s installed on-device Russian recognizer. This option requires Android 13+ and an available offline recognition service; use the displayed download control if its Russian model is missing. Bob supplies the already recorded clip so the immediately following question is preserved. The Android provider has no automatic network-recognition fallback. **Через OpenAI (платно)** sends the triggered audio through the backend to `gpt-transcribe`. Save the choice, then use the central microphone or **Продолжить** to restart. The choice persists through recreation and relaunch. Both local recognizers can make mistakes on part names and markings; there is no automatic paid fallback. Questions and explicitly selected attachments still go to the server/Codex for answers. Capture and library operations remain local.

For combined Google voice input, AI answers and speech output, choose **Конфигурация → Голос Боба → AI-сервис (платно)**. Put `GEMINI_API_KEY` in private `backend/.env` and restart the backend first (`GOOGLE_API_KEY` is also accepted). Optional server settings are `BOB_GEMINI_LIVE_MODEL=gemini-4-live` and `BOB_GEMINI_LIVE_VOICE=Kore`. The app checks whether the server has a key configured; this does not verify account access or quota. Apply, then restart Bob with the microphone action. Switch back to **Локальный голос** to restore the existing recognizer, conversational provider and Android speech output. Changing voice providers requires finishing video first.

Gemini Live receives the completed question's original audio, generates the answer and streams 24 kHz speech through Bob's authenticated server connection. It needs no OpenAI account or installed Android TTS voice. Wake words and local controls stay on the phone. Each question uses one short-lived Google Live session, including any validated photo/tool exchange; bounded dialog history is restored from SQLite. This retains Bob's utterance boundaries: microphone audio is not continuously streamed while idle, and interruption happens when a new local utterance completes. Failed connections never silently switch providers or replay device actions. Answers during video recording stay on screen. See [the Live voice contract](docs/dialogs-and-media.md#gemini-live-voice-060).

If APK defaults are absent, enter the server URL and shared token under **Настройки**. HTTP is accepted only for Tailscale IPv4 or loopback; use HTTPS for other addresses. HTTP over Tailscale travels inside its encrypted tunnel. The debug APK contains the shared token when built with `bob.properties`; distribute it only to intended testers. Backups/device transfers are disabled for private settings.

In Local voice mode, Bob checks Russian TTS voice availability before opening the microphone. If voice data is missing, install **Русский (Россия)** through the displayed setup control, then press **Продолжить**. A local voice is preferred. Voice engines requiring network access can still fail at playback; the written answer remains visible.

Answers use Android's assistant audio channel. Bob uses [Android's matching volume stream](https://developer.android.com/reference/android/media/AudioAttributes#getVolumeControlStream()) for both hardware volume keys and mute checks; on some phones assistant speech has a separate volume from music. With Bob open, the volume keys control spoken answers. If that volume is muted, Bob keeps the written answer, displays Russian volume instructions, and resumes listening.

Screen mode creates one MediaProjection virtual display per consent session and resizes it on rotation/content resize. Android can stop sharing (locking the phone can do this on recent Android versions). Bob retains **Экран**, releases recording, and offers **Продолжить** for fresh consent. Camera/microphone loss similarly pauses with Russian recovery instructions. Network/agent failures show Russian errors and resume wake detection for the next question. **Остановить**, including the notification action, cancels the request, stops TTS, and releases microphone, camera/projection, and wake lock.

## Compatibility API contract

`/v1/ask` retains the image-required prototype contract. The app now uses the [session/turn API](docs/dialogs-and-media.md#interfaces) for text and explicitly selected attachments.

`POST /v1/ask`, `Authorization: Bearer <shared-token>`, multipart fields:

| Field | Contents |
|---|---|
| `audio` | WAV, 16 kHz mono PCM16; 0.1–22 seconds, up to 800044 bytes |
| `transcript` | Alternatively, locally recognized text: nonblank UTF-8, up to 16000 bytes |
| `image` | JPEG, up to 6 MiB and 6 megapixels |
| `request_id` | UUID generated by the phone |
| `source` | JSON: `source_id` (`screen`, `camera:<id>`, `usb:<vendor ID>:<product ID>`, or `headset:<Bluetooth MAC>`), `captured_at` (ISO timestamp), `width`, `height` |

Send exactly one of `audio` or `transcript`; both, neither, duplicate fields and invalid media are rejected. Text requests skip the transcription service entirely and work without an OpenAI key. Success: `{request_id, transcript, answer, timings_ms: {transcription, codex, total}}`. For local text, server `transcription` is zero; phone decoding time is outside server timings. Errors: `{error: {code, message}}`, with Russian messages. A global one-request permit rejects overlapping work with HTTP 409. Upload plus processing is bounded at 150 seconds; cloud transcription at 45 seconds and Codex at 90 seconds. No automatic upload retry can duplicate a spoken request. `/healthz` is a basic liveness endpoint, not proof of upstream account access.

The microphone uses one AudioRecord stream. While asleep a restricted Russian wake grammar proposes candidates, followed by complete-utterance local confirmation. While awake Vosk first checks complete utterances for local commands; ordinary speech then uses Vosk, Android on-device, or OpenAI as selected. Silence endpointing and the 20-second utterance limit remain. Processing accepts local cancellation, and TTS suspends recognition until its acoustic tail drains.

Photos and cleaned recordings persist in app-private files with a Room index. The backend stores user-scoped dialogs, messages, tool audit results, configuration revisions and attachment references in SQLite. Image bytes remain temporary on the server. Do not distribute a configured APK: `bob.properties` embeds the endpoint and bearer credential. No credentials, configured APKs, recordings or private databases belong in Git.

## Verification

```sh
cargo test --locked --manifest-path backend/Cargo.toml
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
JAVA_HOME=/path/to/jdk17 android/gradlew -p android testDebugUnitTest lintDebug
JAVA_HOME=/path/to/jdk17 android/gradlew -p android connectedDebugAndroidTest
```

JVM tests and lint do not require the speech model. Before building or installing APKs, run `scripts/fetch-model.sh`; asset packaging checks model presence even when build outputs are cached.

The new session/media verification is described in [the current verification notes](docs/verification.md#04-dialogs-and-local-media--2026-12-05). The older opt-in service flows below target the 0.3 independent-image pipeline and require updated interaction steps for 0.4. Direct provider and compatibility tests remain supported.

The Rust suite uses a local transcription HTTP stub and executable Codex fixture to test multipart media, Russian Unicode, auth, input rejection, concurrency, repeated requests, upstream errors, agent timeout, and cleanup. It also proves local text requests never call transcription, work without an API key, and reject audio/text mixtures. The JVM suite tests phrase boundaries, chronological pre-roll, silence endpointing, and the hard recording limit. Debug builds also include non-exported capture harnesses used to test real MediaProjection consent and resizing without requiring a TTS engine. Device tests synthesize Russian audio using the installed TTS engine and feed the actual bundled native Vosk recognizer. See [verification notes](docs/verification.md) for completed hardware checks and known limits.

`AndroidSpeechDeviceTest` with `-e bobAndroidSpeech true` downloads the native Russian model if needed, decodes the existing prerecorded clip, checks repeated requests and silence recovery, and monitors for unexpected microphone recording. `ServiceDeviceTest#androidQuestionsReachLiveCodexWithoutCloudTranscription` with `-e bobAndroidE2E true -e bobLiveE2E true -e bobFixtureVoice ru-ru-x-ruf-local -e bobFixtureRate 0.85` exercises the native provider in the hands-free camera pipeline. These opt-in tests need a compatible device; model installation needs internet access.

`LocalTranscriptionDeviceTest` checks full-vocabulary Russian dictation, finalized segments, silence errors, and decoder independence. Add `-e bobSettingsE2E true` for the settings UI, saved providers (including Android when its Russian model is ready), recreation, and Cancel. `SpeechUploadDeviceTest` inspects actual HTTP bytes: local mode sends text without audio; cloud mode sends audio without text. `ServiceDeviceTest#localQuestionsReachLiveCodexWithoutCloudTranscription` with `-e bobLocalE2E true -e bobLiveE2E true -e bobFixtureVoice ru-ru-x-ruf-local` checks two hands-free camera requests with local dictation, live Codex, playback, recreation, and Stop. This opt-in test temporarily sets audible fixture/answer volumes and restores them afterward. Existing service tests explicitly select cloud mode for regression coverage and restore the prior mode afterward.

For the optional acoustic service test with **real Codex** but **fixture transcription**, unlock the phone and run:

```sh
cargo run --locked --manifest-path backend/Cargo.toml --example fixture_server
# In another terminal:
adb reverse tcp:18788 tcp:18788
adb shell pm grant dev.bob.assistant android.permission.RECORD_AUDIO
adb shell pm grant dev.bob.assistant android.permission.CAMERA
adb shell pm grant dev.bob.assistant android.permission.POST_NOTIFICATIONS
android/gradlew -p android assembleDebugAndroidTest
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class dev.bob.assistant.ServiceDeviceTest -e bobServiceE2E true dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

By default this test plays wake phrases from the phone speaker; acoustic coupling and pronunciation depend on the device and installed voice. Set audible media volume first. Add `-e bobFixtureVoice <installed-voice-name>` for a repeatable acoustic fixture; `ru-ru-x-ruf-local` passed on the connected Samsung. Add `-e bobManualInput true` to wait for speech from a person. Add `-e bobLiveE2E true` to use the configured live URL/token instead of the fixture. It checks two requests without restarting, activity recreation, Russian answers/playback completion, and resource release. Use `ServiceDeviceTest#screenSharingRoundTripsAndRotation` with `-e bobScreenE2E true` for the screen equivalent, including consent and a red English-labelled panel. The fixture server binds only to loopback and has a public test token; it is never a production fallback. Remove the forwarding afterward with `adb reverse --remove tcp:18788`. After fixture testing, use the opt-in live `NetworkDeviceTest` to replace retained localhost test settings with the configured Tailscale URL/token.

`MicrophoneDeviceTest` with `-e bobAcousticMic true` exercises both wake phrases, four rejection phrases, endpointing, pause during Bob's own voice, and automatic listening resumption through the actual microphone. `FailureDeviceTest` checks Russian network errors; `-e bobMutedTts true` temporarily mutes the actual speech stream to check the Russian volume instructions. `-e bobVolumeKeys true` checks hardware volume keys and, on phones with a separate assistant stream, verifies speech still plays when music is muted. These volume tests restore previous settings. `ServiceDeviceTest#failedRequestReturnsToHandsFreeListening` with `-e bobNetworkRecovery true -e bobLiveE2E true` checks a failed request followed by a successful voice request without a tap. Acoustic fixtures need audible media volume and can use `bobFixtureVoice`; Bob's own speech uses the assistant channel.

`ScreenRecoveryDeviceTest` with `-e bobScreenRecovery true` checks Android ending Bob's projection when a second consented capture starts. It verifies Russian Resume instructions, stopped microphone capture, retained source, and fresh consent returning Bob to listening. It restores the prior source and listening intent; relaunch Bob after instrumentation exits.

`ServiceDeviceTest#stopDuringAnswerReleasesCaptureAndPlayback` with `-e bobStopE2E true -e bobLiveE2E true` makes a live acoustic request and taps Stop during actual spoken playback. It verifies playback and recording end, camera preview and listening intent clear, and Bob stays stopped. It temporarily sets audible media/speech volumes, then restores the previous values. Use `bobFixtureVoice` for a known installed fixture voice.

For camera interruption and permission recovery on an unlocked physical test phone already listening in camera mode, run `scripts/verify-device-recovery.py --serial <serial>`. It temporarily denies only Bob's camera access, checks the Russian recovery UI and retained source, restores access, revokes the Android camera permission, and checks persistence across process death. It restores the permission and prior camera app-op in `finally`, then relaunches Bob. Do not run it while someone is using Bob.

For **live** transcription with sample Russian speech, export the shared token as `BOB_BEARER_TOKEN`, then run `scripts/smoke-backend.py russian.wav image.jpg --width 640 --height 480 --url http://<tailscale-ip>:18787`. The WAV must be 16 kHz mono PCM16.

## Primary references

- [Android MediaProjection lifecycle and consent](https://developer.android.com/media/grow/media-projection)
- [CameraX camera enumeration and configuration](https://developer.android.com/media/camera/camerax/configuration)
- [Vosk Russian model and license](https://alphacephei.com/vosk/models), [Vosk Android library](https://github.com/alphacep/vosk-api)
- [Android TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)
- [OpenAI transcription](https://developers.openai.com/api/docs/guides/speech-to-text): `gpt-transcribe` uses `languages[]=ru`, not the older singular `language` field.
- [Codex non-interactive mode](https://learn.chatgpt.com/docs/non-interactive-mode)

A reproducible synthetic audio/JPEG sample is described in [the fixture notes](docs/fixtures/README.md).


Bob 0.5.1 uses a native conversation-first interface without a conversation title bar. Swipe the bottom action strip to center a photo, video, microphone or keyboard tool and see its short Russian command; tap the centered icon to act. The hint floats above the strip and disappears after three seconds. Moving focus never starts capture. The central voice action distinguishes asleep, listening and fully stopped states. **«Боб, фото»**, **«Боб, видео»**, **«Боб, стоп видео»**, **«Боб, текст»**, **«Боб, устройства»**, **«Боб, диалоги»**, **«Боб, медиа»** and **«Боб, конфигурация»** work while awake; the earlier longer commands remain accepted.

Swipe left across the conversation or tap the handle on the right edge to open the navigation menu for Configuration, Dialogs, Media and Devices. Swipe right, tap outside, press its close button or use Android Back to dismiss it. Stop/Start and the current listening/activity state remain available in the menu. Configuration groups recognition, voice, recording limits and server access; changes require explicit save. Devices keeps photo and video selectors independent. OBD-II is marked unavailable. Dialogs supports search, status filters, creation, selection and exact-target close/delete. Media uses actual local thumbnails and video playback, with attach, rename, send and delete actions on its detail screen. Attaching does not upload; sending confirms the target conversation. Dark mode follows Android.
