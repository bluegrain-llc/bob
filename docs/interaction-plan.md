# Proposed interaction model: dormant GarageAid, dialogs, and tools

Status: implementation plan, not implemented behavior. The installed 0.3.0 app still uses the existing independent-question flow.

This replaces the independent-request model described in the original prototype. Confirmed choices: Russian commands, and videos with microphone audio. Vosk / Android on-device / OpenAI question transcription remains configurable. This plan does not add speaker identification.

## 1. Everyday flow

1. Open GarageAid. After first-run microphone permissions and setup, GarageAid enters **Спит**. There is no camera or screen-sharing prompt at this stage.
2. Only the local phrase **«Боб, проснись»** activates him. Ordinary speech, «смотри», and the old look commands do not activate him while asleep. Nothing is sent to AI in this state.
3. GarageAid resumes the selected open dialog, or creates and selects a new one if none is available. A short tone and visible status indicate readiness. A spoken acknowledgment is optional.
4. Speak normally: each complete utterance becomes a message in that dialog. No repeated wake phrase is required. **«Боб, проснись, давай обсудим двигатель»** preserves the words immediately following the activation phrase as the first message.
5. Ask GarageAid to search or switch dialogs, create or close them, change settings, or capture media. GarageAid can ask a short clarification when the target is ambiguous.
6. Photos and videos are saved in the app's media library. Capturing does not itself send their contents to AI. Say what to attach and what to ask about it.
7. **«Боб, спи»** returns to local wake-only listening. The dialog remains saved and selected for the next wake-up.

No default silence timeout changes the mode: GarageAid stays awake until put to sleep, stopped, or interrupted by Android. An optional inactivity timeout can be configured later. Existing installed users start asleep after upgrading; the previous setting to listen must not start sending ordinary speech to a dialog unexpectedly.

## 2. Separate listening mode, work, and session lifecycle

These are separate state dimensions, rather than one enum containing every possible combination.

| Dimension | Values | Meaning |
|---|---|---|
| Listening mode | `DORMANT`, `ACTIVE`, `STOPPED` | Wake phrase only; conversational input; or microphone/service off |
| Current work | `READY`, `RECORDING_UTTERANCE`, `THINKING`, `SPEAKING`, `TAKING_PHOTO`, `RECORDING_VIDEO`, `FINALIZING_VIDEO`, `AWAITING_CONFIRMATION`, `NEEDS_ATTENTION` | What GarageAid is doing now |
| Selected session | None, ordinary dialog, configuration dialog | Where the next conversational message goes |
| Stored session lifecycle | `OPEN`, `CLOSED`, `DELETED` | Available for continued conversation, saved but ended, or excluded pending physical removal |

```mermaid
stateDiagram-v2
    [*] --> Dormant: Open app and finish setup
    Dormant --> Active: Боб, проснись
    Active --> Active: Messages and tools in selected session
    Active --> Recording: Боб, начни запись видео
    Recording --> Finalizing: Боб, останови запись
    Finalizing --> Active: Saved locally
    Active --> Dormant: Боб, спи
    Recording --> Dormant: Боб, спи / finalize and save recording
    Dormant --> Stopped: Остановить GarageAid
    Active --> Stopped: Остановить GarageAid
    Stopped --> Dormant: User resumes from visible app
```

- Sleep immediately stops conversational uploads, cancels in-flight AI work and playback, and invalidates pending remote device commands. During video it first requests a local stop, finishes saving, and then remains dormant. A failed save is reported visibly.
- Full **Остановить GarageAid** releases microphone, camera/projection and playback. Wake words cannot work while fully stopped. The notification and screen always expose this control.
- Closing a dialog saves it as `CLOSED` and clears the selection, while GarageAid remains awake. The next ordinary question creates a new dialog; management commands can still search or select an existing one.
- Switching to a closed dialog reopens it. Switching and creating a dialog preserve the previous dialog without deleting it.
- Sleep never closes or deletes a dialog. Restarting after process death starts dormant with the selected dialog remembered; it never silently resumes an unfinished upload or recording.

