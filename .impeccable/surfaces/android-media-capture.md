# Native local media capture

Mode: Operate. Extend the existing Android Capture media workspace using the
GarageAid Material 3 system. Mechanics frame a photo or video, capture explicitly,
and find saved local files without a conversation or provider dependency.

THESIS: Touch capture opens a local camera viewfinder and directly saves media.
OWN-WORLD: Existing semantic Material colors, native typography, 48dp minimum
controls, shared app bar and bounded scrollable workspace; no new visual system.
STORY: Capture media → Take photo or Record video → live shared-camera view →
Capture photo or Start/Stop recording → local save confirmation → Browse saved
files. Camera and microphone permissions have contextual local recovery. Leaving
or backgrounding an active video stops and saves it without replaying recording.
FIRST VIEWPORT: A source-labeled live preview leads the photo/video screen, with
an explicit capture control. Record video includes a timer and Stop recording.
FORM: seed: none (pinned); native camera viewfinder within the existing workspace.
Signature interaction: the same camera view remains visible while recording,
then the screen confirms a successful local save. No assistant command is sent.
FINISH: Build, unit tests, lint and emulator interaction checks; rendered phone,
dark/enlarged text and tablet captures; independent bounded finish review.

No generated imagery. Camera frames are actual device input; emulator scenes are
test fixtures. Backend capability checks are independent of local capture. Voice
pauses before the camera opens to release shared microphone/camera ownership.
