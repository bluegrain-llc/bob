# Bob — product context

<!-- impeccable:product-schema 1 -->

## Platform

android

Bob is a native Android 11+ application built with Kotlin, Jetpack Compose and Material 3, backed by a separately deployed Rust service. This record describes the Android assistant in this repository.

## Users

The primary users are Russian-speaking mechanics working hands-free in a workshop. The owner confirmed this audience during initialization on 2026-12-06.

Users need to ask questions, show a part or its markings, and capture photos or narrated video while continuing their work. Voice is the core interaction; on-screen controls and typed questions provide another way to perform the same tasks.

## Product Purpose

Bob helps a mechanic converse with an AI assistant about their work and the images they choose to show it. It combines Russian voice interaction, persistent dialogs, and local photo/video capture.

Success means the user can activate Bob deliberately, ask follow-up questions without repeating his name, capture useful media, and continue the selected conversation without losing files or drafts when an operation fails.

## Positioning

The product combines local Russian wake and command recognition with on-demand visual context and a private local media library. Taking a photo or recording a video is useful independently of an AI request and works without a backend connection. Online questions use the configured backend and model provider.

This is a product mechanism, not a claim of market exclusivity or proven repair accuracy.

## Operating Context

- On phones, keep the interface in portrait when the device turns, as requested by the owner. Larger screens retain adaptive orientation.
- The phone accompanies workshop work. Hands-free controls must remain practical when touching or reading the phone is inconvenient.
- After setup, opening Bob starts wake-only listening: **Спит**. **«Боб, проснись»** enters conversational listening: **Слушает**. Ordinary speech while asleep does not start AI questions.
- While awake, complete questions enter the selected dialog without another wake phrase. **«Боб, спи»** ends conversational listening and retains the dialog. **Остановить** releases the microphone and capture resources; wake words cannot work while fully stopped.
- The main app surfaces are the conversation, dialogs, media library and configuration. Spoken management commands and on-screen actions share the same underlying operations.
- Photos and video can come from phone cameras or a connected UVC USB camera. Screen capture is a separate photo source. Photo and video sources are selected independently.
- Russian TTS provides spoken answers, with a written answer retained on screen. During video recording, AI replies stay on screen instead of being spoken into the recording.

## Capabilities and Constraints

The owner confirmed a future product direction on 2026-12-06: pair different cameras and other hardware, including OBD readers. The native device destination lists available cameras, supports independent photo/video sources, and reserves a clearly unavailable OBD-II row for future adapters. OBD pairing and diagnostic data are proposed features, not current functionality; adapter protocols and compatibility remain undecided.

- Dialog selection, history, drafts, settings and ready media persist. Startup and process recovery return to wake-only listening; interrupted requests and device actions are not replayed automatically.
- Local commands capture photos and start/stop video without uploading the media. A visual question can authorize a model-requested fresh photo or reuse of a relevant photo from the current dialog. Unrelated library photos are not uploaded automatically.
- Follow-up questions about an existing photo should reuse that image. A request for a fresh view should capture a new image. The interface must preserve this distinction.
- Videos are saved locally with phone microphone audio. Uploading a saved video for analysis is a separate explicit action; analysis uses sampled frames and a transcript, not an asserted continuous view of motion.
- One microphone stream supplies recognition and video audio. Recognition remains available during replies, photo capture and recording; local stop, sleep and cancellation controls remain available offline.
- Camera/USB permissions and Android screen-capture consent apply. USB compatibility depends on the connected device; duplicate identical USB camera models are rejected rather than selected ambiguously. Bluetooth headset support is currently parked and disabled.
- Screen video recording is unavailable. Camera video uses H.264/AAC, with default limits of 120 seconds and 200 MiB. Only successfully finalized recordings become available in the library.
- Local Vosk transcription is the default. Android on-device recognition is an alternative on supported devices; paid OpenAI transcription is an explicit choice. There is no silent paid transcription fallback.
- AI answers require the configured backend and provider account. Provider changes and credentials are explicit deployment settings; failures do not silently switch accounts or providers.
- Deletion previews identify the affected items and require explicit confirmation. Configuration proposals also require explicit application. Local capture, sending, cancellation and destructive actions must remain distinguishable.
- Private media and credentials belong in app/private deployment storage. Repository documentation must not include credentials, configured APKs or private camera images.

## Brand Commitments

- The owner selected the conversation-first cobalt/white design direction on 2026-12-06, and requested a less loaded interface. Prioritize the conversation, a compact composer, and progressive disclosure for capture actions, settings and hardware details. The owner selected variant 3, **На ходу**, and requested a horizontally scrollable bottom icon strip. The centered action shows its Russian voice phrase; scrolling changes focus without executing the action. Camera, keyboard, device, media and dialog access remain available. The owner requested short phrases such as «Боб, фото» instead of «Боб, сделай фото». Use the pattern «Боб, <action>» for focused hints. The native speech router now supports the short capture and navigation phrases while awake; existing longer command forms remain accepted. Native screens implement this direction in Bob 0.5.0.

- The user-facing name is **Боб**; English documentation also uses **Bob**.
- The assistant, controls, status messages and recovery instructions are Russian-first. Assistant answers are direct and concise by default.
- Keep established command terminology, especially **Спит**, **Слушает**, **Остановить**, **Диалоги**, **Медиа** and **Конфигурация**.
- The existing app icon is at `android/app/src/main/res/drawable/ic_bob.xml`.

## Evidence on Hand

- `.impeccable/mocks/decision/light-conversation/`: approved browser references for the main screen, Configuration, Dialogs, Media and asset details, now implemented with native Compose in Bob 0.5.0.
- `README.md`: current product overview, setup, supported sources and operating constraints.
- `docs/dialogs-and-media.md`: dialog, media, configuration and API behavior. Some older lifecycle paragraphs describe earlier behavior; reconcile against current implementation and verification notes before relying on them.
- `docs/verification.md`: dated backend and physical-phone checks, including direct USB capture, shared microphone ownership and recording while the activity is backgrounded. These checks do not establish compatibility with every camera or workshop noise conditions.
- `docs/latency.md`: measured experiments and their limits; individual measurements must not become general performance promises.
- `android/app/src/main/java/dev/bob/assistant/MainActivity.kt`: current app surfaces and Russian interface copy.
- `android/app/src/main/java/dev/bob/assistant/BobService.kt`: current interaction and capture orchestration.
- `backend/src/bob_instructions.txt`: assistant behavior, image reuse, tool boundaries and confirmation rules.
- `docs/interaction-plan.md` is a historical proposal, not the authority for current shipped behavior.

There is no confirmed customer testimonial, repair-accuracy benchmark, pricing claim or market-comparison evidence in this product record. Do not invent them.

## Product Principles

1. Keep the mechanic working: make the core workflow usable by voice, with visible controls and readable answers available when needed.
2. Make listening and capture intentional: distinguish wake-only listening, conversational listening, local recording and sending media.
3. Preserve the user's work: retain dialogs, drafts and ready files through failures without repeating side effects.
4. Keep visual context faithful: reuse the requested photo, acquire a fresh view when needed, and report capture failures without inventing observations.
5. Keep control local and explicit: offline capture and stop controls remain useful; uploads, paid providers and destructive actions require the appropriate user intent.

## Accessibility & Inclusion

Hands-free operation and Russian speech/text are established product needs. Written answers and on-screen controls supplement spoken interaction; recovery instructions must remain understandable when audio is unavailable.

A formal accessibility conformance target, additional interface languages and tablet-specific product requirements remain open decisions. Do not claim TalkBack, large-font or tablet coverage without checking the relevant build on those configurations.
