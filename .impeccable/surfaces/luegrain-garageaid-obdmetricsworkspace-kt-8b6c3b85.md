---
version: 1
slug: "luegrain-garageaid-obdmetricsworkspace-kt-8b6c3b85"
primary_target: "android/app/src/main/java/com/bluegrain/garageaid/ObdMetricsWorkspace.kt"
related_targets: ["android/app/src/main/java/com/bluegrain/garageaid/ObdMetricsModel.kt","android/app/src/main/java/com/bluegrain/garageaid/ObdMetricPreferences.kt"]
---

# Native OBD metrics

Mode: Operate. Implement the approved `design/obd-metrics/` flow in native Compose with retained telemetry, optional car context and the existing serialized reader.

## Direction contract

THESIS: The same selected metrics can be read as values or time graphs, now or from saved sessions; focused views arrange the same evidence around a workshop task.

OWN-WORLD: Inherit GarageAid's Material cobalt/slate roles, native type, 48dp targets and system insets. Phone widgets use flat rows, thin separators and 4–8dp internal spacing, with no enclosing card borders. Tablet content can use two columns. Both themes and enlarged text remain usable.

STORY: Choose and reorder metrics, toggle individual Current/Graph presentations, inspect history with one shared cursor, and open source/sample details. A single recording button/icon identifies OBD recording state and starts or stops acquisition explicitly.

FIRST VIEWPORT: Compact native app bar with Back and the persistent recording control; full-width Diagnostics-style SettingRow buttons for Selected metrics, Warm-up, Fuel & air and Electrical, with no readings on the landing menu. Selecting a category opens its readings; Back returns to the menu. Metrics always opens Live without Live/History selectors; explicit saved-recording links retain inspection access. Type rows have the same leading icon, title, supporting text, trailing arrow and separator as Diagnostics; they grow with text scale and scroll with content. Each widget reserves its Current/Graph geometry, labels and source notices even without data or during decoder holds. No Read once or Start monitoring buttons. Signature interaction: a historical cursor updates every widget together without filling missing evidence; drag handles and accessible move actions persist widget order.

Owner refinement verification: regular buttons and stable widget dimensions pass
native layout checks in light/phone and dark/tablet emulator configurations,
including 280/400/720dp widths and 100/130/200% text. Text-fitting assertions cover
large pressure values and long metric names. The complete phone metrics flow,
six JVM projection tests, debug builds and lint pass. Rendered captures and test
logs are retained locally under `artifacts/metrics-stable-layout/`. This
refinement was not installed on the physical phone.

FORM: seed: none (pinned). Owner approved the browser draft, then requested “minimal gap and border between widgets”, “move widgets around”, and a “separate single simple widget that shows status of recording and allows to stop/start it”, “like a button or icon”.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance

## Constraints

Opening, navigation, presentation changes and recreation never start a read. Active recording survives navigation/history; Stop stays visible. Selection changes update active collection only on explicit Apply/Add. New sessions snapshot the optional car; history never changes its identity. Separate ECU traces, source status, decoder holds, actual timestamps and gaps remain honest. No new vehicle-writing, upload or permission path. No synthetic values in production. The approved browser draft remains a prototype.

## Implementation and verification

- Native Compose workspace is wired into navigation, Devices and saved OBD conversation views. Scope and interaction details: `docs/design/obd-metrics.md`.
- The incumbent `DESIGN.md` and `.impeccable/design.json` are preserved. Source and native captures retain semantic cobalt/slate roles, system typography, flat rows, native controls and 48dp actions. The owner-requested phone density uses 4dp row padding and thin separators; larger type stacks controls. The adaptive grid uses available window width.
- Final native capture set: `.impeccable/review/obd-metrics-native/{phone,dark-130,tablet,narrow-200}/`, each containing selected, history, warmup, fuel, electrical and detail viewport captures. Simulator evidence is visibly labeled. No HTML/CSS detector ran on native code.
- Debug/release builds, debug lint and release vital lint passed. All 238 JVM tests passed. Opt-in metrics instrumentation passed on phone, dark 130% text, tablet and narrow 200% text. It exercised drag/menu ordering, selection and presentation persistence, history/cursor, focused pages, recreation and explicit recording against a TCP fixture; no adapter commands occurred before Record or after Stop.
- A production-signed release APK was verified against the existing certificate, baked-in access configuration and 16 KB native/ZIP alignment. Physical phone installation and a fresh Bluetooth/dongle test remain unverified because wireless debugging is offline.
- No shipping rasters were created or replaced; new controls are authored Android vector drawables. Screenshots are development evidence.
- Finish review used a fresh default-agent fallback because the shipped `impeccable_finish_reviewer` type was unavailable. Initial disposition `fix` required 8dp separation between enlarged-text Current/Graph targets. After that change, debug/release and lint passed, the affected narrow-200 device test passed, and its six captures were replaced. Final disposition: `ship`; the reviewer scored the single fix resolved with no observed fix-induced regression. This verdict covers the scored correction. Incumbent design files remain unchanged; review and documentation discharge FINISH.
