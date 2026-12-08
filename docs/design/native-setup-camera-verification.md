# Native setup and camera verification

The binding requirements are in [onboarding.md](onboarding.md) and the repository
AGENTS.md. The browser preview is simulated and is not native acceptance evidence.

The native guide retains its current step, helper-name draft, camera draft,
recording choices, unsent question and complete local question/answer history.
A question is recorded as unconfirmed before transmission. Interruption never
resends it automatically. New questions receive recent conversation context
bounded to 48,000 UTF-8 bytes, with an explicit count of older messages omitted;
the local history is retained. Camera suggestions remain drafts until the user
selects Finish setup. Finishing starts no microphone, capture or upload.

The guide explains microphone and camera access, local storage versus sending,
Gemini versus Vosk, and the 120-second / 200-MiB recording defaults. Android
settings provide recovery after permission denial. Every setup AI request is
read-only; the backend rejects device actions even if a model proposes one.
The current custom helper-name editor supersedes the original issue's fixed-name
example: a fresh installation starts with an empty name draft and optional short
English name suggestions.

## Executable checks

- `CameraSelectionTest` checks just below, exactly at and above 120 seconds,
  explicit selection before first use, missing state and clock rollback.
- `CaptureSourceSettingsDeviceTest` checks shared photo/video preference migration,
  unsupported video sources, explicit selection and committed last-use state,
  setup drafts/history and legacy-install migration using Android preferences.
- `CameraRestartDeviceTest` has separate `before` and `after` instrumentation
  phases. Force-stop the app between phases. The second phase requires a different
  Android process ID and validates pending selection, successful-use state and
  rejection of a recording pin owned by the terminated process. It also restores
  an unsent question and an accepted question/answer pair. Successful use may
  legitimately expire if the second phase starts after the retention window.
- `SetupGuideDeviceTest` checks the illustrated six-step flow, Back, name/step
  restoration, camera and question drafts, accepted-question cancellation without
  replay, read-only setup/OBD camera context, automatic display of AI and local
  fallback answers, question typing without main-thread disk writes, active-camera
  expiry in Devices, and finishing without listening. Its microphone-denial test requires the opt-in argument
  `garageaidSetupMicrophoneE2E=true` and initially denied microphone permission.
- `CameraInventoryTest` checks natural front/rear/named USB requests, ambiguous and
  missing sources, negation, enumeration failure/cancellation, and the complete
  conversation context envelope's UTF-8 byte bound.
- `NativeCameraContractDeviceTest` requires `garageaidNativeCameraE2E=true` and
  a rear `camera:0` plus front `camera:1` fixture. It runs the real foreground
  service, CameraX still capture, MP4 recording with video/audio tracks, and
  authenticated HTTP/WebSocket turns against a scripted software provider. It
  checks other-source inspection without selecting or refreshing the chosen
  source, missing-view errors followed by available views, labeled capture
  identities, accepted-action replay rejection, user/AI selection, recording
  continuity and switch refusal, expired next-turn context, photo-only video
  refusal, denied camera inspection without fabricated views and recovery after
  explicit Android consent (opt in with `garageaidNativeCameraDenied=true` and
  initially denied camera permission), HTTP configuration/unsupported/quota/connection/timeout fallback,
  accepted-action failure, draft/media preservation and verified Gemini recovery
  on a new turn after the outage cooldown.
- `VoiceAvailabilityTest` checks bounded availability probing, cooldown/recovery,
  exception and timeout routing, and external cancellation.
- `CameraEnumerationFailureDeviceTest` requires
  `garageaidCameraEnumerationFailure=true` and a fresh instrumentation process.
  It deliberately fails the real CameraX factory initialization, then sends an
  ordinary typed “Use…” question through the native service and authenticated AI
  transport. The persisted payload reports the inventory failure, retains the
  effective/configured camera identities and contains no fabricated views.
  Its separate `garageaidCameraEnumerationDelay=cancel` and `newer` cases hold
  real CameraX initialization until an explicit cancellation or newer question
  has been processed. Releasing initialization must send no canceled question
  and must preserve the newer question. Each case needs a fresh process.
  These fixtures use typed input and do not inject spoken audio.
- Backend pipeline checks `camera_inventory_labeled_views_and_selection_complete_in_one_turn`,
  `camera_switch_refreshes_video_capability_within_the_same_turn`, and
  `setup_guide_rejects_model_actions_before_execution` exercise authenticated
  turns, source mismatch rejection, shared camera context updates and read-only
  setup enforcement.

Use explicitly selected emulator serials for device tests. Front/rear IDs are
fixture assumptions, not universal Android camera IDs. Check the actual inventory
before a run; one inherited emulator exposed a rear camera as ID `1` and therefore
could not satisfy the two-camera fixture's assertions.

## Evidence boundary

Emulated CameraX views and native permissions exercise Android software paths.
The provider fixture verifies authenticated transport, action dispatch and failure
recovery; it is not a live Gemini model test or proof of visual reasoning accuracy.
Exact timing boundaries are deterministic clock-input tests; recording checks use
real short recordings and an aged persisted timestamp rather than waiting through
an entire two-minute recording. Separate process phases verify actual restart,
not merely construction of another preferences object.

USB/UVC uses the app's direct Android USB transport, with explicit Android camera
and USB-device consent. Physical USB capture, particular UVC models and reconnect
compatibility were not tested by the emulator checks. Identical USB vendor/product
pairs cannot be distinguished safely; connect one at a time. Additional phone
cameras are exposed when supported by CameraX. IP camera transport is absent and
headset camera support is disabled; these gaps are reported to the assistant.
Screen capture remains photo-only and requires separate Android sharing consent.
A recording pin belongs to a random process identity, so a recording keeps its
camera active while the process runs and cannot leave a permanent pin after a
process restart or PID reuse. Stop commits the latest use before releasing the
pin. Each AI turn, including setup and OBD help, carries the current camera
inventory and effective/configured selection. One snapshot supplies inventory
flags and settings; ordinary assistant capabilities use that same snapshot.
Read-only guides keep action capabilities empty. No unsupported source is silently
replaced with a different camera.
