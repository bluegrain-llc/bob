# Dialogs and local media

GarageAid has two listening modes: **Спит** and **Слушает**. Thinking, speaking, recording and finalization are temporary activities. There is no inactivity timeout. On startup, upgrade and process recovery GarageAid enters Спит; selected dialog, settings, saved files and drafts survive. Unfinished requests are not replayed.

| Say while awake | Result |
|---|---|
| «Боб, спи» | Cancel work; keep the dialog; return to wake-only detection |
| «Начни новый диалог про тормоза» | Create and select an isolated dialog |
| «Найди разговор про генератор» | Numbered titles and dates; search also includes messages |
| «Переключись на второй» | Select a search result and reopen it if closed |
| «Заверши этот диалог» | Close it, clear selection, remain awake |
| «Удали текущий диалог» | Preview exact targets; ask for confirmation |
| «Удали закрытые диалоги старше месяца» | Preview a fixed list of old closed dialogs |
| «Боб, фото» / «Боб, сделай фото» | Save camera/screen photo locally |
| «Посмотри, на что я показываю» | Model requests a fresh photo and answers using it |
| «Что на фото?» / «Опиши цвета подробнее» | Reopen the relevant photo in this dialog without another capture |
| «Сними видео со звуком» | Model starts local video recording |
| «Боб, видео» / «Боб, начни запись видео» | Start camera video with shared microphone audio |
| «Боб, стоп видео» / «Боб, останови запись» | Stop, silence the command, encode audio and save |
| «Покажи последние фото» | Numbered local library results |
| «Назови последнее фото: разъём генератора» | Rename a saved item's label |
| «Удали второе видео» | Confirm the identified item before deleting |
| «Прикрепи последнее фото» | Stage for the selected dialog's next message |
| «Отправь последнее фото и объясни, что это» | Explicitly send the selected attachment |
| «Боб, настройка» | Enter separate configuration context |
| «Заверши настройку» | Return to the prior dialog |

The model has `capture.photo()`, `media.view_photo(id)`, `capture.video_start()`, and `capture.video_stop()` tools. Natural visual requests go through the model; they do not depend on matching a capture phrase. Follow-up questions about a photo reuse that image. Phrases beginning with «Боб, смотри» or «Боб, посмотри» also go through the model instead of taking a photo locally. The model can reopen a ready photo captured in this dialog, explicitly attached to it, or staged for it. The question authorizes reading that photo for the answer; unrelated library photos are not uploaded automatically. A new capture is appropriate when requested, implied by a changed scene/viewpoint, or needed to answer a question about the current scene. Missing old photos produce an error rather than a replacement capture. A model photo request saves a fresh local photo and returns that image to the same model turn before it answers. Direct local photo/video commands still save without uploading and work offline; a later question about the saved photo can reopen it.

Video start/stop tools return status and saved-media metadata. They do not upload or analyze the video. Send a saved video explicitly for analysis. While awake, Vosk continues recognizing complete utterances during replies, photo capture and video recording. A completed ask enters the ordinary AI pipeline immediately and replaces an active reply/model request. Cancellation waits for camera cleanup before starting replacement work. During video, the same microphone PCM continues into the recording and completed asks also reach AI; replies appear on screen while filming. Local spoken stop/sleep/cancel controls remain available offline. Video finalization completes safely before replacement work proceeds. Camera permissions and screen-sharing consent still apply.

Say **«Подтверждаю удаление»** within 30 seconds after the exact deletion preview. Cancellation, sleep and dialog switching invalidate it. Session deletion leaves local media intact. Ambiguous targets need clarification. Dialog controls and voice tools retain selection, capture and confirmed deletion; Android Files manages the saved files. Drafts need an explicit send; recovered responses never replay device actions.

### Conversation display

Messages appear only when they contain text or attachments, regardless of request
status. Blank audio attempts are hidden entirely, including existing retained
history; there are no placeholder bubbles, draft warnings, request-status buttons
or voice-request review controls. Attachment-only messages retain their attachment
label. Stored history and request payloads remain intact, and display never
resends a question or repeats an accepted action.

