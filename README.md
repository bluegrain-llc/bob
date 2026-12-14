# GarageAid — hands-free workshop assistant with a camera and screen

The app starts with **Personal** or **Workshop** task views. Switch in Settings →
App view without losing saved work. Cars, diagnostics, metrics, media and local
worklogs work with touch controls; paid AI uses the same task screens through the
app-bar Talk control. Conversations are in Library. See the [workbench design and
native rollout notes](docs/design/workbench.md) for account access and local-data
boundaries.

Android application ID: **`com.bluegrain.garageaid`**. See [Play Console signing and verification](docs/play-console.md) before building the first store release.

[Automatic signed releases](docs/releases.md) build and publish APK, AAB and Linux backend/catalog downloads from version tags using the GitHub Actions `release` environment.

GarageAid defaults to English throughout the interface, offline speech recognition, local speech synthesis, and AI replies. First launch asks you to choose the spoken helper name: **Garage Aid**, **Max**, **Sam**, **Jack**, or **Bob**. You can change it under **Settings → Helper name**. Examples below use the default name.

The Android package has changed from `dev.bob.assistant`. Android installs GarageAid separately; it cannot automatically read the former app's private preferences or local media. Keep the old app installed until any local-only files you need have been preserved. The backend accepts legacy `BOB_*` environment variables when their `GARAGEAID_*` replacements are absent, and reuses existing default conversation storage. `android/bob.properties` remains a private build-configuration fallback; running `scripts/configure.py` writes the new `android/garageaid.properties` without rotating an existing token. `backend/bob-models.json` remains a compatibility alias for configured deployments.

Android 11+ (Kotlin / Compose / CameraX / foreground service) and a Rust backend (Axum / Tokio / SQLite). After setup GarageAid starts **Asleep**, with local wake detection and closed capture resources. Say **«Garage Aid, wake up»**, then ask follow-up questions without repeating his name. **«Garage Aid, sleep»** cancels conversational work and preserves the selected dialog. **Stop** shuts down the microphone and service. While awake, Vosk also listens during replies, photo capture and video recording. Each completed ask uses the normal AI pipeline and can interrupt a spoken reply. Video keeps recording; its AI replies stay on screen.

Waking prepares dialog synchronization and the WebSocket in the background while you speak. Local commands stay available when the backend is slow or offline. Preparation expires after five seconds and is cancelled when the dialog changes or work is cancelled.

