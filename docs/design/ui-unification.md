# GarageAid UI unification

Native Compose adoption record, December 10, 2026.

## Native adoption

The owner subsequently requested implementation and merger of the shared rules
into the incumbent guides. This adopts the existing cobalt/slate light and dark
roles, Material typography and spacing. Root DESIGN.md specifies the native design.

Implemented source establishes these shared contracts:

- `TaskAction.kt` uses a 48dp icon button with the existing 24dp native glyph,
  primary filled and secondary native variants, a `TooltipBox` hint and the same
  accessible action name. Task actions across regular screens share this
  geometry; content, navigation, choices, filters and decision text stay readable.
- `SettingsUi.kt` retains grouped Configuration navigation, 80dp minimum shared
  destination and choice rows, and native outlined editors. Help and About are
  separate; AI Voice assistance and Local playback are separate. Native playback
  and recording limits keep their labeled sliders, and compact Cars keeps its
  existing record sizing and selected state. The unused legacy `ActionRail`
  dimensions are not current task-action tokens.
- `WorkbenchUi.kt` separates client contact, linked cars and client work history.
  Job status has its own choice-and-save destination; work entries remain on the
  job. Opening a destination does not change a saved record.
- `DeviceAccessUi.kt` supplies one stateful access control for microphone, camera,
  selected USB attachment and Bluetooth across configuration, guide and recovery
  surfaces. Passive known state is distinguished from unknown; unknown never
  means configured. The same button opens relevant Android settings or device
  consent. USB camera readiness requires both app CAMERA permission and consent
  for the selected attachment. Bluetooth access never proves pairing or vehicle
  communication. Denial and settings return preserve current work.
- `MediaCaptureUi.kt` keeps local photo/video viewfinders on the shared camera,
  explicit capture/start/stop actions and source/access changes locked during
  recording or finalization. An access grant does not start a task. Opening an
  explicitly selected capture page may show its live preview; recording and
  taking a photo still require their deliberate actions.
- `SetupGuide.kt` remains its own illustrated assistant-led six-step guide with
  header, read-aloud action, progress, questions, explicit access and final review.
  Its readable Continue / Finish controls are retained. `MainActivity.kt` reports
  `/setup` ahead of the underlying page while the guide is active. Ordinary
  `WorkspaceTopBar` title, Back, Talk/Stop, Configuration and Pin behavior is
  preserved; regular settings do not replace onboarding.

Gemini remains automatic with Vosk fallback and no setup provider question;
accepted actions are not replayed. The one shared camera, its 120-second memory,
source-labeled inspection, baked-in server access and backend-only AI keys retain
the binding [onboarding contract](onboarding.md#binding-product-rules).

Native validation recorded during this adoption includes the integrated phone
unification flow and four UI filesystem device checks, the tablet unification
flow, all four local-media device checks (photo, narrated video, explicit start/stop,
permission recovery, Back finalization, limits and recreation), JVM unit tests,
Android build and lint. These are software/emulator checks;
no physical USB/OBD qualification, full TalkBack conformance or exhaustive native
large-font/dark-theme coverage is claimed. The independent native finish review found one contrast issue: the app's Dark
appearance left Android status-bar icons dark when the system appearance was
Light. The device-family roots derive system-bar icon appearance from the selected app
theme. The original phone and tablet captures were replaced and rescored:
`disposition: ship`, no correction-batch regressions. This final verdict covers
that scored status-bar fix, not a new whole-app review. A general fresh-context
reviewer substituted for the unavailable specialized Impeccable reviewer.

Final local results: 247 JVM tests, eight UI tooling tests, Android debug and
instrumentation builds, lint, native catalog (952 definitions) and pinned OBD SDK
checks passed. Integrated phone unification and four UI filesystem checks passed;
the final phone/tablet unification recaptures and the separate settings
recreation/cancel/theme check passed. All four local photo/video device scenarios
passed with the emulator's virtual camera and audio.