## 3. Russian command vocabulary

These phrases are examples and canonical local controls. Session and media requests can also use ordinary Russian wording once GarageAid is awake. Tool arguments use IDs after resolving spoken names; titles alone never identify a destructive target.

| Intent | Example | Result |
|---|---|---|
| Wake | «Боб, проснись» | Resume selected open dialog or open a new one; enter active mode |
| Sleep | «Боб, спи»; «Боб, усни» | Stop conversational input, keep selected dialog |
| Interrupt current work | «Боб, отмена»; «Боб, замолчи» | Cancel the current operation or spoken answer; stay awake; keep dialog |
| List/search dialogs | «Покажи последние диалоги»; «Найди разговор про генератор» | Return a short numbered list with title and date |
| Switch | «Переключись на второй»; «Открой вчерашний диалог про генератор» | Resolve against the last result list or search; select the target |
| New dialog | «Начни новый диалог про тормоза» | Create and select it by default |
| Close current dialog | «Заверши этот диалог» | Save as closed; clear selection; stay awake |
| Delete old dialogs | «Удали закрытые диалоги старше месяца» | Preview exact targets/count, confirm, then delete |
| Delete current dialog | «Удали текущий диалог» | Confirm identified target, delete, and clear selection |
| Configure | «Боб, настройка»; «Открой настройки голосом» | Enter a separate configuration dialog; remember return dialog |
| Finish configuration | «Сохрани настройки»; «Выйди из настроек» | Apply a validated proposal after confirmation, or leave without applying a draft |
| Photo | «Боб, сделай фото» | Save a photo locally; acknowledge its number/name |
| Video start | «Боб, начни запись видео» | Start local video with microphone audio |
| Video stop | **«Боб, останови запись»**; «Боб, закончи видео» | Stop, remove the spoken stop command from the audio, and finalize locally; no network needed |
| Find media | «Покажи последние фото»; «Найди видео из вчерашнего диалога» | Show/speak a short numbered result list |
| Rename media | «Назови последнее фото: разъём генератора» | Update label without re-encoding the file |
| Delete media | «Удали второе видео» | Preview exact item and ask confirmation |
| Stage an attachment | «Прикрепи последнее фото» | Add to visible attachment tray for this dialog; no upload yet |
| Remove an attachment | «Убери видео из вложений» | Remove from tray; keep saved file |
| Send attachment and question | «Отправь последнее фото и объясни, что это за деталь» | Upload the resolved file and send a single message with that attachment |
| Capture and ask | «Боб, смотри, что это за деталь?» | While awake: capture, save, attach and ask in one operation |

While dormant, only the wake intent is enabled. During video recording, the local recording-stop, sleep and cancel controls take precedence; ordinary speech is recorded as video audio and is not separately sent as chat messages. During recording, cancel stops and saves the clip; deleting that clip is a separate explicit action. A new photo/video command while recording is rejected with a short status instead of starting another capture.

«Боб, стоп» is intentionally not the canonical command: it can mean stop speech, stop filming, close a dialog, or stop the whole app. GarageAid asks for clarification unless the current state makes the target explicit. The dedicated recording-stop and sleep phrases remain unambiguous.

## 4. Session tools and semantics

Expose a typed, versioned registry to the conversation agent. The model proposes calls; application code validates arguments, identity, state, and confirmation before execution.