Use **Files** in the navigation menu to manage saved files through Android Files, including bulk selection, sharing and deletion. The conversation paperclip attaches images, videos, PDFs and UTF-8 text files through the system picker; files remain local until you send a question. See [file support and limits](docs/dialogs-and-media.md#system-files-and-document-attachments).

Dialogs and messages persist. Photos and camera videos with microphone audio are saved in a private local library; direct local capture uploads nothing. Say **«Garage Aid, take photo»**, **«Garage Aid, start recording video»**, or **«Garage Aid, stop recording»**. Local Vosk routes these commands before the selected conversational transcriber, even without a backend connection. Saved files can be sent explicitly: **«Send the last photo and explain what it is»**. Questions about a photo in the current dialog let the model reopen that same image with `media.view_photo`, without another capture. While awake, the model can use `capture.photo` when the request needs a fresh view: **«Look at what I am pointing to»** causes a fresh photo to be captured and returned to the model before it answers. Model tools `capture.video_start` and `capture.video_stop` control local recording too. **«Garage Aid, look, what part is this?»** also goes through the model so it can choose an existing photo or a fresh view.

See [dialogs, media, configuration, and API details](docs/dialogs-and-media.md) and [verification](docs/verification.md).

Source: [bluegrain-llc/bob](https://github.com/bluegrain-llc/bob).

## Run the backend

OBD model discovery and individual car registration now use server data. Shared
knowledge stays under `GARAGEAID_DIAGNOSTICS_ROOT`; private capture data uses
`GARAGEAID_DIAGNOSTICS_DATA_ROOT`. See [vehicle provisioning and migration](docs/vehicle-provisioning.md)
for storage boundaries, adding models/cars without another APK release, and
the remaining reader/decoder limits.

[Car knowledge packages](docs/car-knowledge-packages.md) download diagnostic
definitions and related OBD information once, reuse shared engine/transmission
components, check installed packages for updates, and support private package
issue reporting from Vehicles or AI.

Requires Rust, a logged-in Codex CLI supporting `--ignore-user-config` and `--ephemeral`, and Tailscale on the server. The phone needs Tailscale for a private tailnet address; it can use a public HTTPS endpoint without Tailscale or ADB forwarding. An OpenAI API key is optional for cloud transcription (`gpt-transcribe`) or the direct OpenAI conversational provider. Codex is authenticated independently from transcription. The API key stays on Linux.

Conversational turns also require `--strict-config`, `model_instructions_file` and the settings in [GarageAid's invocation profile](backend/src/codex_profile.txt). Codex 0.171.0 was verified with this profile. Unsupported settings fail the request; they do not silently restore the coding-agent prompt. The [latency notes](docs/latency.md) include phone measurements and opt-in provider comparisons.

The conversation profile explicitly selects `gpt-6.1-terra`, reasoning effort `none`, and service tier `fast`. Pinning the tested model prevents CLI upgrades from selecting a default incompatible with `none`. Fast mode uses the premium processing tier and requires model/account support. Transcription and credentials are unchanged.

Set `GARAGEAID_CODEX_TRANSPORT=app-server` in private `backend/.env` to reuse a persistent Codex runtime for conversational turns. This Linux path requires `bwrap`, usable user namespaces, Codex 0.171.0's app-server protocol, and an existing readable `$CODEX_HOME/config.toml` (normally `~/.codex/config.toml`). It mounts an auth-only configuration and hides user rules/skills/instructions without editing them. Each model step still receives a fresh ephemeral thread and bounded application-owned history. Backend startup and wake synchronization can initialize the runtime in the background with a five-second deadline; initialization starts no model turn. Cancellation or a failed protocol exchange kills the runtime and its descendants; a later explicit request can start a new one. There is no automatic model-request retry. `GARAGEAID_CODEX_TRANSPORT=exec`, the default, retains the previous subprocess implementation. `/v1/ask` always uses that compatibility path. See [the live transport comparison](docs/latency.md#experiment-7-persistent-isolated-codex-runtime).

With that transport, `GARAGEAID_CODEX_CACHE_ROUTING=template` optionally forks each fresh ephemeral thread from one immutable, empty metadata template. The template contains GarageAid's static instructions and no conversation content; SQLite remains the source of selected history. This gives Codex 0.171.0 a stable cache-routing key across model steps. The path-based fork/rollout format is version-sensitive and fails closed on an unsupported or non-ephemeral response. The default `thread` setting retains independent thread creation. Set it back to `thread` and restart the backend to roll back without changing dialogs. See [the backend and physical-phone measurements](docs/latency.md#experiment-10-share-cache-routing-without-sharing-dialogs).

`GARAGEAID_CODEX_PREPARE_THREAD=true` optionally prepares one empty ephemeral thread at startup/wake and after each completed model step. Codex can establish its upstream WebSocket and prewarm static instructions before the next question arrives. The thread has a private working directory, contains no dialog data, is consumed once, and expires after 30 seconds without generating an answer. A model change discards mismatched preparation. Preparation has the same five-second background bound; cancellation or invalid RPC output retires the process. No artificial wait is added before returning an answer. The default is `false`; unset it or set `false` and restart to roll back. See [transport verification and measured preparation costs](docs/latency.md#experiment-19-verify-upstream-transport-and-prepare-empty-threads).

`GARAGEAID_CODEX_MODEL_CATALOG=/absolute/path/to/backend/garageaid-models.json` optionally loads the included Terra metadata profile for Codex 0.171.0. It removes native coding tools from model requests while preserving GarageAid's structured photo/video, dialog, configuration and media tools. The backend snapshots the deployment-owned JSON into its private runtime, mounts it read-only and disables unused collaboration/skill instructions. GarageAid's instructions, model choice, Fast/none settings, sandbox, authentication and tool validation still apply. Include accurate metadata for additional models when maintaining a custom catalog; the example covers Terra. A missing, invalid or oversized catalog fails without falling back to another profile. Restart after changes; unset this variable and restart to restore the bundled Codex catalog. Conversational configuration cannot change the catalog path or contents. The exec and `/v1/ask` paths do not use it.

`GARAGEAID_CONVERSATION_PROVIDER=openai` optionally uses the direct OpenAI Responses API with `OPENAI_API_KEY` in private `backend/.env`, independently of the Codex login. `GARAGEAID_OPENAI_MODEL=gpt-5.4-mini` is the tested default; `GARAGEAID_OPENAI_SERVICE_TIER=fast` requests Fast processing (`default` is also allowed). GPT-5/6 models must accept reasoning effort `none`; unsupported combinations fail without fallback. Typed strict app functions and `garageaid_answer` map into the common envelope. Rust requires one complete call, validates parameter names/types and duplicate keys, and runs the existing authenticated app tools. Unavailable capture functions are omitted. Requests are stateless (`store:false`, explicit bounded history and selected images, no remote conversation/previous response); the backend reuses HTTPS connections and launches no CLI. Partial, refused, mixed, multiple-function and invalid outputs fail without retries. Cancellation discards unfinished results; provider-side computation/billing may continue. `GARAGEAID_ALLOWED_OPENAI_MODELS` permits additional user model choices; revalidate their tools/vision, as Nano and older Mini tests retained failures. API usage follows the API account's billing. Codex remains the default, and switching back requires no dialog migration. See [the direct API comparison and its limits](docs/latency.md#experiment-20-smaller-models-through-the-direct-openai-api).

`GARAGEAID_CONVERSATION_PROVIDER=deepseek` optionally sends conversational turns directly to DeepSeek Flash with `DEEPSEEK_API_KEY` in private `backend/.env`. Thinking is disabled. The backend reuses its HTTPS connection pool and sends only GarageAid's explicit bounded history, instructions and selected images/video frames; it starts no Codex process for these turns. A forced strict function returns the existing GarageAid answer/action envelope. Rust checks the complete response before using the same authenticated tool executor, confirmations and cancellation guards. Truncated or invalid responses fail without retries or provider fallback. Cancelling stops waiting and discards the answer; it does not promise to stop provider-side billing/computation. Direct local capture remains offline. The default provider is `codex`; `/v1/ask` always retains Codex. Change the provider and restart to roll back without migrating dialogs.

For Flash, `GARAGEAID_DEEPSEEK_OUTPUT=split` optionally uses separate strict `garageaid_answer(answer)` and `garageaid_action(tool,arguments)` functions to generate fewer output tokens. The backend requires one complete call, converts it to the same validated envelope and executes app actions through the existing guards. `envelope` remains the default and explicit rollback; there is no automatic protocol fallback. Pro always uses its JSON protocol. See [the paired API measurements and visual limits](docs/latency.md#experiment-18-shorter-deepseek-function-results).

`GARAGEAID_DEEPSEEK_MODEL` selects `deepseek-flash` (default, text/images) or `deepseek-v4-pro` (text only). Pro can answer text and control video recording, but cannot analyze photos/video frames. Pro uses explicit JSON output with complete local validation, after its forced-function mode proved unreliable. Invalid responses are rejected without retries. See [model quality limits](docs/latency.md#experiment-15-selectable-providers-and-model-quality-limits). Image sends fail clearly before contacting Pro, and model-requested photo capture is disabled; there is no hidden switch to Flash. Direct local capture still works. `GARAGEAID_ALLOWED_MODELS` applies to Codex. `/v1/configuration` reports `provider`, `effective_model`, and any `inactive_model_override`. An incompatible saved model is preserved for rollback and excluded from active settings. Proposals are revalidated at application time. Provider choice, endpoints and credentials remain deployment settings outside conversational configuration. API use follows the configured account's billing; a CLI Google login does not supply a Gemini API key. See [paired provider timings](docs/latency.md#experiment-14-deepseek-through-the-same-backend-orchestration).

Backend provider/model choices are explicit and never fall back to a different account:

| `GARAGEAID_CONVERSATION_PROVIDER` | Model setting/default | Authentication | Image/video-frame answers |
|---|---|---|---|
| `codex` | `GARAGEAID_CODEX_MODEL` / conversational profile | Existing Codex login | Yes |
| `openai` | `GARAGEAID_OPENAI_MODEL` / `gpt-5.4-mini` | `OPENAI_API_KEY` | Yes for the tested model |
| `deepseek` | `GARAGEAID_DEEPSEEK_MODEL=deepseek-flash` or `deepseek-v4-pro` | `DEEPSEEK_API_KEY` | Flash only |
| `gemini` | `GARAGEAID_GEMINI_MODEL=gemini-3.5-flash-lite`; e.g. `gemini-3.6-flash` | `GEMINI_API_KEY` | Yes |
| `claude` | `GARAGEAID_CLAUDE_MODEL=claude-haiku-5-5` | Existing local Claude CLI login | Yes |

Gemini uses the [Interactions API](https://aistudio.google.com/api-reference/interactions-api/create-interaction), an explicit output schema, `store:false`, and Minimal effort for Flash Lite/3.6 Flash or Low for other selected models. It sends the same bounded history and validated images through a pooled HTTPS connection. It supplies no remote agent, native tools or continuation ID. Set `GARAGEAID_ALLOWED_GEMINI_MODELS` to a comma-separated list to permit additional per-user model overrides. The adapter is covered by mock request-contract, photo, cancellation and failure tests; live Gemini API verification requires a separate API key. Antigravity's consumer Google login remains available to the comparison script and does not authenticate this API path.

Claude uses `GARAGEAID_CLAUDE_BIN` (default `claude`), Low effort, a private temporary working directory and one new CLI process per model step. Native tools, MCP, hooks, slash commands, user settings and native session persistence are disabled. Explicit images travel on stdin with the question. After validating a successful terminal structured result, GarageAid terminates the single-use process group, drains already-written output and reaps the child before using the existing app tool executor. This avoids the CLI's graceful shutdown delay while still rejecting malformed or duplicate trailing output. Cancellation/timeout kills the process group and discards unfinished output. Native CLI startup and any internal retries remain inside the 90-second step / 150-second turn deadlines. Set `GARAGEAID_ALLOWED_CLAUDE_MODELS` to permit additional per-user choices. The API keys for other providers are removed from the child environment; an Anthropic API key is not used as a fallback.

```sh
python3 scripts/configure.py
# Optional cloud transcription: set OPENAI_API_KEY in backend/.env, never in the APK.
codex login status
cargo build --locked --release --manifest-path backend/Cargo.toml
cd backend
./target/release/garageaid-backend
```

Configuration generates a random shared bearer token in ignored, private `backend/.env` and copies only that token and the phone-facing endpoint into ignored `android/garageaid.properties`. The default port is **18787**. The backend binds to the specific Tailscale IP, not all interfaces. Existing keys/tokens and the configured phone URL are preserved by the configuration script. Use `python3 scripts/configure.py --server-url https://your-host.your-tailnet.ts.net/bob` to target a public HTTPS base path after publishing it with [Tailscale Funnel](https://tailscale.com/docs/reference/tailscale-cli/funnel). HTTP and WebSocket requests retain that base path and the bearer token. `GARAGEAID_CODEX_MODEL` optionally overrides the conversational profile's model; an override must support the profile's reasoning and tier settings. The legacy `/v1/ask` path retains its CLI-default behavior.

When changing only the address of the same backend, `previousServerUrls` in private `android/garageaid.properties` declares the old saved addresses to migrate once on upgrade. The app preserves the original local account namespace, selected dialog, drafts and media rather than opening an empty library for the new URL. `configure.py --server-url` retains the previous configured default in that list; add any device-specific loopback address explicitly. Unlisted custom servers stay unchanged, and different tokens retain separate namespaces. Declare aliases only for the same authenticated backend.

For persistent operation, adapt [the user systemd service](docs/garageaid-backend.service.example), place it in `~/.config/systemd/user/`, then enable it with `systemctl --user enable --now garageaid-backend`. Use a dedicated OS account for a broader deployment: Codex's read-only sandbox prevents writes, but does not isolate the account's readable files. GarageAid excludes user runtime configuration/rules and gives each model step a private directory and ephemeral context. The application's selected SQLite dialog supplies bounded history; Codex sessions are not the history store. Set `GARAGEAID_DB_PATH` to a private durable SQLite path. The default is beside `GARAGEAID_WORK_ROOT`, whose default is `$XDG_DATA_HOME/garageaid/requests` or `~/.local/share/garageaid/requests`.

## Build and install

Requires JDK 17, Android SDK Platform 36, Build Tools 35/36, and `adb`. Set `ANDROID_HOME` or `android/local.properties` to your SDK. The build script prefers the installed Ubuntu JDK 17; set `GARAGEAID_JAVA_HOME` to choose another JDK 17 installation. `scripts/build-apk.sh` downloads and verifies `vosk-model-small-ru-0.22` and bundles it in the APK; it is never downloaded on the phone.

```sh
scripts/build-apk.sh
adb install -r artifacts/garageaid-debug.apk
adb shell am start -n com.bluegrain.garageaid/.MainActivity
```

For a preview APK, run `scripts/build-distribution-apk.sh`. It includes the server
address and app access token from private `android/garageaid.properties` (or legacy
`bob.properties`), verifies the connection defaults, and writes a debug-signed APK
under `artifacts/releases/`. Fresh installs connect without entering server settings.
Release APKs and AABs include the same defaults. Build environment variables
`GARAGEAID_APP_SERVER_URL`, `GARAGEAID_APP_BEARER_TOKEN` and optional
`GARAGEAID_APP_PREVIOUS_SERVER_URLS` override the properties file; the
[signed release workflow](docs/releases.md) uses these inputs.

Use `scripts/build-distribution-apk.sh --unconfigured` to explicitly create a
preview with empty connection defaults for users who supply their own server.
`-PgarageaidDistribution=true` retains this unconfigured mode for CI builds.

On phones, GarageAid stays in portrait when the device is turned. Large screens
(`sw600dp` and above) retain normal orientation behavior.

Open GarageAid with the phone unlocked. First-run setup is an illustrated assistant guide: choose a helper name, one shared photo/video camera, permissions and recording limits, ask contextual questions, then review. Server access and Gemini are preselected. Finishing does not start listening; use the microphone action when ready. Progress survives interruption. See the [binding setup and camera contract](docs/design/onboarding.md).

Phone camera IDs come from CameraX. Connected UVC USB cameras are also listed directly, including on phones that do not expose them through CameraX. Use **Devices → Photo and video camera**, save one shared default, then press **USB camera access** if needed and accept Android’s prompt. USB video uses the phone microphone and a supported camera resolution up to 1280×720. Reconnecting may require USB access again; duplicate identical camera models must be connected one at a time. UVC support uses [UVCAndroid](https://github.com/shiyinghan/UVCAndroid). Headset support remains parked; IP cameras are not implemented. Screen capture is photo-only with separate Android consent. AI receives actual capabilities and can inspect source-labeled supported views and switch the active camera. A used override persists for two minutes after last use; explicit AI/user selection applies immediately. Capture resources open on demand and close after a photo; the foreground service keeps recording alive when the activity leaves the foreground.

To choose transcription, open **Settings → Speech recognition** from the main menu. Saving stops GarageAid explicitly; finish any video first. **On phone (Vosk)** is the default recognizer for Local voice mode: the full English question is recognized locally, without audio uploads or transcription API charges. **Android (on device)** uses Android’s installed on-device English recognizer. This option requires Android 13+ and an available offline recognition service; use the displayed download control if its English model is missing. GarageAid supplies the already recorded clip so the immediately following question is preserved. The Android provider has no automatic network-recognition fallback. **OpenAI (paid)** sends the triggered audio through the backend to `gpt-transcribe`. Save the choice, then use the central microphone or **Continue** to restart. The choice persists through recreation and relaunch. Both local recognizers can make mistakes on part names and markings; there is no automatic paid fallback. Questions and explicitly selected attachments still go to the server/Codex for answers. Capture and library operations remain local.

Fresh installs automatically prefer Gemini for combined Google voice input, AI answers and speech output. Run the separate `garageaid-live-voice` binary alongside the API. Both processes need the same `GARAGEAID_LIVE_VOICE_SOCKET` path in a private directory. The worker needs `GEMINI_API_KEY` (or `GOOGLE_API_KEY`) and accepts optional `GARAGEAID_GEMINI_LIVE_MODEL` and `GARAGEAID_GEMINI_LIVE_VOICE`. For local development both binaries read private `backend/.env` when started from `backend/`. Build them together with the backend build command above. Run `./target/release/garageaid-live-voice` in a second terminal. The app's availability check verifies that the API can reach the worker. A real turn verifies Google credentials and quota.

Advanced users can switch to **Local voice** in **Settings → GarageAid voice** to use the local recognizer, conversational provider and Android speech output. Finish video before changing providers. See [Live voice monitoring and troubleshooting](deploy/gcp/README.md#live-voice-monitoring).

Gemini Live receives the completed question's original audio, generates the answer and streams 24 kHz speech through GarageAid's authenticated server connection. It needs no OpenAI account or installed Android TTS voice. Wake words and local controls stay on the phone. Each question uses one short-lived Google Live session, including any validated photo/tool exchange; bounded dialog history is restored from SQLite. Microphone audio is not continuously streamed while idle. Fresh installs prefer Gemini automatically; unavailable Gemini falls back to bundled Vosk recognition with a visible status. Failed turns retain drafts without replaying device actions; subsequent questions can recover Gemini. Answers during video recording stay on screen. See [the Live voice contract](docs/dialogs-and-media.md#gemini-live-voice-060).

If APK defaults are absent, enter the server URL and shared token under **Settings**. HTTP is accepted only for Tailscale IPv4 or loopback; use HTTPS for other addresses. HTTP over Tailscale travels inside its encrypted tunnel. Configured APKs and AABs include the app access token; AI provider keys stay on the backend. Existing saved server settings take precedence over baked-in defaults. Backups/device transfers are disabled for private settings.

In Local voice mode, GarageAid checks English TTS voice availability before opening the microphone. If voice data is missing, install **English (United States)** through the displayed setup control, then press **Continue**. A local voice is preferred. Voice engines requiring network access can still fail at playback; the written answer remains visible.

Answers use Android's assistant audio channel. GarageAid uses [Android's matching volume stream](https://developer.android.com/reference/android/media/AudioAttributes#getVolumeControlStream()) for both hardware volume keys and mute checks; on some phones assistant speech has a separate volume from music. With GarageAid open, the volume keys control spoken answers. If that volume is muted, GarageAid keeps the written answer, displays English volume instructions, and resumes listening.

Screen mode creates one MediaProjection virtual display per consent session and resizes it on rotation/content resize. Android can stop sharing (locking the phone can do this on recent Android versions). GarageAid retains **Screen**, releases recording, and offers **Continue** for fresh consent. Camera/microphone loss similarly pauses with English recovery instructions. Network/agent failures show English errors and resume wake detection for the next question. **Stop**, including the notification action, cancels the request, stops TTS, and releases microphone, camera/projection, and wake lock.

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

Send exactly one of `audio` or `transcript`; both, neither, duplicate fields and invalid media are rejected. Text requests skip the transcription service entirely and work without an OpenAI key. Success: `{request_id, transcript, answer, timings_ms: {transcription, codex, total}}`. For local text, server `transcription` is zero; phone decoding time is outside server timings. Errors: `{error: {code, message}}`, with English messages. A global one-request permit rejects overlapping work with HTTP 409. Upload plus processing is bounded at 150 seconds; cloud transcription at 45 seconds and Codex at 90 seconds. No automatic upload retry can duplicate a spoken request. `/healthz` is a basic liveness endpoint, not proof of upstream account access.

The microphone uses one AudioRecord stream. While asleep a restricted English wake grammar proposes candidates, followed by complete-utterance local confirmation. While awake Vosk first checks complete utterances for local commands; ordinary speech defaults to Gemini AI, with automatic bundled Vosk recognition when Gemini is unavailable. Android on-device and OpenAI remain advanced explicit options. Silence endpointing and the 20-second utterance limit remain. Processing accepts local cancellation, and TTS suspends recognition until its acoustic tail drains.

Photos and cleaned recordings persist in app-private files with a Room index. The backend stores user-scoped dialogs, messages, tool audit results, configuration revisions and attachment references in SQLite. Image bytes remain temporary on the server. Configured builds carry the selected backend's app access token, which recipients can extract from the package. No credentials, configured APKs, recordings or private databases belong in Git.

## Verification

```sh
cargo test --locked --manifest-path backend/Cargo.toml
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
JAVA_HOME=/path/to/jdk17 android/gradlew -p android testDebugUnitTest lintDebug
JAVA_HOME=/path/to/jdk17 android/gradlew -p android connectedDebugAndroidTest
```

JVM tests and lint do not require the speech model. Before building or installing APKs, run `scripts/fetch-model.sh`; asset packaging checks model presence even when build outputs are cached.

The new session/media verification is described in [the current verification notes](docs/verification.md#04-dialogs-and-local-media--2026-12-05). The older opt-in service flows below target the 0.3 independent-image pipeline and require updated interaction steps for 0.4. Direct provider and compatibility tests remain supported.

The Rust suite uses a local transcription HTTP stub and executable Codex fixture to test multipart media, English Unicode, auth, input rejection, concurrency, repeated requests, upstream errors, agent timeout, and cleanup. It also proves local text requests never call transcription, work without an API key, and reject audio/text mixtures. The JVM suite tests phrase boundaries, chronological pre-roll, silence endpointing, and the hard recording limit. Debug builds also include non-exported capture harnesses used to test real MediaProjection consent and resizing without requiring a TTS engine. Device tests synthesize English audio using the installed TTS engine and feed the actual bundled native Vosk recognizer. See [verification notes](docs/verification.md) for historical hardware checks and known limits. Earlier Russian acoustic measurements do not validate the new English model.

`AndroidSpeechDeviceTest` with `-e garageaidAndroidSpeech true` downloads the native English model if needed, decodes the existing prerecorded clip, checks repeated requests and silence recovery, and monitors for unexpected microphone recording. `ServiceDeviceTest#androidQuestionsReachLiveCodexWithoutCloudTranscription` with `-e garageaidAndroidE2E true -e garageaidLiveE2E true -e garageaidFixtureVoice <installed-English-voice> -e garageaidFixtureRate 0.85` exercises the native provider in the hands-free camera pipeline. These opt-in tests need a compatible device; model installation needs internet access.

`LocalTranscriptionDeviceTest` checks full-vocabulary English dictation, finalized segments, silence errors, and decoder independence. Add `-e garageaidSettingsE2E true` for the settings UI, saved providers (including Android when its English model is ready), recreation, and Cancel. `SpeechUploadDeviceTest` inspects actual HTTP bytes: local mode sends text without audio; cloud mode sends audio without text. `ServiceDeviceTest#localQuestionsReachLiveCodexWithoutCloudTranscription` with `-e garageaidLocalE2E true -e garageaidLiveE2E true -e garageaidFixtureVoice <installed-English-voice>` checks two hands-free camera requests with local dictation, live Codex, playback, recreation, and Stop. This opt-in test temporarily sets audible fixture/answer volumes and restores them afterward. Existing service tests explicitly select cloud mode for regression coverage and restore the prior mode afterward.

For the optional acoustic service test with **real Codex** but **fixture transcription**, unlock the phone and run:

```sh
cargo run --locked --manifest-path backend/Cargo.toml --example fixture_server
# In another terminal:
adb reverse tcp:18788 tcp:18788
adb shell pm grant com.bluegrain.garageaid android.permission.RECORD_AUDIO
adb shell pm grant com.bluegrain.garageaid android.permission.CAMERA
adb shell pm grant com.bluegrain.garageaid android.permission.POST_NOTIFICATIONS
android/gradlew -p android assembleDebugAndroidTest
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.bluegrain.garageaid.ServiceDeviceTest -e garageaidServiceE2E true com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
```

By default this test plays wake phrases from the phone speaker; acoustic coupling and pronunciation depend on the device and installed voice. Set audible media volume first. Add `-e garageaidFixtureVoice <installed-voice-name>` for a repeatable acoustic fixture; Choose an English voice installed on the test phone. Add `-e garageaidManualInput true` to wait for speech from a person. Add `-e garageaidLiveE2E true` to use the configured live URL/token instead of the fixture. It checks two requests without restarting, activity recreation, English answers/playback completion, and resource release. Use `ServiceDeviceTest#screenSharingRoundTripsAndRotation` with `-e garageaidScreenE2E true` for the screen equivalent, including consent and a red English-labelled panel. The fixture server binds only to loopback and has a public test token; it is never a production fallback. Remove the forwarding afterward with `adb reverse --remove tcp:18788`. After fixture testing, use the opt-in live `NetworkDeviceTest` to replace retained localhost test settings with the configured Tailscale URL/token.

`MicrophoneDeviceTest` with `-e garageaidAcousticMic true` exercises both wake phrases, four rejection phrases, endpointing, pause during GarageAid's own voice, and automatic listening resumption through the actual microphone. `FailureDeviceTest` checks English network errors; `-e garageaidMutedTts true` temporarily mutes the actual speech stream to check the English volume instructions. `-e garageaidVolumeKeys true` checks hardware volume keys and, on phones with a separate assistant stream, verifies speech still plays when music is muted. These volume tests restore previous settings. `ServiceDeviceTest#failedRequestReturnsToHandsFreeListening` with `-e garageaidNetworkRecovery true -e garageaidLiveE2E true` checks a failed request followed by a successful voice request without a tap. Acoustic fixtures need audible media volume and can use `garageaidFixtureVoice`; GarageAid's own speech uses the assistant channel.

`ScreenRecoveryDeviceTest` with `-e garageaidScreenRecovery true` checks Android ending GarageAid's projection when a second consented capture starts. It verifies English Resume instructions, stopped microphone capture, retained source, and fresh consent returning GarageAid to listening. It restores the prior source and listening intent; relaunch GarageAid after instrumentation exits.

`ServiceDeviceTest#stopDuringAnswerReleasesCaptureAndPlayback` with `-e garageaidStopE2E true -e garageaidLiveE2E true` makes a live acoustic request and taps Stop during actual spoken playback. It verifies playback and recording end, camera preview and listening intent clear, and GarageAid stays stopped. It temporarily sets audible media/speech volumes, then restores the previous values. Use `garageaidFixtureVoice` for a known installed fixture voice.

For camera interruption and permission recovery on an unlocked physical test phone already listening in camera mode, run `scripts/verify-device-recovery.py --serial <serial>`. It temporarily denies only GarageAid's camera access, checks the English recovery UI and retained source, restores access, revokes the Android camera permission, and checks persistence across process death. It restores the permission and prior camera app-op in `finally`, then relaunches GarageAid. Do not run it while someone is using GarageAid.

For **live** transcription with sample English speech, export the shared token as `GARAGEAID_BEARER_TOKEN`, then run `scripts/smoke-backend.py english.wav image.jpg --width 640 --height 480 --url http://<tailscale-ip>:18787`. The WAV must be 16 kHz mono PCM16.

## Primary references

- [Android MediaProjection lifecycle and consent](https://developer.android.com/media/grow/media-projection)
- [CameraX camera enumeration and configuration](https://developer.android.com/media/camera/camerax/configuration)
- [Vosk English model and license](https://alphacephei.com/vosk/models), [Vosk Android library](https://github.com/alphacep/vosk-api)
- [Android TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)
- [OpenAI transcription](https://developers.openai.com/api/docs/guides/speech-to-text): `gpt-transcribe` uses `languages[]=ru`, not the older singular `language` field.
- [Codex non-interactive mode](https://learn.chatgpt.com/docs/non-interactive-mode)

A reproducible synthetic audio/JPEG sample is described in [the fixture notes](docs/fixtures/README.md).


GarageAid 0.5.1 uses a native conversation-first interface without a conversation title bar. Swipe the bottom action strip to center a photo, video, microphone or keyboard tool and see its short English command; tap the centered icon to act. The hint floats above the strip and disappears after three seconds. Moving focus never starts capture. The central voice action distinguishes asleep, listening and fully stopped states. **«Garage Aid, photo»**, **«Garage Aid, video»**, **«Garage Aid, stop video»**, **«Garage Aid, text»**, **«Garage Aid, devices»**, **«Garage Aid, conversations»**, **«Garage Aid, media»** and **«Garage Aid, settings»** work while awake; the earlier longer commands remain accepted.

Swipe left across the conversation or tap the handle on the right edge to open the navigation menu for Configuration, Dialogs, Media and Devices. Swipe right, tap outside, press its close button or use Android Back to dismiss it. Stop/Start and the current listening/activity state remain available in the menu. Configuration groups recognition, voice, recording limits and server access; changes require explicit save. Devices uses one shared camera default for photos and video. The active camera is retained for two minutes after last use; explicit user/AI selection applies immediately. AI can list supported cameras, inspect source-labeled views and select a camera. OBD-II offers a user-triggered standard snapshot through Wi-Fi/TCP, Bluetooth Classic SPP or the named OBDLink CX BLE profile, local retention and a separate owner-authenticated upload. Dialogs supports search, status filters, creation, selection and exact-target close/delete. Media uses actual local thumbnails and video playback, with attach, rename, send and delete actions on its detail screen. Attaching does not upload; sending confirms the target conversation. Dark mode follows Android.

## Diagnostic knowledge catalog

The [Android acquisition workflow and completion audit](docs/obd-acquisition.md)
documents current adapter profiles, selected-ECU reads, private failure reports
and software validation limits. The [OBD test cutoff](docs/obd-cutoff.md)
preserves the older preview instructions. Remaining diagnostic work is tracked
in [the GitHub epic backlog](docs/obd-backlog.md).

The [downloadable OBD script design](docs/design/obd-scripts/README.md) covers
Rhino, the Android bridge, adapter detection, signed updates and independent
script CI/CD. Downloadable bridge sources now have a dedicated
[repository](https://github.com/bluegrain-llc/garageaid-obd-bridges); native Android
code stays here. The isolated runtime, updater, hosting and release tooling are implemented behind a development flag. Production activation awaits trust provisioning and ARM64/hardware qualification; script-enabled release builds remain blocked.

The [diagnostic module](diagnostics/README.md) imports attributed vehicle metric definitions and model-year response evidence for common US vehicles from 2000 onward. Its offline MCP tools and GarageAid’s native diagnostics.query expose source lookup, decoding references and vehicle-year read candidates. Set GARAGEAID_DIAGNOSTICS_ROOT to the built artifact directory to enable backend lookup. Source presence and passing upstream examples do not establish all-engine compatibility or real-car validation. Android Devices → OBD-II provides explicit ECU discovery and a bounded, conditional 24-quantity TCP/Classic SPP/CX BLE/FTDI USB read and separate raw-reply upload; `diagnostics.query` with `phone_captures` retrieves authenticated-owner receipts and hash-checked originals. Other USB bridges, additional BLE profiles, continuous polling and ECU programming remain open. See [phone capture scope](diagnostics/README.md#android-wi-fitcp-standard-snapshot).

Toyota VIN source-candidate matching is now available through native AI/helper and offline MCP. It preserves missing targets and ambiguous matches across 7,437 source rules; a unique source candidate does not establish a model year, engine or installed ECU. See [usage and limits](diagnostics/README.md#toyota-vin-source-candidates).

The standalone TCP ELM reader can retain immutable, vehicle-associated captures, optionally reading CAN calibration IDs/CVNs and advertised standard PID/readiness profiles before a measurement. Bob's `observations` query exposes bounded previews filtered by the authenticated owner; opt-in MCP tools recheck raw evidence and page full responses. Captures retain simulator/unverified origin and supplied vehicle claims. Per-ECU support and readiness stay separate; monitor completion is not an inspection-pass or health verdict. See [capture setup and limits](diagnostics/README.md#retaining-vehicle-and-ecu-observations).

For the complete retained identity, freeze-frame, faults/readiness and append-only history workflow, see [the diagnostic evidence walkthrough](docs/obd-diagnostic-history.md), including source prerequisites and runnable preparation checks.

Native AI/helper `diagnostics.phone_analysis` now interprets retained phone replies for24 reviewed Service01 quantities with owner/raw/source checks. Earlier same-address/protocol bitmap evidence gates selected values; source disputes and nulls remain visible. Android acquires these quantities only when the selected ECU's own support chain advertises them, and retains partial/cancelled evidence. See [owner phone-reading analysis](diagnostics/README.md#owner-phone-reading-analysis).

Selected older Honda proprietary framing/arithmetic and private ELM-emulator layouts now add47 source references. Native AI/helper can read the facts, and MCP can interpret four supplied read rows with source checks and explicit arithmetic variants. See [older Honda interpretation](diagnostics/README.md#older-honda-proprietary-supplied-reply-interpretation) for integer-division, overflow, hardware and fitment limits.

Native AI/helper and MCP can now discover exact Toyota source vehicle/install/category/route associations across10,789 regional vehicle records. Source vehicle IDs have no established model-year/engine mapping; missing and unrecovered routes remain explicit. See [Toyota vehicle discovery](diagnostics/README.md#toyota-source-vehicle-and-route-discovery).

Retained replies can be interpreted with explicitly selected, hash-pinned catalog formulas and saved as attributed candidates. Bob's owner-scoped `measurements` query exposes these values and blocking conditions; decoding does not establish engine/ECU fitment, a trusted measurement or vehicle health. See [formula binding and retained results](diagnostics/README.md#decoding-retained-measurements-with-pinned-formulas).

Historical Nissan ECM references now expose ten US 2003 Altima/Sentra QR25DE configurations and an exact reported-part-number matcher, with later manufacturer policy corrections and unknown equipment preserved. These references and limited DataScan vehicle claims are available through diagnostic reference/context lookup; they establish no current update eligibility or OEM metric binding. See [Nissan scope and limits](diagnostics/README.md#historical-nissan-ecm-configuration-references).

The diagnostic candidate audit now reports source/replay/transport gaps by US nameplate and year through AI and helper lookups. Reviewed OBDb year-filter unions are annotated in read candidates and retained results, with malformed source fields kept as issues. Unmeasured catalog readiness is explicitly unknown instead of a hardcoded zero; see [audit scope and remaining gaps](diagnostics/README.md#candidate-evidence-audit-and-unknown-coverage).

Catalog data preparation now proceeds independently of physical validation, which is deferred to live connections and user reports. The audit prepares 99.2% of imported read candidates; 50.7% of EPA-listed priority model-years have at least one prepared definition, including 9.6% for 2000–2007. These inventory measures do not establish complete module/engine coverage; the percentage target has been retired. AI and helper readiness queries expose the distinction.

Toyota hybrid extraction adds 38 Gen2 Prius measurement/count definitions, five compact detail-code fields and public-capture references from the MIT-licensed BETSY reader. Explicitly selected captures expose all decoded values to authenticated AI/helper queries; exact layouts, source-year claims and unresolved source issues stay visible. See [Toyota hybrid scope and usage](diagnostics/README.md#toyota-gen2-hybrid-measurements-and-compact-detail-pages).

Readiness lookups also inventory Subaru SSM, GM VPW and reader-profile definitions by their explicit source year claims, with ROM/profile counts, decode issues and unresolved year labels preserved. New Ford reader references retain 29 module-route claims with unknown year/session applicability. See [supplemental inventory and source quality](diagnostics/README.md#additional-sources-and-supplemental-definition-inventory).

The percentage coverage target has been retired. The [concrete US coverage plan](diagnostics/COVERAGE-PLAN.md) starts with 16 older vehicle/year cards across eight named vehicles, 24 conditional engine readings and explicit diagnostic/module deliverables. Physical validation remains deferred to live connections and reports. Selected ScanGauge engineering references now provide 83 Ford/GM recipes and an offline AI decoder. Six older Ford/GM cards expose conditional OEM references; Toyota/Honda gaps retain explicit source limits. See [recipe usage](diagnostics/README.md#selected-scangauge-ford-and-gm-recipes) and the [named matrix](diagnostics/COVERAGE-MATRIX.md).

Older Toyota cards now link ELMScan's public scope and adapter initialization requirements. AI can interpret supplied ELM parameter reports, and owner observations expose stored timing candidates to the helper app. Reports and version strings do not prove adapter capabilities. See [usage and evidence limits](diagnostics/README.md#older-toyota-app-research-and-supplied-adapter-parameter-reports).

Six older Toyota cards also retain selected engine-labelled ToCOM US module claims. A separate 2005 Corolla ISO9141 author report preserves unknown market/engine and decoder defects. These are AI/helper research references; they add no enhanced PIDs or guaranteed module compatibility. See the [concrete plan](diagnostics/COVERAGE-PLAN.md).

A new local Toyota catalog browser exposes exact source-category layout/scaling facts with explicit service, byte-order and conversion gaps. Four selected engine facts are available to AI/helper references; broader source search uses MCP. Source records do not count as prepared measurements or model-year support. See [setup and usage](diagnostics/README.md#older-toyota-local-source-layout-browser).

A separate Toyota P5 lane checks exact Service22 DID membership and calculates selected supplied responses, with explicit holds for unsupported or ambiguous definitions. Native AI/helper can now search and calculate through `diagnostics.toyota_did`, using hash-checked local sources; MCP remains available. Vehicle fitment and older P3/P4 decoding remain open. See [usage](diagnostics/README.md#toyota-p5-supplied-did-calculation).

Named cards now expose selected transmission-temperature source candidates on 17 exact checkpoints, alongside an audit of 2,555 retained enhanced-data candidates. AI can interpret supplied replies with an exact read-plan selector and route. Existing definitions, source-year examples and installed-vehicle compatibility remain distinct; see the [source-year matrix](diagnostics/COVERAGE-MATRIX.md#source-year-enhanced-data-audit).

The [coverage matrix](diagnostics/COVERAGE-MATRIX.md) now exposes all 48 planned year cards through AI/helper lookup, preserving 407 EPA configuration rows, shared formula audits, four source-review items and explicit workflow gaps. The source-verified core decoder retains original null policies and alternative arithmetic separately; these cards do not establish installed ECU support.

Historical GM Class2 monitor references now retain nine interpretation caveats, including engine/variant-specific replacement limits and invalid-value warnings. The offline matcher requires explicit source qualifiers and DTC-status claims; AI/helper lookup preserves those conditions. See [GM Class2 scope and usage](diagnostics/README.md#gm-class2-monitor-interpretation).

The diagnostic TCP reader now accepts selected legacy Mode 06 requests and retains per-ECU raw test/limit observations for AI and authenticated app lookup. The decoder keeps old TID/TLT-CID framing separate from CAN, with manufacturer interpretation, completion and checksum limits explicit. See [legacy Mode 06 usage](diagnostics/README.md#legacy-mode-06-observations); hardware validation and Android adapter transport remain pending.

GM's historical diagnostic-document library now adds year/category link and DTC page lookup, with two reviewed 2006 MAF-frequency criteria and explicit source contradictions. Offline supplied-sample comparisons preserve engine/equipment qualifiers and missing conditions; the helper exposes the attributed facts through reference lookup. See [GM document scope and usage](diagnostics/README.md#historical-gm-diagnostic-documents-and-maf-criteria). These references do not establish vehicle support or convert standard MAF g/s into sensor frequency.

GM GMLAN monitor handling now adds twelve reviewed CAN exceptions and owner-scoped raw monitor observations. Explicit source qualifiers and UAS IDs gate corrections; ambiguous IDs, equality warnings and raw values remain visible. See [GMLAN scope and usage](diagnostics/README.md#gm-gmlan-can-monitor-caveats-and-raw-observations). Validation uses generated replies and a TCP simulator, with no physical dongle/vehicle or programming test.

Standard emissions faults now have separate CAN-count and legacy-fragment interpretation, with raw per-ECU/category/negative states exposed to AI and the authenticated helper. Frame00 interpretation validates the PID/frame echo and applies the 24 reviewed core formulas while retaining storage-validity and source issues. See [fault and freeze-frame scope](diagnostics/README.md#classic-emissions-faults-and-freeze-frames). Current verification passes 333 Python tests, 14 focused backend checks and 59 source-backed MCP calls; physical validation remains deferred.

The [Montero/Traverse data release](docs/obd-priority-release.md) includes a self-contained Linux backend/catalog bundle, all 25 US year cards, source attribution and offline rebuild instructions.

Private OBD failure reports support explicit payload review, retained retry drafts,
scoped user outcomes and separately previewed redacted sharing. See
[the problem-report guide](docs/obd-problem-reports.md).
