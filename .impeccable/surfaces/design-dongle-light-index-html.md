---
version: 1
slug: "design-dongle-light-index-html"
primary_target: "design/dongle-light/index.html"
related_targets: ["design/dongle-light/styles.css","design/dongle-light/app.js"]
---

# Lightweight OBD setup draft

Mode: Operate. Browser review artifact for the existing native OBD guide; all hardware, Android prompts and assistant replies are simulated. Existing DESIGN.md remains authoritative. Confirmed delivery: clickable draft for review, served on the owner's LAN.

## Direction contract

THESIS: One short instruction and one next action; disclose hardware detail only where it helps a decision.
OWN-WORLD: Inherit GarageAid cobalt, white/slate semantic roles, system sans, native app bar, 48px preview touch targets, flat choice rows and 24px content inset. Light canvas suits bright workshop use; dark preview retains equivalent hierarchy.
STORY: Choose transport, prepare the adapter, grant contextual access, choose the exact identity, pair/check, review, explicitly save. Vehicle testing is a separate handoff. Help is one focused sheet; local instructions survive unavailable AI.
FIRST VIEWPORT: Quiet app bar, short question, four transport rows, a single Continue footer. Review controls sit outside and after the phone on mobile. The signature interaction replaces the instruction in place as a thin progress bar advances; reduced motion is immediate.
FORM: seed: none (pinned); owner: “too overloaded with text and buttons, draft new lightweight version ... configuration as guide ... each UI ... easy to read.” Distill the existing flow inside the established world, without a visual-world replacement.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Boundaries

Four supported branches: Classic SPP, CX BLE, Wi-Fi TCP and FTDI USB. No car registration, ECU reads or upload within configuration. No automatic hardware effects, guessed PINs, universal Wi-Fi address, simulated online model or replay on recovery. Accepted choices persist; restoring an interrupted operation requires explicit status reconciliation. Full native behavior and accessibility need native implementation and device verification. No raster assets.

## Delivery

Implemented in `design/dongle-light/`; explanation and native handoff mapping in `docs/design/obd-lightweight-setup.md`. Existing DESIGN.md preserved. Four-transport browser verification passes, including recovery, reload, explicit save, keyboard selection and 320/390/768/1440 widths with dark and doubled text. First-viewport checks pass. Required seven renders and the corrected open prompt were captured with Impeccable. Independent review requested one prompt-hierarchy fix; the verdict pass scored it resolved with `disposition: ship`, at that fix's scope. Report: `.impeccable/review/obd-light/finish-review.md`. Browser evidence establishes neither native nor physical adapter verification. No rasters ship.