## Audio and video lifecycle

One AudioRecord owner supplies PCM to Vosk, conversational recording and the camera recorder. Local capture commands are routed before Android/OpenAI transcription. Complete phrases and rejection alternatives avoid capture on negated or unrelated speech. While filming, ordinary speech goes only to the recording; local stop, sleep and cancellation remain available. GarageAid does not speak while recording. Recognition is suspended during TTS to avoid self-activation; the UI and notification remain available for interruption.

CameraX supplies a Preview surface to a 720p H.264 MediaCodec encoder. AAC is required; unsupported devices receive an error. Limits default to 120 seconds and 200 MiB and can only be lowered. Screen video is outside this release. Camera/screen photos open capture resources only on demand. Screen consent is consumed for a capture and must be renewed for another projection.

Video and temporary 16 kHz mono PCM remain private in a `processing` directory. Stop/sleep/cancel tracks the first microphone sample of the control utterance, including a slowly separated «GarageAid», with a 200 ms leading guard. Uncertain boundaries silence from the beginning of the control utterance through recording end. A recent isolated word that may be a misrecognized «GarageAid» is retained as a conservative prefix boundary until a complete control follows; ordinary multiword narration clears it. Samples are replaced with zeros before AAC encoding; their positions and video frame timestamps do not shift. AudioRecord's boot-time timestamps and camera presentation timestamps align the tracks. Monotonic camera clocks are converted using the clock offset measured at acquisition start; unrecognized clocks fail finalization.

Only a finalized, size-checked cleaned MP4 becomes `ready` in Room. Processing/failed rows cannot be listed, attached or analyzed. Recovery marks interrupted recordings failed and removes their intermediates. Full Stop releases resources; an interrupted recording remains unavailable. Cleanup failure never publishes a raw recording.

Explicit video sending reads the cleaned MP4, samples up to 12 timestamped frames (shared across attachments), and transcribes its audio with the configured provider. Codex gets those frames, timestamps and transcript; the prompt prohibits observations about motion between samples. The full cleaned recording remains local. Failed sends preserve files and drafts. Stable request IDs and status reconciliation prevent retrying an already completed turn.

## Configuration

The app's **«Конфигурация»** section has separate photo and video source selectors. Photos, including fresh images requested by AI, use the selected photo source: a phone/external camera or screen. Headset support is parked and disabled. Video uses its own camera selection or **«Отключено»**. Screen recording remains unavailable. Choices persist independently; upgrading preserves camera/screen photo sources and enables the same video source only when the old selection was a camera. A previously selected headset is archived privately as `parked_headset_source` and replaced with `camera:0`; the separate video setting stays unchanged. Changing the photo source later does not change the video source. Source changes are available while GarageAid runs, but capture, recording, finalization and active answers must finish first. Other speech/server settings remain available after stopping GarageAid.

Configuration dialogs have their own session and history. Proposals preview allowed app settings (`transcription_provider`, `tts_voice`, `tts_rate`, `source`, `recording_seconds`, `recording_mib`) and user-scoped backend settings (`model`, `answer_style`, `context_budget`). Say **«Применить настройки»** within the proposal's 30-second lifetime. Backend revisions and selection revisions are checked. Device application reports which settings succeeded or failed separately from the backend revision.

Models must be the deployment's configured model or appear in `GARAGEAID_ALLOWED_MODELS` (comma-separated). Context budget is 2,000–60,000 bytes; speech rate is 0.5–2.0; recording limits are 5–120 seconds and 5–200 MiB. Android recognition and TTS voices are checked on the device before application. Credentials, global deployment settings, file editing and shell commands are excluded.

## Interfaces

All `/v1/*` endpoints require a bearer token. SQLite maps the initial configured credential to a user. Identity always comes from authentication; request/model arguments cannot supply it. Device IDs are scoped to that user. Put SQLite on persistent private storage with `GARAGEAID_DB_PATH`; back up the database using SQLite's backup facilities, including active WAL state. The old `/v1/ask` interface remains available.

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

