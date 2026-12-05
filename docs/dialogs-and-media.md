# Dialogs and local media

Bob has two listening modes: **Спит** and **Слушает**. Thinking, speaking, recording and finalization are temporary activities. There is no inactivity timeout. On startup, upgrade and process recovery Bob enters Спит; selected dialog, settings, saved files and drafts survive. Unfinished requests are not replayed.

| Say while awake | Result |
|---|---|
| «Боб, спи» | Cancel work; keep the dialog; return to wake-only detection |
| «Начни новый диалог про тормоза» | Create and select an isolated dialog |
| «Найди разговор про генератор» | Numbered titles and dates; search also includes messages |
| «Переключись на второй» | Select a search result and reopen it if closed |
| «Заверши этот диалог» | Close it, clear selection, remain awake |
| «Удали текущий диалог» | Preview exact targets; ask for confirmation |
| «Удали закрытые диалоги старше месяца» | Preview a fixed list of old closed dialogs |
| «Боб, сделай фото» | Save camera/screen photo locally |
| «Посмотри, на что я показываю» | Model requests a fresh photo and answers using it |
| «Сними видео со звуком» | Model starts local video recording |
| «Боб, начни запись видео» | Start camera video with shared microphone audio |
| «Боб, останови запись» | Stop, silence the command, encode audio and save |
| «Покажи последние фото» | Numbered local library results |
| «Назови последнее фото: разъём генератора» | Rename a saved item's label |
| «Удали второе видео» | Confirm the identified item before deleting |
| «Прикрепи последнее фото» | Stage for the selected dialog's next message |
| «Отправь последнее фото и объясни, что это» | Explicitly send the selected attachment |
| «Боб, настройка» | Enter separate configuration context |
| «Заверши настройку» | Return to the prior dialog |

The model has `capture.photo()`, `capture.video_start()`, and `capture.video_stop()` tools. Natural visual requests go through the model; they do not depend on matching a capture phrase. A model photo request saves a fresh local photo and returns that image to the same model turn before it answers. This authorizes transmission of that fresh photo for the question; unrelated saved media is not attached automatically. Direct local photo/video commands still save without uploading and work offline.

Video start/stop tools return status and saved-media metadata. They do not upload or analyze the video. Send a saved video explicitly for analysis. Ordinary speech while filming remains video audio. Use the local spoken stop/sleep/cancel controls during filming, or enter a natural stop request in the text field for the model. The model does not speak while filming. Camera permissions and screen-sharing consent still apply.

Say **«Подтверждаю удаление»** within 30 seconds after the exact deletion preview. Cancellation, sleep and dialog switching invalidate it. Session deletion leaves local media intact. Ambiguous targets need clarification. The session/library tabs expose selection, capture, attachment staging and deletion through the same coordinator. Drafts need an explicit send; recovered responses never replay device actions.

## Audio and video lifecycle

One AudioRecord owner supplies PCM to Vosk, conversational recording and the camera recorder. Local capture commands are routed before Android/OpenAI transcription. Complete phrases and rejection alternatives avoid capture on negated or unrelated speech. While filming, ordinary speech goes only to the recording; local stop, sleep and cancellation remain available. Bob does not speak while recording. Recognition is suspended during TTS to avoid self-activation; the UI and notification remain available for interruption.

CameraX supplies a Preview surface to a 720p H.264 MediaCodec encoder. AAC is required; unsupported devices receive an error. Limits default to 120 seconds and 200 MiB and can only be lowered. Screen video is outside this release. Camera/screen photos open capture resources only on demand. Screen consent is consumed for a capture and must be renewed for another projection.

Video and temporary 16 kHz mono PCM remain private in a `processing` directory. Stop/sleep/cancel tracks the first microphone sample of the control utterance, including a slowly separated «Боб», with a 200 ms leading guard. Uncertain boundaries silence from the beginning of the control utterance through recording end. A recent isolated word that may be a misrecognized «Боб» is retained as a conservative prefix boundary until a complete control follows; ordinary multiword narration clears it. Samples are replaced with zeros before AAC encoding; their positions and video frame timestamps do not shift. AudioRecord's boot-time timestamps and camera presentation timestamps align the tracks. Monotonic camera clocks are converted using the clock offset measured at acquisition start; unrecognized clocks fail finalization.