| Tool | Principal arguments | Behavior |
|---|---|---|
| `sessions.search` | `query?`, `status?`, `before?`, `limit`, `cursor?` | Search this user's titles, summaries and message text; return bounded excerpts and stable IDs |
| `sessions.switch` | `session_id` | Select an owned, nondeleted dialog; reopen if closed |
| `sessions.create` | `title?`, `switch=true` | Create a dialog and select it by default |
| `sessions.close` | `session_id` | Close without deleting; clear selection when closing current |
| `sessions.delete_preview` | `session_ids?`, `closed_before?`, `include_current=false` | Resolve exact targets and issue a short-lived confirmation token |
| `sessions.delete_commit` | `confirmation_token` | Delete exactly that confirmed snapshot, not a fresh expanding search |
| `config.start` | None | Enter an isolated configuration dialog and remember the previous dialog |
| `config.get` | `scope=app|backend`, `keys?` | Return permitted effective settings without credentials |
| `config.propose` | `changes`, `expected_revision` | Validate typed changes and produce a spoken/visible before/after preview |
| `config.apply` | `proposal_id`, `confirmation_token` | Apply only the confirmed proposal, with revision checks and recovery |
| `config.finish` | `discard_draft=false` | Leave configuration and return to the previous nondeleted dialog |
| `assistant.sleep` | None | Request the same local sleep transition as the reserved phrase |

The existing global bearer token must evolve into credentials mapped to a user and device. Authorization derives the user from that credential; an agent-supplied `user_id` never grants access. All session search, selection, deletion, media lookup, and configuration queries are scoped to that identity. Voice matching is not the identity mechanism.

Use application-owned conversation IDs and durable history as the source of truth. Each turn includes that dialog's relevant prior messages, tool results and selected attachments. Summarize older context when necessary while retaining the original history for search. A new dialog gets no previous-dialog context. User-wide configuration is supplied explicitly and separately.

Selection-changing tools terminate the old dialog's current tool loop. Cancel its pending response/playback, commit the new selection with a revision, acknowledge the change, and route subsequent speech to the new selection. A compound command such as «Открой новый диалог и объясни…» forwards the remaining question to the new dialog. Late old-turn responses cannot appear in the newly selected chat.

Deletion asks a short confirmation identifying the session or exact count/date range. Ambiguous names and unspecified «старые» require clarification before preview. A confirmation is bound to user, target IDs, operation and revision, expires after 30 seconds, and can be canceled. It does not survive sleep, switching dialogs, or restart. Logical deletion immediately removes items from search and future prompts; an idempotent cleanup job removes owned messages, summaries, search entries and temporary remote attachments. This describes deletion from GarageAid's storage, not third-party retention guarantees.

Deleting a dialog keeps its locally saved media by default. An explicit request to delete associated media produces a separate count/preview and removes only unreferenced owned files. Deleting the current dialog does not immediately create an unwanted empty replacement; the next ordinary question does.

## 5. Media tools and local library

| Tool | Principal arguments | Behavior |
|---|---|---|
| `media.capture_photo` | `source_id?`, `label?` | Capture from the saved/default source and persist JPEG plus metadata |
| `media.start_video` | `camera_id?`, `label?` | Start a single camera recording with audio; return a recording ID |
| `media.stop_video` | `recording_id` | Finalize MP4 locally; also callable by the local command detector |
| `media.search` | `type?`, `query?`, `session_id?`, `before?`, `limit`, `cursor?` | Query locally stored items and return bounded metadata/results |
| `media.rename` | `media_id`, `label` | Change the display label |
| `media.stage` | `media_ids`, `session_id` | Add references to that dialog's attachment tray |
| `media.unstage` | `media_ids`, `session_id` | Remove tray references without deleting media |
| `media.delete_preview` / `media.delete_commit` | IDs / confirmation token | Confirm and delete exact local items and invalidate their staged references |
| `messages.send` | `session_id`, `text`, `media_ids`, `client_message_id` | Send the explicit message with resolved attachments, once |

The media library uses app-private files and a Room index: UUID, photo/video type, label, capture time, source, duration/dimensions, file size/hash, capture-session association, lifecycle, and upload references. Saving is atomic: `CAPTURING → FINALIZING → READY`, or `FAILED`. Unfinished files are reconciled after process death; a broken recording is never presented as successfully saved. Storage checks and configurable recording limits prevent silent exhaustion. Export/share is a separate deliberate UI action.