A turn supplies exactly one of `text` or base64 16 kHz mono PCM16 WAV `audio`. Attachments contain `{id,kind,source,frames:[{timestamp_ms,jpeg}],transcript}`; JPEG fields are base64. Photos have one frame; videos have up to 12, with at most 12 frames total and four attachments per turn. Uploaded images are validated before Codex sees them. The fresh-photo tool can capture and return one photo for the current question. The existing-photo tool reads an eligible photo advertised with `can_view=true` in `device_context.media`; `recent_photo` identifies the newest eligible photo. Its result must match the requested photo ID. Past attachment metadata does not supply image bytes, so each follow-up can read the same local image again. Other saved files require explicit attachment/sending. Video tools return status and metadata only. Selection events have stable UUIDs and short deadlines; expired device actions are never executed after reconnection.

Codex runs with private temporary directories, read-only sandbox, ignored user runtime configuration, ephemeral sessions and `--output-schema`. Rust validates `{answer,tool,arguments}` and executes only registered operations. A turn has at most six tool executions and 150 seconds of orchestration; each subprocess retains its 90-second timeout. Switching/closing/deleting cancels pending work or invalidates its selection revision. Capture tools keep the original turn open while the app receives an action and returns its result. The server validates photo bytes before continuing Codex with the image. Capture requests are bound to the authenticated owner, device, turn, and selection revision; they expire after 30 seconds. Pending requests exist only while their turn is running and disappear on cancellation, completion, or backend restart. The app reserves action IDs before capture so recovery does not repeat it. Device errors are returned to the model, which must not claim it observed a missing image. These tool waits share the six-tool and 150-second turn limits. The application supplies bounded selected-session history; a new dialog receives no prior-dialog context.

Conversational turns replace the general coding-agent instructions with the app-owned Russian rules through Codex's [`model_instructions_file`](https://learn.chatgpt.com/docs/config-file/config-reference) setting. Only those fixed rules go in the private temporary instruction file; questions, history, settings and tool results remain JSON data on stdin. The per-invocation profile disables unused coding tools; GarageAid's app-tool schema and Rust execution rules remain available. `--strict-config` rejects unsupported settings. The `/v1/ask` compatibility path retains its previous prompt. See [latency experiments](latency.md) for the exact profile, benchmark command and limits of the measurements.

### WebSocket turns

Version 0.4.3 uses `/v1/socket` for normal turns. The upgrade carries the same `Authorization: Bearer …` header as HTTP. It warms asynchronously on wake; offline wake and capture do not wait for the connection. Client messages are JSON:

```json
{"type":"turn","request":{"id":"…","device_id":"…","session_id":"…","revision":1,"text":"…"}}
{"type":"tool_result","request":{"id":"…","turn_id":"…","revision":1,"expires_at":1234567890,"result":{}}}
{"type":"cancel","id":"…"}
```

The server pushes `{"type":"action","request_id":"…","action":{…}}`, then returns `{"type":"result","request_id":"…","response":{…}}` when the original turn finishes. Failures use `{"type":"error","request_id":"…","error":{"code":"…","message":"…"}}`; malformed input may have a null request ID. Turn, action and receipt payloads retain the HTTP validation and idempotency rules. Each socket accepts one active turn and binds to its first device ID. Disconnecting drops the active turn and its subprocess; reconnecting never automatically resubmits a question or repeats capture. Drafts and local files survive failures.

Selection events and turns distinguish a deleted or unavailable session with `session_not_found` (HTTP 404 or a socket error). The phone closes its local copy as an archive, preserves its messages, drafts and media, and clears the unavailable selection. It explains that the next explicit question will start a new dialog. It does not recreate a deleted server ID or automatically replay the failed question. Failed turns also invalidate the cached selection synchronization, so the next explicit request synchronizes again.

