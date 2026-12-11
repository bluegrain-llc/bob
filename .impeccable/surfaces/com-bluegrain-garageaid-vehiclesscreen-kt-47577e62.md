---
version: 1
slug: "com-bluegrain-garageaid-vehiclesscreen-kt-47577e62"
primary_target: "android/app/src/main/java/com/bluegrain/garageaid/VehiclesScreen.kt"
related_targets: ["android/app/src/main/java/com/bluegrain/garageaid/CarKnowledgeUi.kt","android/app/src/main/java/com/bluegrain/garageaid/VinEntryScreen.kt","android/app/src/main/java/com/bluegrain/garageaid/CarFilesScreen.kt"]
---

# Compact Cars workspace

Mode: Operate. Mechanics choose optional context for new readings and manage
profiles and offline knowledge. This redesign stays within GarageAid's owner
approved native cobalt/slate Material system. The owner's December 9 refinement
adds immediate user-initiated VIN scanning, existing-photo recognition and car
file folders with optional file notes, retaining the shared camera contract.

## Direction contract

THESIS: A compact fixed roster keeps the selected car marked and first; management opens through separate actions.
OWN-WORLD: existing cobalt/slate semantic roles, native Material type, quiet 12dp outlined rows and 48dp controls. System light/dark theme and scalable text remain authoritative.
STORY: tap identity to select or clear it, edit through its icon, and open real knowledge download UI through one status icon. Preserve saved evidence, explicit consent and reviewed VIN/issue actions.
FIRST VIEWPORT: Cars app bar with Add car at the far right, followed directly by nonexpandable two-line rows. The owner removed the sync action and its overflow menu. A tonal fill, outline and check identify the active car at the top. Full VIN follows the year and wraps when needed. No selection chip, No car row or readings explanation. Edit, files and knowledge remain separate 48dp controls.
FORM: seed: none (pinned). The owner explicitly chose fixed rows, active-first ordering and full VIN within the existing native cobalt/slate Material system, then authorized native implementation and merge. Knowledge opens a separate screen, returning to the roster keeps explicit downloads running, and cancellation before commit retains the installed package. Existing editor groups Model/Year when possible and fixes Save/Cancel above IME. No new palette, decorative motion or raster assets.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## VIN and files refinement

Scan opens the working shared camera after the user's tap and any Android
permission request. Choose photo opens the system image picker. Camera settings
appear after failure; Back and manual entry release acquisition. AI invitations
still await a local Start action. Paste and Dictate buttons are removed as requested.
Recognized VINs retain editable review and explicit draft replacement.

Each saved car has a Files screen with Add files and Browse files. All attachment
types stay local in an account-scoped folder. Android Files manages content and
subfolders; the app provides optional file notes. Stable file IDs retain notes
through renaming. See docs/design/car-files.md for the storage and verification
contract. Native screenshots use synthetic fixtures; there are no new raster assets.
