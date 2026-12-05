# Боб — русский голосовой помощник с камерой и экраном

Android 11+ (Kotlin / Compose / CameraX / foreground service) and a Rust backend (Axum / Tokio). Choose a source, grant Android permissions, then say **«Боб, смотри, что это за деталь?»** or **«Боб, посмотри…»**. Bob captures the selected image at activation, transcribes the complete question in Russian locally with Vosk by default, asks the installed Codex CLI, speaks the answer in Russian, and resumes listening automatically. Android on-device recognition and OpenAI transcription are explicit alternatives in settings. Requests are independent.

Source: [bluegrain-llc/bob](https://github.com/bluegrain-llc/bob).

## Run the backend

Requires Rust, a logged-in Codex CLI supporting `--ignore-user-config` and `--ephemeral`, and Tailscale on both devices. An OpenAI API key with access to `gpt-transcribe` is optional and needed only for cloud transcription. Codex is authenticated independently from transcription. The API key stays on Linux.

```sh
python3 scripts/configure.py
# Optional cloud transcription: set OPENAI_API_KEY in backend/.env, never in the APK.
codex login status
cargo build --locked --release --manifest-path backend/Cargo.toml
cd backend
./target/release/bob-backend
```

Configuration generates a random shared bearer token in ignored, private `backend/.env` and copies only that token and the Tailscale endpoint into ignored `android/bob.properties`. The default port is **18787**. The backend binds to the specific Tailscale IP, not all interfaces. Existing keys/tokens are preserved by the configuration script. `BOB_CODEX_MODEL` optionally selects a model supported by your Codex account; the CLI's default is used otherwise.

For persistent operation, adapt [the user systemd service](docs/bob-backend.service.example), place it in `~/.config/systemd/user/`, then enable it with `systemctl --user enable --now bob-backend`. Use a dedicated OS account for a broader deployment: Codex's read-only sandbox prevents writes, but does not isolate the account's readable files. Bob ignores user runtime config/rules and creates an ephemeral Codex session in a private per-request directory. It does not resume a previous conversation.

## Build and install

Requires JDK 17, Android SDK Platform 36, Build Tools 35/36, and `adb`. Set `ANDROID_HOME` or `android/local.properties` to your SDK. The build script prefers the installed Ubuntu JDK 17; set `BOB_JAVA_HOME` to choose another JDK 17 installation. `scripts/build-apk.sh` downloads and verifies `vosk-model-small-ru-0.22` and bundles it in the APK; it is never downloaded on the phone.

```sh
scripts/build-apk.sh
adb install -r artifacts/bob-debug.apk
adb shell am start -n dev.bob.assistant/.MainActivity
```

Open Bob with the phone unlocked. Choose **Экран** or a listed camera; Android permissions and screen-sharing consent follow. Camera IDs, including external cameras, come from CameraX. USB cameras need Android/CameraX support; this is not a custom UVC driver. The selected source persists across activity recreation, backgrounding, and process recovery. The service keeps camera acquisition running when the activity leaves the foreground. It displays camera frames in Compose from the same CameraX analysis stream used for capture.

To choose transcription, press **Остановить → Настройки → Распознавание речи**. **На телефоне (Vosk)** is the default: the full Russian question is recognized locally, without audio uploads or transcription API charges. **Android (на устройстве)** uses Android’s installed on-device Russian recognizer. This option requires Android 13+ and an available offline recognition service; use the displayed download control if its Russian model is missing. Bob supplies the already recorded clip so the immediately following question is preserved. The Android provider has no automatic network-recognition fallback. **Через OpenAI (платно)** sends the triggered audio through the backend to `gpt-transcribe`. Save the choice and press **Продолжить**. The choice persists through recreation and relaunch. Both local recognizers can make mistakes on part names and markings; there is no automatic paid fallback. Images and recognized questions still go to the server/Codex for answers, so local transcription does not make Bob's answers offline.

If APK defaults are absent, enter the server URL and shared token under **Настройки**. HTTP is accepted only for Tailscale IPv4 or loopback; use HTTPS for other addresses. HTTP over Tailscale travels inside its encrypted tunnel. The debug APK contains the shared token when built with `bob.properties`; distribute it only to intended testers. Backups/device transfers are disabled for private settings.

Bob checks Russian TTS voice availability before opening the microphone. If voice data is missing, install **Русский (Россия)** through the displayed setup control, then press **Продолжить**. A local voice is preferred. Voice engines requiring network access can still fail at playback; the written answer remains visible.

Answers use Android's assistant audio channel. Bob uses [Android's matching volume stream](https://developer.android.com/reference/android/media/AudioAttributes#getVolumeControlStream()) for both hardware volume keys and mute checks; on some phones assistant speech has a separate volume from music. With Bob open, the volume keys control spoken answers. If that volume is muted, Bob keeps the written answer, displays Russian volume instructions, and accepts the next question after you raise the volume.

Screen mode creates one MediaProjection virtual display per consent session and resizes it on rotation/content resize. Android can stop sharing (locking the phone can do this on recent Android versions). Bob retains **Экран**, releases recording, and offers **Продолжить** for fresh consent. Camera/microphone loss similarly pauses with Russian recovery instructions. Network/agent failures show Russian errors and resume wake detection for the next question. **Остановить**, including the notification action, cancels the request, stops TTS, and releases microphone, camera/projection, and wake lock.

## API contract

`POST /v1/ask`, `Authorization: Bearer <shared-token>`, multipart fields:

| Field | Contents |
|---|---|
| `audio` | WAV, 16 kHz mono PCM16; 0.1–22 seconds, up to 800044 bytes |
| `transcript` | Alternatively, locally recognized text: nonblank UTF-8, up to 16000 bytes |
| `image` | JPEG, up to 6 MiB and 6 megapixels |
| `request_id` | UUID generated by the phone |
| `source` | JSON: `source_id` (`screen` or `camera:<id>`), `captured_at` (ISO timestamp), `width`, `height` |

Send exactly one of `audio` or `transcript`; both, neither, duplicate fields and invalid media are rejected. Text requests skip the transcription service entirely and work without an OpenAI key. Success: `{request_id, transcript, answer, timings_ms: {transcription, codex, total}}`. For local text, server `transcription` is zero; phone decoding time is outside server timings. Errors: `{error: {code, message}}`, with Russian messages. A global one-request permit rejects overlapping work with HTTP 409. Upload plus processing is bounded at 150 seconds; cloud transcription at 45 seconds and Codex at 90 seconds. No automatic upload retry can duplicate a spoken request. `/healthz` is a basic liveness endpoint, not proof of upstream account access.

The microphone uses one AudioRecord stream and a two-second PCM ring. Russian Vosk partial/final results with a small wake/rejection grammar trigger only complete wake phrases, including a short gap between «Боб» and «смотри». The same stream records the question until roughly 1.2 seconds of energy-based silence or 20 seconds after activation. In Vosk mode a full-vocabulary recognizer shares the loaded Russian model, decodes only that triggered clip, and joins finalized segments with the final result. The wake grammar is not used for question dictation. This simple endpointing needs real workshop-noise evaluation. Wake recognition and the ring are suspended/drained during processing and playback, then reset after the acoustic tail. Image compression runs separately while recording continues.

Media is held in phone memory. The server retains uploaded media only while processing; the JPEG and answer file are removed when the request succeeds, fails, or times out. A killed server process cannot run cleanup; use the service's process-group termination, and remove abandoned `request-*` directories in `BOB_WORK_ROOT` after an unclean machine shutdown before restarting. Codex subprocesses run without a shell, without transcription/bearer secrets in their environment, with a read-only sandbox and bounded lifetime; timeout/cancellation kills the process group. The server never logs media, transcripts, API keys, or tokens. Audio goes to OpenAI only in the selected cloud mode. Local mode uploads text and an image; idle audio stays on the phone in both modes.

## Verification

```sh
cargo test --locked --manifest-path backend/Cargo.toml
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
JAVA_HOME=/path/to/jdk17 android/gradlew -p android testDebugUnitTest lintDebug
JAVA_HOME=/path/to/jdk17 android/gradlew -p android connectedDebugAndroidTest
```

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