HTTP endpoints remain available. Payloads above OkHttp's 16 MiB send-queue allowance use HTTP plus action polling, chosen before submission. There is no automatic HTTP retry after a socket send: ambiguous delivery must not repeat a side effect. Deploy the additive backend endpoint before installing the new app; rolling back the app needs no storage migration. This changes phone/backend transport; Codex subprocess transport is unchanged.

## Verification

Gemini Live has mock Google WebSocket tests for original PCM input, speech/text in the same response, existing photo receipts, deferred device actions, correct transcripts/history, cancellation, missing credentials, invalid audio and upstream disconnects. `GeminiLiveDeviceTest` checks saved provider choices, short-reply AudioTrack playback/cancellation, the Local/Google settings states, and a real service turn without Android TTS followed by sleep cancellation. `TurnSocketDeviceTest` checks ordered audio events and rejects audio from an older turn. These fixtures do not establish real Google voice quality, account/model access or workshop acoustic performance; those need a Gemini API key and a live phone check.

Run backend tests and clippy, Android JVM tests and lint, then the opt-in physical-phone test:

```sh
cargo test --locked --manifest-path backend/Cargo.toml
cargo clippy --locked --manifest-path backend/Cargo.toml --all-targets -- -D warnings
JAVA_HOME=/path/to/jdk17 android/gradlew -p android testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.bluegrain.garageaid.InteractionDeviceTest -e garageaidInteractionE2E true com.bluegrain.garageaid.test/androidx.test.runner.AndroidJUnitRunner
```

The physical test uses a deliberately disconnected loopback backend, Russian speaker/microphone fixtures, real CameraX acquisition and AAC decoding. It temporarily adjusts fixture volume and settings and restores them in `finally`. It checks wake-only rejection, offline photo/video, single microphone ownership, narration, cleaned command tail, retained media, and failure-closed recording recovery. It requires an unlocked camera-capable phone with Russian TTS. Acoustic performance still depends on noise, pronunciation and the installed voice.

The earlier `ServiceDeviceTest`, `NetworkDeviceTest`, and screen-recovery acoustic flows describe the 0.3 independent-image pipeline; their service interaction assumptions must be updated before using them with the new asleep-first UI. Direct provider, source and `/v1/ask` compatibility tests remain useful.

`DialogDeviceTest` with `-e garageaidDialogE2E true` exercises the live dialog/configuration/photo flow using the packaged endpoint and credential. It creates only fixture dialogs/media and removes them afterward. It restores device preferences. Use `DialogDeviceTest#restorePackagedConnection` with `-e garageaidRestoreConnection true` after local HTTP fixture tests if those left a temporary connection selected.

`ModelCaptureDeviceTest` with `-e garageaidModelCaptureE2E true` exercises live model-selected capture on the physical phone: acoustic wake followed by an ordinary look request, fresh-photo delivery in the same turn, model video start/stop, and local spoken stop of a model-started video. It restores settings and volume and removes only fixture dialogs/media.

Add `-e garageaidModelCaptureTyped true -e garageaidPhotoReuseOnly true` for the photo-follow-up regression: one local capture, three live model questions about that photo (including «Боб, посмотри ещё раз на это фото»), then an explicit new-shot request. It checks that all follow-ups receive the original photo ID, the original file remains unchanged, no additional photo is saved during follow-ups, the explicit new-shot request captures another image, and the active network stays unchanged. This variant temporarily mutes the microphone to keep ambient speech from starting unrelated turns and restores its previous mute state in cleanup. It does not test acoustic recognition or video. `PhotoReuseDeviceTest` separately checks that another dialog's unstaged/unattached photos, failed photos and videos cannot be read through the photo tool.

## E12 / GlassX headset capture (parked)

**Disabled in 0.4.12.** `BuildConfig.HEADSET_ENABLED=false` gates discovery, selection, Bluetooth capture and native Wi-Fi import. The configuration has no headset discovery/pairing controls. Headset-specific permissions and the connected-device service type are parked in `android/parked/headset/AndroidManifest.xml`, outside the active build. The Kotlin implementation, protocol tests, diagnostics and investigation artifacts are retained. Re-enabling requires a source change to the build flag and restoring the parked manifest entries; app settings and AI tools cannot enable it. The following records the earlier implementation and hardware findings.