Saving a capture returns metadata to AI, not image/video bytes. Explicit attachment/send intent authorizes upload; a model cannot independently decide to upload the entire library. The attachment tray is visible and scoped to the selected dialog. «Отправь это фото» resolves against the last unambiguous local result; multiple candidates require clarification. A failed send keeps the file and draft. Attachment changes during an upload do not change the already submitted message.

Photos can use the saved camera or screen source. Open the required capture resource only when requested. Android screen-sharing consent is always explicit when a new projection is needed; a voice tool cannot bypass it. Video initially records a CameraX-supported camera; recording the phone screen is a separate follow-up capability. Capture limitations of an external camera are reported before recording starts.

Video audio and local stop recognition share one microphone owner. Do not independently enable a second recorder microphone. Introduce an audio router that feeds PCM to the local control detector and an AAC recording path, with synchronized video/audio timestamps and a single final MP4. A first engineering spike must validate the chosen CameraX/encoding/muxing implementation on the physical phone, including audio sync and Android microphone ownership, before building the rest of video capture. A failed capability check must not silently produce a video without sound.

GarageAid does not speak while filming; tones and visual indicators acknowledge start/stop. The local detector remains available without the backend. The initial limit is 2 minutes or 200 MiB per recording, whichever is reached first, with a visible warning and automatic finalization. Limits are configurable within server/app ceilings.

### Remove recording-control speech from the saved audio

Confirmed requirement: the voice command that ends a recording must not be audible in its saved video. This includes the full phrase starting with «GarageAid», not just the words after recognition triggers. Apply the same rule when «Боб, спи» or «Боб, отмена» ends filming.

- Timestamp microphone PCM by sample index on the recording clock. The local control detector returns the control utterance's start/end span against that same stream; detection time alone is not the start of the spoken command.
- Retain enough speech-boundary/pre-roll information to include the beginning of «GarageAid». Add a small guard around the detected span. If word boundaries are uncertain, remove the entire final control utterance from its speech onset through recording end rather than risk retaining a command fragment.
- Sanitize audio during finalization, before the library entry becomes `READY`. Replace the control interval with silence, preserving its duration and all video frames so later audio/video alignment is unchanged. Do not merely drop AAC packets or cut the audio timeline; codec-frame boundaries can leave fragments and timeline cuts cause drift.
- Keep intermediate audio/video app-private and in `FINALIZING`; they cannot be played from the library, attached, uploaded, sampled, or transcribed for AI. Only the sanitized MP4 is exposed. Remove intermediates after successful finalization. On a crash, resume sanitization from persisted control markers or mark the item failed; never publish an unsanitized intermediate as a completed video.
- If sanitization fails, keep the item unavailable with a Russian retry/error status. Do not silently save or send a clip containing the command. Recordings stopped by a UI action or a duration/storage limit have no spoken command to remove.

For AI video questions, keep the full-resolution sanitized MP4 on the phone. The first backend adapter produces a bounded set of timestamped frames plus an audio transcript from that sanitized recording and sends those with the question. Sampling limits are explicit, and answers identify when motion or omitted intervals need a closer clip. Do not claim full-video understanding from sampled frames. Direct video ingestion can be added through an adapter that actually supports it; it is not assumed for the existing image-based Codex invocation.

## 6. Configuration is a separate conversation

A configuration dialog changes only the authenticated user's settings. It does not edit deployment `.env`, global service arguments, other users' settings, arbitrary files, or execute model-generated shell commands.

Initial allowlist:

- App: transcription provider, Russian TTS voice/rate, preferred capture source, wake acknowledgment, endpointing and optional inactivity timeout, video limits within capabilities.
- Backend user overrides: allowed AI model, answer length/style, context budget, and user retention preferences within operator limits.

Provider credentials and connection-token replacement use protected settings controls, not spoken chat. `config.get` never exposes secrets. Configuring a disabled/unavailable recognizer explains what must be installed instead of silently changing provider. Changing the active transcription engine takes effect at an utterance boundary, after any recording has finished.

