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

THESIS: A compact roster becomes a workspace only for the car being inspected.
OWN-WORLD: semantic cobalt selection tint, quiet outlined 16dp containers,
Material type and 48dp controls; follow workshop light through system theme.
STORY: scan identity and selected state, open details without selecting, use or
edit a car, manage its knowledge, or continue with No car. Preserve saved evidence.
FIRST VIEWPORT: Cars app bar with Add car and sync menu; a short new-readings
explanation; No car and tightly spaced two-line car headers. Selected headers
use a pale cobalt field and explicit In use label. Details reveal profile actions,
VIN, notes and knowledge together. The editor groups Model/Year when space allows,
places compact Scan/Paste/Dictate actions beside VIN, and keeps Save above the IME.
FORM: ranked candidates: 1 expandable profile list; 2 master/detail; 3 radio roster;
4 searchable roster; 5 selected-state roster with inline workspace; 6 task tabs;
7 detail sheet. Assigned candidate 5 leads (dealt 5, 1, 4); seed: b3298f047a4caf23.
The owner delegated the choice. Immediate disclosure preserves list position;
no decorative motion, new palette, imagery or navigation model.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.
