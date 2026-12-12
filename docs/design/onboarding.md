# Assistant-led setup and camera contract

Status: the original assistant-led setup and camera contract was implemented in
the native Android app for 0.9.0. The 2026-12-10 native UI adoption also implements
the shared access controls and separate guide structure in binding rules 14–15.
Native evidence and its limits are recorded below and in
[the UI unification adoption record](ui-unification.md#native-adoption).
The public browser preview remains simulated.

## Binding product rules

These requirements come from the owner's 2026-12-07 instructions and subsequent
2026-12-10 access-button directive, and take priority
over older statements that local voice is the default or provider fallback is forbidden.

1. **Gemini first.** A fresh installation prefers Gemini AI voice automatically.
   Setup must never ask the user to select an AI, speech, or transcription provider.
2. **Vosk fallback.** If Gemini is unavailable (including missing configuration,
   unsupported service, timeout, quota or connection failure), use bundled local
   Vosk recognition and keep local commands useful. Explain the active mode in
   plain English. Do not overwrite the preferred provider; recover Gemini when
   availability is verified. Vosk does not provide offline AI answers.
3. **No duplicate effects.** A provider failure must never replay an accepted
   question, capture, upload, confirmation, or configuration action. Switch the
   input path safely; offer retry when completion is uncertain. Preserve history,
   media, selected devices and the user's progress.
4. **The assistant is the guide.** First-run configuration is a conversation with
   the assistant, with concise visual explanations and contextual questions.
   A disconnected form or mandatory provider-selection dialog is unacceptable.
5. **Explain before applying.** Every setting being established must show its
   purpose, current/default value, practical effect and how to change it later.
   Use meaningful imagery, readable text and optional spoken explanations.
6. **Consent stays explicit.** AI explanations cannot grant OS permissions,
   start recording, or authorize uploads. Ask for each permission in context.
   Denial must leave an understandable recovery path and preserve progress.
7. **Ready without credentials.** Use the app's preconfigured server and app
   token; keep provider keys on the backend. Normal first-run setup must not
   request a URL, token or AI key. The server address and app token are set at
   build time. A deployment failure gets a recovery message.
8. **Graceful guidance.** Setup must remain usable without Gemini: the same
   illustrated guide and local controls remain available, with honest offline
   explanations. Never imply a scripted fallback is a working model.
9. **Accessible and resumable.** Text and touch alternatives, Back, clear
   progress, a review before completion, and retained choices are required.
   Finishing the guide alone never starts the microphone or camera.
10. **Enforce the contract.** Future implementation/review must verify default
    selection, all Gemini-unavailable paths, safe recovery, no repeated actions,
    permission denial, interrupted setup and every setting's explanation.
    Do not weaken these rules without an explicit owner instruction.

11. **One camera choice.** Use a single shared camera configuration for photos
    and video. Never ask the user to configure photo and video cameras separately.
    This supersedes earlier independent-source requirements for the new flow.
12. **Camera memory follows use.** Persist the active camera across process and
    dialog changes for 120 seconds after its last successful use. At exactly
    120 seconds, resolve to the configured default. Successful selected-camera
    photos/previews refresh the timer; recording keeps its camera active through
    stop. An explicit AI or user selection applies immediately and wins until
    first use, when the timer starts again. Opening/closing dialogs, waking,
    sleeping, and rotation never establish the expiry time. Inspecting another
    camera does not silently select it.
13. **Expose supported cameras honestly.** Give AI the current inventory with IDs,
    names, photo/video support, connection and permission state, selected camera
    and configured default. Allow explicit front/rear/named selection and
    sequential source-labeled inspection of up to four views per tool request.
    Never invent views or claim unsupported hardware is connected.

14. **One access button per capability.** Microphone, camera, selected USB device
    and Bluetooth access use one stateful button. Read status passively where
    Android permits it, show Configured / Access needed / Cannot verify access,
    and open the relevant Android settings or system consent screen from that
    same button. Never split checking, allowing and settings into separate app
    buttons. USB consent is per selected attachment; Bluetooth permission does
    not prove pairing or vehicle communication. Preserve drafts after denial
    and return, and never prompt or start a task merely to read access status.
    See [the binding design rule](../../DESIGN.md#device-access--binding-owner-rule).

15. **Onboarding stays separate.** Keep its illustrated assistant-led steps,
    consent, progress, review and recovery in the onboarding flow. Regular
    settings and recovery use their own page hierarchy. Reusing the one access
    button does not justify merging or removing an onboarding consent step.

## Scope and visitor mode

Operate. English-speaking mechanics configure the helper name, shared photo/video
camera, permissions and recording limits, then learn the wake phrase. Gemini
selection and the preconfigured server are explained as automatic settings.
Advanced OBD, USB and model administration remain contextual later settings.

## Direction contract

THESIS: An assistant teaches each choice in the same conversation it helps set
up; no provider questionnaire. OWN-WORLD: inherit GarageAid's cobalt, white and
slate semantic colors, native-sized buttons and system type; workshop-object
illustrations explain speech, cameras and media. STORY: meet the guide, choose a
name and view, understand permissions and storage, review, then enter the app.
FIRST VIEWPORT: the phone preview opens with assistant identity, one contextual
illustration, a short welcome, automatic voice status and one setup action;
desktop review controls and notes sit outside the phone. FORM: seed: none
(pinned), “initial configuration work via AI assistent with good imagery ... it
should be guide”; a local extension of the existing first-run flow. Signature
interaction: an availability switch demonstrates automatic Vosk fallback while
preserving the current step and choices. Motion: a short step fade respects
reduced motion. FINISH: unreviewed and undocumented is unfinished; this build ends
with the finish review, the verdict, DESIGN.md, and every shipping raster
carrying its provenance.

## Prototype boundaries

`design/onboarding/` contains only public design files. The assistant replies,
provider availability, device list and Android permission dialogs are simulated
and visibly labeled outside the app preview. No backend token, AI key, real
account, device access, upload or recording is used. Optional speech playback
uses the browser's installed speech synthesis. Questions have contextual,
scripted answers, not model-generated replies.

The review controls can switch Gemini availability, revisit steps, restart the
demo and inspect the final configuration. Browser choices persist locally for
review convenience. These simulated controls are separate from the native implementation.

## Run the design preview

From the repository root:

```sh
python3 -m http.server 19080 --bind 0.0.0.0 --directory design/onboarding
```

Open `http://<workstation-LAN-IP>:19080/` on the same network. The directory being
served contains only public prototype assets. `?step=2` opens the shared-camera
step; `?step=3&gemini=off` opens the Vosk fallback demonstration.

Artwork provenance and the exact generation prompt are recorded in
[onboarding-assets.md](onboarding-assets.md). The existing native `DESIGN.md`
remains the system authority; this draft extends its cobalt/white visual language.

## Draft verification

The browser interaction check covers the complete guide, one shared camera,
permission denial/grant, conversational name changes with confirmation,
Gemini-to-Vosk fallback and recovery, reload persistence and completion. All six
steps were checked for horizontal overflow at 320, 390 and 1440 pixels.

Desktop, mobile, shared-camera, fallback and final-review screens were visually
captured. The independent review requested one mobile start-button correction;
that fix was recaptured and scored resolved, with `disposition: ship` for the
scored fix. These checks validate the browser draft only.

## Native implementation and verification

The six-step Compose guide persists progress, explains preconfigured server
access and Gemini/Vosk, offers contextual AI questions through a separate
read-only setup context, requests permissions explicitly, reviews choices and
finishes without starting listening or capture. Explanations can be read aloud.
The native microphone step uses one shared stateful access button alongside
visible purpose and consent text. It observes Android access, reports Configured,
Access needed or Cannot verify access, and opens Android app settings from that
same button. Continue without microphone remains a guide navigation action, not
a second access control. The shared-camera step uses the same access-row family,
including attachment-specific USB consent. Returning from Android refreshes
access without losing choices; the final review links back to the relevant step.
No grant or guide completion starts listening or capture.

The illustrated six-step guide retains its own helper header, read-aloud control,
progress, questions, retained conversation and final review, separate from the
regular task shell. The UI filesystem reports `/setup` while the guide is active,
ahead of any underlying daily page. Regular Help enters it explicitly. Its
explanatory Continue / Finish controls remain readable; shared access-button
geometry does not merge the guide with ordinary configuration. The earlier
conversation action-strip hint described in historical design sections is not
the current Personal/Workshop shell.

The name step starts with an empty editable field on a fresh install. Bob, Sam,
Max and Jack are optional suggestions. The guide explains that one or two
syllables are quicker to say and repeat while working; it accepts one or two
words of English letters, up to 24 characters, with a two-character minimum.
Negation/conditional command words are excluded to preserve explicit consent.
Unaccepted name drafts survive activity/process recreation; Continue accepts the
name. Settings uses the same editor. Existing names remain valid. Common English
spellings are recommended honestly: unusual names can require the on-screen wake
button because the bundled local speech vocabulary is finite. See
[Vosk vocabulary documentation](https://alphacephei.com/vosk/lm).
Missing AI leaves the illustrated local guide usable; subsequent questions
recheck availability without replaying a failed question.

Phone CameraX and connected USB/UVC cameras share one configured default.
Camera tools run through the existing authenticated, at-most-once action path.
The model can inventory cameras, inspect distinct source-labeled views, and
select a camera; local front/rear commands also work through Vosk. Camera
switching and inspection are blocked during recording. Screen capture remains
photo-only with separate Android consent. IP cameras and parked headset
transports are not presented as working integrations.

Backend tests cover inventory, multi-view inspection, mismatched source
rejection, selection context updates, replay safety and setup action rejection.
JVM tests cover the exact expiry boundary and explicit selection precedence.
Android build, unit tests and lint, backend tests and Clippy, and release
configuration tests pass. Device-test results are recorded in the release PR.

The [native setup and camera verification contract](native-setup-camera-verification.md)
maps current acceptance checks to native paths and states their software and
physical-hardware limits. Setup camera suggestions remain drafts until Finish;
question drafts and local setup conversation survive interruption without replay.
Recording pins the shared camera for the lifetime of the recording process, and
each AI turn carries one camera snapshot across inventory and settings. Ordinary
assistant capabilities use that snapshot. First-run setup and vehicle-help
questions remain read-only; the foreground dongle configuration guide exposes
only its bounded guide operations, without camera, read or upload authority.

## Contextual OBD setup

Camera setup is available from Settings. Diagnostics opens Adapter in Personal
and the Adapters registry in Workshop. OBD connection controls precede car registration and
ECU reads. The guide explains supported Bluetooth Classic SPP, OBDLink CX BLE,
Wi-Fi TCP and FTDI USB profiles; pairing, permissions, discovery, reads and sending
remain separate actions. The foreground configuration guide shares its actual
page, draft, listed identities and allowed operations with AI. AI can navigate
or edit one draft step per question; device controls and Save require visible
local confirmation, and Android retains permission/PIN consent. Separate vehicle
help remains read-only. Local instructions and controls remain usable when AI is
unavailable. See [the dongle delivery record](dongle-setup.md) for extension
verification and the scoped finish-review result.

In an active conversation the assistant can refresh phone adapter status, open
OBD setup, and request Android pairing for the user's explicitly selected
Bluetooth adapter after “Pair selected adapter.” Pairing uses the authenticated,
at-most-once device-action path; an uncertain attempt is never replayed by recovery
or repeated in the same turn. Android retains permission and pairing consent.
Pairing does not establish a vehicle connection. A physical adapter was not used
for the emulator UI and simulated backend verification.

Screen capture remains exposed to AI with its separate Android consent, and is
omitted from the user-facing shared-camera picker at the owner's request.