Pair E12 in Android Bluetooth settings, close GlassX to release its BLE connection, then select the bonded headset as the photo source in **«Конфигурация»** and save the sources. GarageAid requests nearby Bluetooth access. No GlassX account, vendor cloud API, vendor binary or firmware update is involved.

Both local photo commands and model-requested photos use Bluetooth, leaving the phone's Wi-Fi connection alone. The tested E12 firmware sends a fresh **320×180 JPEG** per request. The requested 640×480 target is not implemented: the working capture command returns 320×180, and two bounded alternate retrieval/capture probes returned no image. GarageAid retains the actual dimensions and does not upscale the image. This resolution is insufficient for small part numbers and fine damage. Each model-requested photo is attached to its own question before the model answers. Follow-up questions reopen the same local JPEG without contacting the headset; unrelated saved media still requires explicit attachment/sending.

Headset video is unavailable in the video selector. If video is disabled, its capture button is disabled, local video-start commands report the restriction, and the model receives no video-start capability. Selecting a phone camera for video enables that camera's recording independently of headset photos, with the existing audio cleanup.

The camera service is `aa12`, command characteristic `aa13`, control notifications `aa14`, and photo notifications `aa15` (Bluetooth base UUID). Commands use `AB55`, a big-endian payload-plus-two length, command, payload and additive checksum; control replies begin `AC55`. `22/31` requests the Bluetooth photo. Its decoder checks bounded lengths, offsets, duplicate fragments, gaps and JPEG markers. This firmware zero-pads transfer lengths to four-byte alignment. GarageAid sends a shutter command once and reports transfer failures without automatically repeating it.

A separate opt-in hardware diagnostic retains native-photo import support. `22/30` captures a native 3200×2400 photo; importing it requires the headset AP (`39/30`, SSID response `25`) and Android Wi-Fi consent. This route is not used by GarageAid's normal photo or AI commands. Only the diagnostic import client's sockets and DNS use the requested Android network, though the phone can still change its primary Wi-Fi on hardware without concurrent local Wi-Fi support. Import inventories filenames before capture and accepts exactly one new photo. Downloads reject unsafe paths/redirects, enforce time and size limits, and discard partial local files. Finish `44/30/01` retains all source files; no remote delete command is sent. Shrinking a downloaded native photo to 640×480 would still require that Wi-Fi transfer.

The backend validates `headset:AA:BB:CC:DD:EE:FF` source identifiers. Headset capture actions have a bounded 90-second deadline for Bluetooth connection and transfer; ordinary device actions retain 30 seconds. Cancellation, revisions and action reservations still apply. Images use the existing validated model attachment path.

Hardware checks require explicit opt-in. `HeadsetDeviceTest` with `garageaidHeadsetProbe=true` checks GATT, optionally `garageaidHeadsetCapture=true` for a Bluetooth photo or `garageaidHeadsetWifi=true` for read-only media enumeration. `HeadsetResolutionDeviceTest` with `garageaidHeadsetResolutionProbe=true` records actual dimensions from three bounded probes; a passing diagnostic means the baseline photo works, not that 640×480 is supported. `HeadsetNativeDeviceTest` with `garageaidHeadsetNativeE2E=true` imports a native photo, retains it in the owner's library, and checks that all pre-existing headset files survive. This last diagnostic needs an unlocked phone and initial Android Wi-Fi approval. `ModelCaptureDeviceTest` accepts `garageaidTestSource=headset:<bonded MAC>` and checks two distinct model-requested Bluetooth photos plus rejection of local headset video start; its camera-source path continues testing video.


