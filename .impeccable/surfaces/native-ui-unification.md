# GarageAid native UI unification

Mode: Operate. Extend current Android Configuration and Cars; preserve cobalt/slate Material roles and the existing WorkspaceTopBar.

THESIS: A single task per page, shared 48dp icon actions with accessible hints, readable content and independently scoped device access.
OWN-WORLD: Native Material typography, semantic light/dark color roles, authored 24dp vector icons, 80dp settings/choice rows, existing compact selected car records.
STORY: Select a task, inspect its own information, edit or grant access deliberately, save or cancel. Client contact/cars/history, job status, voice/playback and Help/About have independent destinations. Local photo/video viewfinders are inherited from current main and use the new shared controls.
FIRST VIEWPORT: The unchanged native top bar owns the task title and Back/Talk/Settings/Pin. Bounded content uses the same rows and icon controls. Onboarding has its own illustrated guide header, progress and consent; it is separate from regular UI.
FORM: seed: none (pinned), owner asked for Configuration/Cars references, icon-only actions with hints, consistent sizes, one purpose per page, unchanged top bar and separate onboarding. This extends the existing visual world; no new comp or raster generation.

Native validation uses API36 emulator fixtures with synthetic contacts/jobs, an offline loopback account and real Compose semantics. No detector ran: native code is outside the HTML/CSS detector. Existing illustrative artwork and native vector assets are retained. No physical USB/OBD qualification or TalkBack conformance is claimed.


ADOPTION: Shared native TaskAction and DeviceAccessRow components now implement
regular task-action geometry and single stateful access controls. Root DESIGN.md
and .impeccable/design.json merge these observed contracts into the incumbent
system; existing colors, Material typography, compact Cars and unrelated tokens
are retained. Client contact/cars/history and job status, Help/About and AI
voice/local playback are focused destinations. Onboarding retains its own
illustrated guide header/progress and readable continuation controls. Browser
proposal tables remain historical rather than exact native parity claims.
Native software/emulator checks are recorded in docs/design/ui-unification.md;
the independent native finish review found one system-bar contrast issue. The
selected app theme now determines system icon contrast; same-path phone and
tablet recaptures scored resolved with `disposition: ship`, limited to that fix.
The specialized reviewer was unavailable; a fresh general reviewer substituted. No physical hardware or full
accessibility qualification is inferred from these checks.