Changes are drafts until GarageAid reads/displays a concise preview and the user says **«Применить настройки»**. Canceling or leaving discards the draft. Validate both app and backend portions first; store a proposal/revision and apply acknowledgments. If one side disconnects, display **«Настройки применены не полностью»** and reconcile on reconnect instead of claiming all changes succeeded. Never overwrite a newer revision during recovery. Returning from configuration does not insert configuration conversation into the ordinary dialog's context.

## 7. Android and backend structure

Android components:

- `InteractionCoordinator`: serialized event reducer; owns modes, current operation, session-selection revision, pending confirmation and cancellation.
- `AudioInputRouter`: one AudioRecord owner, chronological pre-roll, utterance endpointing, mode-specific local grammar and optional video-audio feed.
- `LocalControlDetector`: wake in dormant mode; sleep/cancel/recording stop in active modes. Vosk remains the low-latency local detector regardless of question transcription provider.
- `QuestionTranscriber`: adapters for existing Vosk, Android on-device and OpenAI choices; handles complete utterances, not wake detection.
- `SessionRepository` / `MediaRepository`: Room cache/index, private media files, drafts and per-operation execution journal.
- `CaptureController` / `RecordingController`: on-demand photo/video resources and local finalization independent of network availability.
- `ConversationClient` / `DeviceActionExecutor`: resumable event connection, typed tool execution/results and deduplication.
- UI: prominent **Спит / Слушает / Думает / Отвечает / Записывает видео** state, selected dialog, transcript/history, attachment tray, sessions/media screens, Sleep/Wake and full Stop controls.

Backend components:

- `IdentityStore`: hashed per-user/device credentials and authorization scopes.
- `SessionStore`: SQLite sessions/messages/tool calls, transactional selection revisions and text search.
- `ConversationOrchestrator`: one in-flight turn per dialog, bounded context/tool loop, cancellation and stale-result checks.
- `AgentAdapter`: replace the current independent image-required invocation with text-only turns, history, optional multiple images and typed tool requests/results. Enforce the registry outside the model process; model output cannot directly mutate data.
- `ToolRegistry`: validate and dispatch session/config tools locally and capture/library tools to the connected app.
- `DeviceCommandStore`: expiring command outbox and idempotent results, bound to device and interaction revision.
- `AttachmentProcessor`: bounded upload validation, image processing, timestamped video sampling/audio extraction and cleanup.
- `UserConfigStore`: allowlisted revisioned overrides; deployment configuration remains separate.

Proposed API groups: `/v1/sessions`, `/v1/sessions/{id}/messages`, `/v1/turns/{id}/cancel`, `/v1/devices/{id}/events`, `/v1/device-actions/{id}/result`, `/v1/attachments`, and `/v1/config/proposals`. Search, deletion previews/commits, session selection and upload completion have typed endpoints within these groups. Keep `/v1/ask` temporarily for the old app during rollout.

Each message, capture command and tool call has a stable idempotency ID. Persist a turn before executing its tools. A reconnect can retrieve the same result; it must not create duplicate messages/photos/videos or repeat a deletion. Device commands require the matching active interaction revision and a live, unexpired request. Never execute an old capture command just because the phone reconnected. A local sleep/cancel event wins over remote in-flight work. Network loss leaves media capture usable; failed chat messages remain visibly unsent rather than being replayed after a later wake without user intent.

During AI thinking, accept reserved local controls and at most one visibly pending conversational utterance; apply it to the same selected-session revision only. Further speech gets a visible busy indicator until that utterance is handled. During TTS, suppress ordinary dictation to avoid GarageAid hearing his own answers; keep reserved interruption detection only when acoustic echo handling is proven reliable. This requires an explicit physical-phone echo/barge-in acceptance gate, not just enabling a second recognizer. UI Sleep/Stop always works. If a device cannot distinguish controls reliably during playback, expose that limitation and keep the UI controls; do not claim reliable voice interruption on that device.

## 8. Implementation order