A read-only GlassX firmware investigation identifies the connected unit as `T2Y302`, Bluetooth firmware `1.6.6`, ISP/camera firmware `2.3.9`, firmware revision `2`. Both official hosts (`glassx-api.watchfun.cn` and `api.glassxai.com`) recognize this device as `TY-T2-E12`, project `T2YGE12`, OTA code `T2Y302`, compatible SDK `neomix`. Replaying the app's common-header format with this device's identity and a fresh research UUID returns success but no `ble` or `wifi` package on either host. Current, baseline and nearby older-version checks also return no package. This reproduces the request format; it is not a capture of the native request or its installation UUID. GlassX reports its system is up to date, but its OTA error callback is empty, so that UI message alone does not prove a successful check. No firmware image is found in the inspected APK or its OTA cache on the phone. The manufacturer support pages provide no firmware link. No firmware binary is obtained, so no architecture, encoder constant, signature policy or 640×480 patch is verified.

The inspected GlassX `1.2.6-gp` updater calls `GET /api/app/ota/getNewOtaPackage?deviceVersion=1.6.6&code=T2Y302`, using the Bluetooth version and complete device code. Each offered package's `OtaPackage.otaArray` is a URL string. The app passes that URL unchanged to a separate OkDownload client and stores the file under `Android/data/com.glassx.app/files/Download/ota/`, with the URL's final path segment as its filename. The binary client sets `Connection: close`; the inspected setup does not attach the metadata client's common headers. No second firmware lookup is found in this path. On confirmation, the AP updater downloads the camera package first, then the Bluetooth package if present, and can proceed automatically to flashing. Neither confirmation nor OTA entry was invoked. The [download trace](../artifacts/headset-firmware/20261206/glassx-download-trace.json) records source locations, replay results and limitations.

GlassX has independent Jieli Bluetooth OTA and camera OTA paths. The AP camera updater sends a firmware file over TCP port 5007; the alternate P2P updater uses HTTP. These consume files downloaded to the phone; no installed-firmware export is found in the inspected app flow. No flash, bootloader-entry, raw-memory, deletion or Wi-Fi-change command is sent during this investigation. A reusable read-only fetcher and the downloaded metadata are retained in `artifacts/headset-firmware/20261206/`, with [the redacted investigation report](../artifacts/headset-firmware/20261206/report.json). Further binary investigation needs a matching vendor stock package or a physical flash dump. GlassX AI uses the same `22/31` Bluetooth photo request as GarageAid; the camera encoder is a likely investigation target, but that remains an inference until its firmware can be inspected.


## Continuous-listening checks

`ContinuousVoiceDeviceTest` exercises production endpointing and streaming Vosk with recorded Russian PCM supplied through the microphone interface. It verifies complete-utterance delivery during playback/video mode, continued PCM delivery for video, suppression of recognized reply echo, preservation of an utterance across reply completion, and one microphone instance. This tests decoding and routing rather than physical echo cancellation.

`ContinuousAskDeviceTest` with `garageaidContinuousAskE2E=true` uses the real Android service, TTS callbacks, WebSocket client, camera and video finalization with local model-response fixtures. It checks repeated asks during long replies, an ask interrupting photo work, AI submission while recording remains active, an ask during finalization and a saved video with audio. Add `garageaidPlaybackEchoCheck=true` to let a multi-sentence reply finish and check that its playback creates no extra ask after recognition drains. It records echo-canceler availability/enabled status. It uses a unique private fixture account and restores settings. Camera/microphone/notification permissions and a Russian TTS voice are required.

An empty emulator can use the silent test-only `FixtureSpeechService`: install the test APK, launch `com.bluegrain.garageaid.test/com.bluegrain.garageaid.FixtureSpeechActivity` once to clear its stopped state, then select `com.bluegrain.garageaid.test` in `tts_default_synth`. Its default-category service registration lets Android discover it. It lives only in the test APK, produces silent PCM and makes no acoustic or natural-speech quality claim. Restore the previous TTS engine afterward; normal GarageAid does not select the fixture engine.


## Native navigation (0.5.1)

The approved conversation layout is implemented in Compose without a conversation title bar or overflow button. A left swipe across messages opens the right-side navigation menu for dialogs, Files, devices and configuration. A compact-screen edge handle provides the same action by tap or accessibility. A right swipe, outside tap, close button or Android Back closes the menu. Stop/Start and activity state live in the menu; expanded screens retain their navigation rail.

