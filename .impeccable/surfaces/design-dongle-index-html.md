---
version: 1
slug: "design-dongle-index-html"
primary_target: "design/dongle/index.html"
related_targets: ["design/dongle/app.js","design/dongle/styles.css"]
---

# Dedicated OBD dongle configuration

Mode: Operate. Extension of the existing contextual OBD guide, following GarageAid Android's established native components. Browser artifact: design/dongle/index.html; this is a simulated design draft, not native delivery.

English-speaking mechanics connect a supported adapter while beside a parked vehicle. The job is to explain the physical action, obtain the appropriate Android consent, retain explicit device identity, and hand off to a separate vehicle test. Bluetooth is priority #1, followed by its supported BLE branch, Wi-Fi and USB. All four have complete branches and directly visible design tabs. No initial AI/provider choice, credential request, automatic read or upload.

## Direction contract

THESIS: Give each physical and phone action a dedicated page; a quiet dongle overview holds configuration and a resumable guide handles connection.

OWN-WORLD: Inherit cobalt, white/slate and semantic dark tokens, system sans, Material-style app bars, 48px preview targets and flat settings rows. Workshop lighting favors the existing light default; dark remains selectable.

STORY: Open dongle settings, identify the connection, follow the cable or pairing instructions, select a device, grant access, review configuration, then deliberately test a selected vehicle. Recovery explains the observed failure and keeps accepted choices.

FIRST VIEWPORT: Desktop review navigation flanks a 404px Android-style canvas. Inside it a Back bar, OBD dongle title, a short assistant explanation, and four native connection rows: Bluetooth first, Bluetooth LE, Wi-Fi and USB cable. Each opens its complete guide; the Bluetooth row is the first primary task action. Mobile removes the side panels from the app viewport.

FORM: seed: none (pinned), “separate page ... configuration options and peering flows”; extend the existing staged contextual guide rather than create a new identity. Signature interaction: each physical step becomes a receipt on the review page; simulated detach preserves configuration but invalidates device access and test evidence. State changes use short native-style feedback and respect reduced motion. Code-led.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance

## Boundaries and verification

No native code changes. Keep root DESIGN.md and .impeccable/design.json intact; compare this local extension against them. Screenshots validate this browser draft only. No hardware compatibility, TalkBack or native permission rendering claim. Diagrams are labeled geometry, not product photos. All sample hardware identities, vehicles and results are illustrative. Android dialogs are visibly simulated. Physical instructions defer ignition, LEDs and PIN to the specific manual; never invent universal pairing buttons, PINs or USB serial speeds.

## Owner correction

The owner rejected USB-only discoverability and the unexplained Host/OTG label. All connection designs are directly exposed; Bluetooth is priority #1 and the fresh preview uses Classic as the first design context. Normal installs and native runtime defaults are unchanged. The USB diagram says USB adapter, with plain cable instructions.
