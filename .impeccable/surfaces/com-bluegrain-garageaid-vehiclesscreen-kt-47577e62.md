---
version: 1
slug: "com-bluegrain-garageaid-vehiclesscreen-kt-47577e62"
primary_target: "android/app/src/main/java/com/bluegrain/garageaid/VehiclesScreen.kt"
related_targets: ["android/app/src/main/java/com/bluegrain/garageaid/CarKnowledgeUi.kt","android/app/src/main/java/com/bluegrain/garageaid/VinEntryScreen.kt"]
---

# Compact Cars workspace

Mode: Operate. Mechanics choose optional context for new readings and manage
profiles and offline knowledge. This redesign stays within GarageAid's owner
approved native cobalt/slate Material system. No provider, camera or acquisition
behavior changes. The owner requested implementation and merge without approval.

## Direction contract

THESIS: A compact fixed roster keeps the selected car marked and first; management opens through separate actions.
OWN-WORLD: existing cobalt/slate semantic roles, native Material type, quiet 12dp outlined rows and 48dp controls. System light/dark theme and scalable text remain authoritative.
STORY: tap identity to select or clear it, edit through its icon, and open real knowledge download UI through one status icon. Preserve saved evidence, explicit consent and reviewed VIN/issue actions.
FIRST VIEWPORT: Cars app bar with Add car and sync menu, followed directly by nonexpandable two-line rows. A tonal fill, outline and check identify the active car at the top. Full VIN follows the year and wraps when needed. No selection chip, No car row or readings explanation. Edit and knowledge remain separate 48dp controls.
FORM: seed: none (pinned). The owner explicitly chose fixed rows, active-first ordering and full VIN within the existing native cobalt/slate Material system, then authorized native implementation and merge. Knowledge opens a separate screen, returning to the roster keeps explicit downloads running, and cancellation before commit retains the installed package. Existing editor groups Model/Year when possible and fixes Save/Cancel above IME. No new palette, decorative motion or raster assets.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.