The horizontally snapping action strip contains only photo, video, microphone and keyboard tools. It enlarges the centered icon and shows its short voice phrase in an overlay above the strip for three seconds; the first tap on a neighboring action only focuses it. A second tap activates it. Text mode uses the persistent per-dialog draft and Android keyboard. Back returns to voice actions; management and file-detail screens honor system Back.

Exact awake-only voice shortcuts navigate to text, devices, dialogs, media and configuration without uploading a question. The recognition grammar retains whole-utterance and negation checks. The short video-stop form shares the sample-boundary cleanup used by the longer form. Full Stop still releases the microphone; only an explicit tap restarts it.

Dialogs show last-message previews, open/completed filters and title filtering. Explicit search also finds matches in cached and server messages. Close and delete actions identify the row's actual dialog; deletion uses the existing expiring server preview/confirmation. The custom media grid and media-detail attachment button have been removed. Android Files opens the GarageAid folder for selection, sharing, renaming and deletion. The conversation stages selected files locally and shows removable filename chips. Sending the next question authorizes uploading those attachments; canceling the picker sends nothing.

Source changes continue through the existing atomic service operation. Speech/server changes explicitly stop GarageAid after save; applying them is blocked during video recording/finalization. Configuration shows errors and Android speech availability/download states rather than substituting a paid provider.

## Gemini Live voice (0.6.0)

**Конфигурация → Голос GarageAid** selects `LOCAL` (existing recognizer/AI/Android TTS) or **AI-сервис (платно)** (`GEMINI_LIVE`, Google audio recognition, reasoning and native audio output). The choice is a durable phone preference, separate from the recognizer choice retained for Local mode. Gemini mode skips Android TTS initialization. It leaves wake detection, command routing, microphone/video sharing, interruption and recording cleanup on the phone.