Only a finalized, size-checked cleaned MP4 becomes `ready` in Room. Processing/failed rows cannot be listed, attached or analyzed. Recovery marks interrupted recordings failed and removes their intermediates. Full Stop releases resources; an interrupted recording remains unavailable. Cleanup failure never publishes a raw recording.

Explicit video sending reads the cleaned MP4, samples up to 12 timestamped frames (shared across attachments), and transcribes its audio with the configured provider. Codex gets those frames, timestamps and transcript; the prompt prohibits observations about motion between samples. The full cleaned recording remains local. Failed sends preserve files and drafts. Stable request IDs and status reconciliation prevent retrying an already completed turn.

## Configuration

Configuration dialogs have their own session and history. Proposals preview allowed app settings (`transcription_provider`, `tts_voice`, `tts_rate`, `source`, `recording_seconds`, `recording_mib`) and user-scoped backend settings (`model`, `answer_style`, `context_budget`). Say **«Применить настройки»** within the proposal's 30-second lifetime. Backend revisions and selection revisions are checked. Device application reports which settings succeeded or failed separately from the backend revision.

Models must be the deployment's configured model or appear in `BOB_ALLOWED_MODELS` (comma-separated). Context budget is 2,000–60,000 bytes; speech rate is 0.5–2.0; recording limits are 5–120 seconds and 5–200 MiB. Android recognition and TTS voices are checked on the device before application. Credentials, global deployment settings, file editing and shell commands are excluded.

## Interfaces

All `/v1/*` endpoints require a bearer token. SQLite maps the initial configured credential to a user. Identity always comes from authentication; request/model arguments cannot supply it. Device IDs are scoped to that user. Put SQLite on persistent private storage with `BOB_DB_PATH`; back up the database using SQLite's backup facilities, including active WAL state. The old `/v1/ask` interface remains available.

| Interface | Purpose |
|---|---|
| `GET/POST /v1/sessions` | Search `?q=...`; idempotently create `{id,title,configuration}` |
| `GET /v1/sessions/{id}/messages` | User-owned history |
| `POST /v1/device-events` | `{id,device_id,revision,selected_session_id,kind,expires_at}`; select/sleep/cancel |
| `POST /v1/turns` | `{id,device_id,session_id,revision,text,audio,attachments,device_context}` |
| `GET /v1/socket` | Authenticated WebSocket upgrade; turns and immediate capture requests on one connection |
| `GET /v1/turns/{id}/actions?device_id=...&revision=...` | Poll this running turn for a short-lived capture request |
| `GET /v1/turns/{id}` | Reconcile missing/running/cancelled/complete without replay |
| `POST /v1/turns/{id}/cancel` | Cancel the subprocess while other work runs |
| `POST /v1/tools` | Explicit device-originated session/configuration operations |
| `POST /v1/tool-results` | Acknowledge exact expiring device requests |
| `GET /v1/configuration` | This authenticated user's backend revision and settings |
| `POST /v1/transcribe` | Explicitly requested WAV transcription for sent media |

A turn supplies exactly one of `text` or base64 16 kHz mono PCM16 WAV `audio`. Attachments contain `{id,kind,source,frames:[{timestamp_ms,jpeg}],transcript}`; JPEG fields are base64. Photos have one frame; videos have up to 12, with at most 12 frames total and four attachments per turn. Uploaded images are validated before Codex sees them. The fresh-photo tool can capture and return one photo for the current question. Existing saved files require explicit sending. Video tools return status and metadata only. Selection events have stable UUIDs and short deadlines; expired device actions are never executed after reconnection.

Codex runs with private temporary directories, read-only sandbox, ignored user runtime configuration, ephemeral sessions and `--output-schema`. Rust validates `{answer,tool,arguments}` and executes only registered operations. A turn has at most six tool executions and 150 seconds of orchestration; each subprocess retains its 90-second timeout. Switching/closing/deleting cancels pending work or invalidates its selection revision. Capture tools keep the original turn open while the app receives an action and returns its result. The server validates photo bytes before continuing Codex with the image. Capture requests are bound to the authenticated owner, device, turn, and selection revision; they expire after 30 seconds. Pending requests exist only while their turn is running and disappear on cancellation, completion, or backend restart. The app reserves action IDs before capture so recovery does not repeat it. Device errors are returned to the model, which must not claim it observed a missing image. These tool waits share the six-tool and 150-second turn limits. The application supplies bounded selected-session history; a new dialog receives no prior-dialog context.