1. **Interaction and audio foundation.** Add the reducer, dormant-only wake grammar, active full-utterance flow, local sleep/cancel controls, pre-roll preservation and migration-to-dormant behavior. Complete the shared-microphone video/audio and TTS interruption feasibility gates. Retain old provider settings and permission recovery.
2. **Durable dialogs and identity.** Add SQLite history/search, per-user/device credentials, session creation/selection/closure, text-only conversational turns and a dialog UI. Establish strict context isolation, session revisions, cancellation and idempotency before allowing tools to mutate state.
3. **Session tool loop.** Add typed agent tools, device event/result protocol, switch/new semantics, numbered search references and confirmed deletion. Test compound commands and late responses during switches.
4. **Photos and attachment library.** Add Room/private storage, on-demand source opening, listing/rename/delete, attachment tray and explicit upload/send. Keep the old «Боб, смотри…» convenience operation only in active mode.
5. **Video with audio.** Implement the validated recording pipeline, offline voice stop, removal of the control utterance from saved audio, bounded finalization, crash/storage recovery and AI frame/audio adaptation. Keep sanitized recordings locally.
6. **Configuration dialogs.** Add the allowlist, isolated context, previews, confirmation, revisioned app/backend application and partial-apply recovery.
7. **Rollout and hardware acceptance.** Build/install the new APK, migrate existing settings, run the matrix below, then update setup/verification docs and publish implementation commits. The current installed behavior remains unchanged while this is a plan.

## 9. Acceptance matrix

- Dormant mode rejects ordinary speech and old look commands, produces no AI requests, and keeps camera/projection closed. Both standalone wake and wake immediately followed by a question work.
- Two follow-up utterances reach one dialog with useful prior context. New dialogs have none of the previous dialog's history. Search → disambiguate → switch works by voice; close, reopen, sleep and wake have the distinct semantics above.
- Saved Vosk/Android/OpenAI selection survives upgrade/recreation; unknown or unavailable settings never activate a paid fallback. Offline wake, sleep and recording stop remain local.
- User A cannot search, switch, delete, attach media from, or configure user B's data; cross-user ID guesses and agent-supplied identity fields fail.
- Delete requires the exact preview confirmation; timeouts, negation, canceled confirmation, changed selection and reconnect cannot delete unintended data. Deleted messages disappear from search and future context.
- Capturing alone uploads no media. Files survive app restart; listing, renaming, staging, unstaging and deletion work by voice/UI. Sending a selected attachment with a question uploads exactly those items once, and failed sends preserve drafts/files.
- Record audible video while the same microphone recognizes local stop. Check start/stop synchronization, final audio/video sync, local stop with backend disconnected, sleep while recording, limits, low storage, process death and camera loss. Verify no second microphone owner.
- Listen to the final exported MP4: neither «GarageAid» nor any part of the recording-stop/sleep/cancel command is audible, including slow phrases and commands crossing audio-buffer or encoder-frame boundaries. Confirm ordinary speech before the command is retained, video timing and audio sync are unchanged, and AI receives only sanitized media/audio. Test uncertain timestamps, cleanup failure and a crash during finalization; none may expose an unsanitized completed clip.
- TTS containing GarageAid's own command phrases cannot trigger sleep, capture, deletion or a new message. Test actual speech interruption on the phone; report unsupported acoustic behavior explicitly.
- Switching, deleting or sleeping during an AI turn cancels tool/playback work; a late response never enters another dialog. Restart and reconnect do not replay captures or destructive operations.
- Configuration changes affect only the current user; drafts/cancel change nothing; revision conflicts and partial app/backend apply recover honestly. Configuration text never leaks into the ordinary dialog context.
- Permissions and screen-sharing consent remain Android-controlled. Denial/revocation retains source/session/library state and gives Russian recovery instructions. Full Stop releases all resources.

Use reducer/grammar tests for transitions and phrase negation, integration tests for history/tool/identity/transaction boundaries, and physical-phone tests for acoustic commands, CameraX, recording audio, TTS, permissions, lifecycle and hands-free follow-ups. Existing 0.3.0 test results do not establish any of these new acceptance results.