Authenticated `GET /v1/voice` reports whether the API can reach a configured Live voice worker and returns its deployment model. A real turn checks Google model access and quota. Run `garageaid-live-voice` with `GEMINI_API_KEY` (or `GOOGLE_API_KEY`) and optional `GARAGEAID_GEMINI_LIVE_MODEL` / `GARAGEAID_GEMINI_LIVE_VOICE`. The worker and API share a private Unix socket. The API continues to serve the normal conversational provider for Local mode. See [deployment and monitoring](../deploy/gcp/README.md#live-voice-monitoring).

A Live turn uses `/v1/socket` with the normal request plus `voice_provider:"GEMINI_LIVE"` and optional `transcript_hint`. Supply either typed `text` or a validated 16 kHz mono PCM16 WAV in `audio`. The hint is approximate local recognition; Google receives the original question audio and its transcript supplies voice history. When the assistant wakes or detects the start of a question, the phone can ask the worker to open and configure a blank Google session. This sends only the function capabilities. The worker holds the unused session for up to 25 seconds. A matching turn claims it once and supplies the question, bounded history and validated media. If a matching session is unavailable, the worker sets up a new one before receiving input. The worker sends raw PCM with explicit activity boundaries. The API supplies bounded SQLite history and validates the same images, tools, capabilities, revisions and receipts as other providers. Function calls cannot execute arbitrary code. The Google connection closes on completion, cancellation, timeout or disconnect; another explicit question starts a new session without replaying audio or camera work.

Alongside existing `action` events, the server streams `{"type":"voice_text","request_id":"…","text":"accumulated spoken text"}` and `{"type":"audio","request_id":"…","sample_rate":24000,"data":"base64 PCM16 mono"}` before `result`. Audio totals are limited to 120 seconds per turn. Android queues bounded PCM, uses assistant volume/audio focus and waits for the final samples to play. Sleep, Stop, selection changes and a completed replacement utterance discard queued speech. Video suppresses speech playback. Completed answers and transcripts persist normally; replay/status reconciliation restores text without repeating audio. Errors retain drafts and files without replaying the failed turn. From 0.9.0, Gemini is the default for fresh installations; if its availability check fails, the next question uses bundled Vosk text recognition and the normal backend reasoning provider. A Live-turn error activates Vosk for subsequent questions with a 30-second Gemini retry cooldown. Recovery probes do not submit or replay questions, captures or actions. Advanced explicit Local mode remains supported.

Live turns require WebSocket transport. Oversized attachments that exceed the app's 16 MiB send allowance are rejected before submission, with a request to reduce them, rather than silently losing speech through HTTP. Gemini is used for completed questions, not an always-open full-duplex microphone. Existing video-attachment transcription continues to use the selected clip recognizer; Google Live does not replace that separate file-processing path.

## Illustrated setup and shared cameras (0.9.0)

The native first-run guide explains every setting with illustrations, optional
spoken explanations and contextual read-only AI questions. It preserves progress
and requests permissions individually; finishing never starts capture/listening.
Normal builds include server access. See [binding product rules](design/onboarding.md).

`device_context.cameras` supplies the fresh supported camera inventory, selected
source and configured default. `cameras.list {}` refreshes it;
`cameras.inspect {"ids":["camera:0","camera:1"]}` requests up to four distinct
source-labeled snapshots sequentially; `cameras.select {"id":"camera:1"}`
changes the active camera without capture. Inspection uses validated JPEG
attachments and retains source IDs, timestamps and dimensions. The existing
revision, permission, cancellation, receipt and at-most-once rules apply.
Recording blocks switching and inspection. Known IP/headset transport gaps
remain unavailable; supported phone and USB/UVC sources are exposed honestly.

One configured default applies to both photo and video. An active override is
persisted until 120 seconds after its last successful use. Explicit user/AI
selection takes immediate precedence until first use. Successful use refreshes
the timestamp; active recording refreshes it through stop. Dialog and wake
lifecycle do not control expiry. Inspection of another view does not select it.


## System Files and document attachments

The conversation's Attach files quick action and composer paperclip open Android's
multi-file picker. Up to four files are copied into the current account's local
library and staged for the dialog that opened the picker. Existing GarageAid
files are reused by ID. Picking never starts listening or sends a request.
The staged filenames can be removed before sending the next question.
Sending is available after selected files finish importing;
the typed draft remains editable, and voice asks receive a local wait message.
The busy state survives activity recreation. Startup recovery removes unfinished
indexed copies and preserves ready files, including videos named `video.mp4`.

The Files navigation entry opens Android Files at the GarageAid folder. Its native
selection controls provide bulk sharing, copying and deletion, plus file renaming.
A DocumentsProvider exposes only indexed ready files from the current account;
recording intermediates, credentials, databases and request drafts remain private.
The actual directory remains app-private, with no storage migration or broad storage
permission. This is a system Files location, not a public gallery album. Gallery
apps that only scan MediaStore do not list it. Files survive dialog deletion but,
as before, are removed on app uninstall; use Files to copy important captures out.
Renaming preserves file identity and historical dialog references; deleting removes
the saved file while retaining conversation text. Android document access stays
subject to picker grants and current-account checks.

Imports support Android-decodable images, videos up to two minutes, PDFs with
1–12 pages, and UTF-8 text including TXT, Markdown, CSV, JSON, XML and logs. Each
import is limited to 20 MB; text is limited to 100 KB. Unsupported binary formats
get an actionable message; export Office documents as PDF. Original selected
files are never modified. The local import batch rolls back if a file fails.
PDF pages become ordered images and text documents become labeled document
content for the model. A message can contain at most 12 images/pages/video frames;
a selection exceeding that budget stays local with an instruction to send fewer
files. Imported video supplies sampled frames with an explicit notice that its
audio is not transcribed. App-recorded video keeps its existing cleaned-audio path.

Opt-in native coverage: `SystemFilesDeviceTest` with `garageaidFilesE2E=true`
checks local imports, PDF/image preparation, rollback, account isolation,
rename/read/delete, the system picker and folder, and picker cancellation.