Conversational turns replace the general coding-agent instructions with the app-owned Russian rules through Codex's [`model_instructions_file`](https://learn.chatgpt.com/docs/config-file/config-reference) setting. Only those fixed rules go in the private temporary instruction file; questions, history, settings and tool results remain JSON data on stdin. The per-invocation profile disables unused coding tools; Bob's app-tool schema and Rust execution rules remain available. `--strict-config` rejects unsupported settings. The `/v1/ask` compatibility path retains its previous prompt. See [latency experiments](latency.md) for the exact profile, benchmark command and limits of the measurements.

### WebSocket turns

Version 0.4.3 uses `/v1/socket` for normal turns. The upgrade carries the same `Authorization: Bearer …` header as HTTP. It warms asynchronously on wake; offline wake and capture do not wait for the connection. Client messages are JSON:

```json
{"type":"turn","request":{"id":"…","device_id":"…","session_id":"…","revision":1,"text":"…"}}
{"type":"tool_result","request":{"id":"…","turn_id":"…","revision":1,"expires_at":1234567890,"result":{}}}
{"type":"cancel","id":"…"}
```

The server pushes `{"type":"action","request_id":"…","action":{…}}`, then returns `{"type":"result","request_id":"…","response":{…}}` when the original turn finishes. Failures use `{"type":"error","request_id":"…","error":{"code":"…","message":"…"}}`; malformed input may have a null request ID. Turn, action and receipt payloads retain the HTTP validation and idempotency rules. Each socket accepts one active turn and binds to its first device ID. Disconnecting drops the active turn and its subprocess; reconnecting never automatically resubmits a question or repeats capture. Drafts and local files survive failures.

HTTP endpoints remain available. Payloads above OkHttp's 16 MiB send-queue allowance use HTTP plus action polling, chosen before submission. There is no automatic HTTP retry after a socket send: ambiguous delivery must not repeat a side effect. Deploy the additive backend endpoint before installing the new app; rolling back the app needs no storage migration. This changes phone/backend transport; Codex subprocess transport is unchanged.

## Verification

Run backend tests and clippy, Android JVM tests and lint, then the opt-in physical-phone test:

```sh
cargo test --locked --manifest-path backend/Cargo.toml
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
JAVA_HOME=/path/to/jdk17 android/gradlew -p android testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class dev.bob.assistant.InteractionDeviceTest -e bobInteractionE2E true dev.bob.assistant.test/androidx.test.runner.AndroidJUnitRunner
```

The physical test uses a deliberately disconnected loopback backend, Russian speaker/microphone fixtures, real CameraX acquisition and AAC decoding. It temporarily adjusts fixture volume and settings and restores them in `finally`. It checks wake-only rejection, offline photo/video, single microphone ownership, narration, cleaned command tail, retained media, and failure-closed recording recovery. It requires an unlocked camera-capable phone with Russian TTS. Acoustic performance still depends on noise, pronunciation and the installed voice.

The earlier `ServiceDeviceTest`, `NetworkDeviceTest`, and screen-recovery acoustic flows describe the 0.3 independent-image pipeline; their service interaction assumptions must be updated before using them with the new asleep-first UI. Direct provider, source and `/v1/ask` compatibility tests remain useful.

`DialogDeviceTest` with `-e bobDialogE2E true` exercises the live dialog/configuration/photo flow using the packaged endpoint and credential. It creates only fixture dialogs/media and removes them afterward. It restores device preferences. Use `DialogDeviceTest#restorePackagedConnection` with `-e bobRestoreConnection true` after local HTTP fixture tests if those left a temporary connection selected.

`ModelCaptureDeviceTest` with `-e bobModelCaptureE2E true` exercises live model-selected capture on the physical phone: acoustic wake followed by an ordinary look request, fresh-photo delivery in the same turn, model video start/stop, and local spoken stop of a model-started video. It restores settings and volume and removes only fixture dialogs/media.
